/*
 * Copyright (c) 2026 Pingolin LLC
 * This file is part of Pingolin Track.
 *
 * Pingolin Track is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Pingolin Track is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Pingolin Track. If not, see <https://www.gnu.org/licenses/>.
 */
package com.pingolin.track.domain.repository

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiErrors
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.AvatarShareRequest
import com.pingolin.track.data.remote.dto.CircleAvatarResponse
import com.pingolin.track.data.remote.dto.OwnAvatarResponse
import com.pingolin.track.data.remote.dto.PutAvatarRequest
import com.pingolin.track.data.remote.dto.PutAvatarShareRequest
import com.pingolin.track.domain.avatars.AvatarShares
import com.pingolin.track.domain.avatars.ReceivedPicture
import com.pingolin.track.util.AccountIds
import com.pingolin.track.util.HiddenPhotoStore
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.hasKeyInUse
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import retrofit2.Response
import uniffi.pingolin_mobile.AvatarKeyWrap
import uniffi.pingolin_mobile.CryptoManager
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Profile pictures: this account's own, and the ones the people in its circles share with it.
 *
 * The server holds ciphertext only. A picture has its own key, wrapped for its owner (the personal key) and
 * for each of the owner's circles (the circle key in use); the picture and every wrap are bound to the owner
 * and the picture (the SDK's avatar functions). Here:
 *
 *  - own: read once per sign-in, saved (sealed, and its key wrapped for this account and for every circle
 *    whose key is in use here), removed;
 *  - the share check ([ensureAvatarShares]): a circle whose key moved on, or that this account joined since,
 *    gets a wrap of its own;
 *  - others': a member list's rows name a picture each ([noteRoster]); what isn't here yet is fetched, opened
 *    and held small. Anything but a picture this app shows leaves the person's initials.
 *
 * Opened pictures live in memory only, nothing of them on disk, and they are fetched only while Track is in
 * front ([setInFront]): never for the service, a worker or a push. A sign-out drops them all
 * ([wipeInMemory]); whom somebody hid is kept ([HiddenPhotoStore]).
 */
@Singleton
class AvatarRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val tracksApi: TrackApi,
    private val circleDao: CircleDao,
    private val sessionManager: SessionManager,
    private val cryptoManager: CryptoManager,
    private val currentKeyGate: CurrentKeyGate,
    // Lazy: only a first picture sets the personal key up, and it holds CircleRepository, which calls here.
    private val locationRepository: dagger.Lazy<LocationRepository>,
) {
    /** [ownerId]'s picture, opened here as theirs: small, and in memory only. */
    class HeldPicture(val ownerId: String, val avatarId: String, val bitmap: Bitmap)

    /** This account's own picture. */
    sealed interface OwnPicture {
        /** Not read yet. */
        data object Unknown : OwnPicture
        data object None : OwnPicture

        /** [picture] is null while it doesn't open here. */
        data class Has(val avatarId: String, val picture: HeldPicture?) : OwnPicture
    }

    /** What the screens draw for people instead of their initials. */
    data class Pictures(
        val own: OwnPicture = OwnPicture.Unknown,
        private val account: String? = null,
        /** circle -> member -> picture. */
        private val shared: Map<String, Map<String, HeldPicture>> = emptyMap(),
    ) {
        /** The picture to draw for [userId] in [circleId] (null: in none), or null for their initials. */
        fun of(circleId: String?, userId: String): HeldPicture? = when {
            AccountIds.same(userId, account) -> (own as? OwnPicture.Has)?.picture
            circleId == null -> null
            else -> shared[AccountIds.storeKey(circleId)]?.get(AccountIds.storeKey(userId))
        }
    }

    /** A member list's row, as far as pictures go. */
    data class RosterPicture(val userId: String, val avatarId: String?)

    private class Wrap(val wrapped: ByteArray, val nonce: ByteArray)

    private class Sealed(val ciphertext: ByteArray, val nonce: ByteArray)

    /** This account's picture as it is here. Guarded by [lock]. */
    private class Own(
        val avatarId: String,
        /** Its key, wrapped for this account; null when the server's copy is no wrap. */
        val ownerWrap: Wrap?,
        /** The circles the server holds a wrap for, and the version each is under. */
        var shares: Map<String, Int>,
        /** As served, until it opens: the personal key may still be on its way. */
        var sealed: Sealed?,
        var picture: HeldPicture?,
    )

    /** One signed-in account's pictures; another account starts a new one. Guarded by [lock]. */
    private class Session(val account: String) {
        /** The app is up and the server took the session: only then is the own picture read. */
        var started = false

        /** [own] is what the server holds, as last answered; false again when a change of it got no answer ([unsure]). */
        var ownRead = false
        var ownReadAt = 0L
        var own: Own? = null

        /** What the share check tried and the server answered ([AvatarShares.attempt]). */
        val tried = HashSet<String>()

        /** circle -> member -> the picture their row names, for everyone but this account. */
        val rosters = HashMap<String, Map<String, String>>()

        /**
         * What is held, by owner AND picture ([key]), as is everything else about a picture here. What a picture
         * is bound to is checked when it is opened; found by its id alone, one person's would be drawn for
         * whoever's row the server put that id on. The one named longest ago goes first.
         */
        val held = LinkedHashMap<String, HeldPicture>(16, 0.75f, true)

        /** Opened, and nothing this app shows: not tried again. */
        val unusable = HashSet<String>()

        /** "circle|[key]" that didn't open with the keys held, and when to try again. */
        val waits = HashMap<String, Long>()

        /** Circles whose pictures are being fetched. */
        val loading = HashSet<String>()

        /** One fetch at a time of one picture, whichever circles name it. */
        val flights = HashMap<String, Mutex>()

        /** Whom this account hides, as kept; null until read, and then nobody's picture is shown. */
        var hiddenKept: Set<String>? = null

        /** What was chosen in this process, kept or not. */
        val hiddenHere = HashMap<String, Boolean>()

        fun hides(userId: String): Boolean = hiddenHere[userId] ?: hiddenKept?.contains(userId) ?: true

        fun hold(key: String, picture: HeldPicture) {
            held[key] = picture
            while (held.size > MAX_PICTURES) held.remove(held.keys.first())
        }

        /** A picture that was replaced, removed or isn't listed any more goes from memory. */
        fun dropUnnamed() {
            val named = rosters.values.flatMapTo(HashSet()) { roster -> roster.map { (user, avatar) -> key(user, avatar) } }
            held.keys.retainAll(named)
        }

        /** The pictures [circle]'s list names that aren't here: no more than there is room to hold at once. */
        fun missing(circle: String, now: Long): Map<String, String> {
            val shown = rosters[circle].orEmpty().filterKeys { !hides(it) }
            val room = MAX_PICTURES - shown.count { (user, avatar) -> key(user, avatar) in held }
            return shown.entries
                .filter { (user, avatar) ->
                    val key = key(user, avatar)
                    key !in held && key !in unusable && (waits["$circle|$key"] ?: Long.MIN_VALUE) <= now
                }
                .take(maxOf(0, room))
                .associate { it.key to it.value }
        }

        fun names(circle: String, user: String, avatar: String): Boolean = rosters[circle]?.get(user) == avatar
    }

    private val lock = Any()
    private var session: Session? = null

    private val _pictures = MutableStateFlow(Pictures())

    /** Moves with every change of what is shown. */
    val pictures: StateFlow<Pictures> = _pictures.asStateFlow()

    /** The screens in front of their person ([setInFront]). Guarded by [lock]. */
    private val fronts: MutableSet<Any> = Collections.newSetFromMap(WeakHashMap())

    private val inFront: Boolean get() = synchronized(lock) { fronts.isNotEmpty() }

    /** Where everything here runs, off the caller's path; tests run it on their own scheduler. */
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal var now: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /** The bytes that opened as a small bitmap; tests swap in a stand-in. */
    internal var decode: (ByteArray) -> Bitmap? = ReceivedPicture::decode

    /** This account's state; another account's goes. Null while nobody is signed in. */
    private fun session(): Session? {
        val account = AccountIds.canonical(runCatching { sessionManager.getUserId() }.getOrNull()) ?: return null
        synchronized(lock) {
            session?.takeIf { it.account == account }?.let { return it }
            return Session(account).also {
                session = it
                publish()
            }
        }
    }

    private fun isCurrent(s: Session): Boolean = synchronized(lock) { session === s }

    /** Under [lock]. */
    private fun publish() {
        val s = session
        if (s == null) {
            _pictures.value = Pictures()
            return
        }
        val own = s.own
        _pictures.value = Pictures(
            own = when {
                own != null -> OwnPicture.Has(own.avatarId, own.picture)
                s.ownRead -> OwnPicture.None
                else -> OwnPicture.Unknown
            },
            account = s.account,
            shared = s.rosters.mapValues { (_, roster) ->
                roster.mapNotNull { (user, avatar) ->
                    if (s.hides(user)) null else s.held[key(user, avatar)]?.let { user to it }
                }.toMap()
            }.filterValues { it.isNotEmpty() },
        )
    }

    // ===== This account's own picture =====

    /**
     * Whether [screen] is in front of its person, and not behind the app lock: pictures are read only while one
     * is. By screen: an activity made again can start before the one before it stops.
     */
    fun setInFront(screen: Any, front: Boolean) {
        synchronized(lock) { if (front) fronts.add(screen) else fronts.remove(screen) }
        if (front) scheduleShareCheck()
    }

    /** The app is up, and the server took the session: this account's own picture is read, once. */
    fun start() {
        val s = session() ?: return
        synchronized(lock) { s.started = true }
        scheduleShareCheck()
    }

    /** The screen that shows this account's picture opened: read again when that was over five minutes ago. */
    suspend fun refreshOwn() {
        val s = session() ?: return
        scope.async { readOwn(s, maxAgeMs = OWN_MAX_AGE_MS) }.await()
    }

    private val ownMutex = Mutex()

    /** Read this account's picture when it isn't known or, with [maxAgeMs], was read that long ago. */
    private suspend fun readOwn(s: Session, maxAgeMs: Long? = null) {
        val read = ownMutex.withLock {
            val due = synchronized(lock) {
                session === s && inFront && (!s.ownRead || (maxAgeMs != null && now() - s.ownReadAt >= maxAgeMs))
            }
            due && readOwnNow(s)
        }
        openOwn(s)
        if (read) scheduleShareCheck()
    }

    private suspend fun readOwnNow(s: Session): Boolean {
        val response = try {
            tracksApi.getOwnAvatar()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The own picture wasn't read: ${e.javaClass.simpleName}")
            return false
        }
        val served = dataOf(response)
        return when {
            served != null -> adopt(s, served)
            // "None" only in the server's own words: a proxy's 404 says nothing.
            response.code() == 404 && ApiErrors.isServersOwn(response) -> {
                setOwn(s, null)
                true
            }
            else -> {
                Log.w(TAG, "The own picture wasn't read: HTTP ${response.code()}")
                false
            }
        }
    }

    private fun setOwn(s: Session, own: Own?) = synchronized(lock) {
        if (session !== s) return@synchronized
        s.own = own
        s.ownRead = true
        s.ownReadAt = now()
        publish()
    }

    /** The picture the server holds for this account. */
    private fun adopt(s: Session, served: OwnAvatarResponse): Boolean {
        val avatarId = AccountIds.canonical(served.avatarId) ?: return false
        val wrapped = bytes(served.ownerWrappedKey, WRAPPED_BASE64)
        val wrapNonce = bytes(served.ownerWrapNonce, NONCE_BASE64)
        val ciphertext = ciphertext(served.ciphertext)
        val nonce = bytes(served.nonce, NONCE_BASE64)
        val sealed = if (ciphertext != null && nonce != null) Sealed(ciphertext, nonce) else null
        val shares = served.shares.orEmpty().mapNotNull { share ->
            val circle = AccountIds.circle(share.circleId)
            val version = share.keyVersion
            if (circle == null || version == null) null else circle to version
        }.toMap()
        val before = synchronized(lock) { s.own }
        if (before != null && before.avatarId == avatarId) {
            // The same picture: only where it is shared can have changed.
            synchronized(lock) { before.shares = shares }
            setOwn(s, before)
        } else {
            val ownerWrap = if (wrapped != null && wrapNonce != null) Wrap(wrapped, wrapNonce) else null
            setOwn(s, Own(avatarId, ownerWrap, shares, sealed, picture = null))
        }
        return true
    }

    /** The picture's key, with the personal keys held; null when none opens it (yet). */
    private fun ownKey(s: Session, own: Own): String? = own.ownerWrap?.let { wrap ->
        runCatching { cryptoManager.unwrapAvatarKeyForSelf(s.account, own.avatarId, wrap.nonce, wrap.wrapped) }.getOrNull()
    }

    /** Open the picture as served, once, with the personal keys held now. */
    private fun openOwn(s: Session) {
        val (own, sealed) = synchronized(lock) {
            val own = s.own?.takeIf { session === s } ?: return
            own to (own.sealed ?: return)
        }
        val keyHex = ownKey(s, own) ?: return
        val bitmap = runCatching {
            decode(cryptoManager.openAvatar(keyHex, s.account, own.avatarId, sealed.nonce, sealed.ciphertext))
        }.getOrNull()
        synchronized(lock) {
            if (session !== s || s.own !== own) return
            own.sealed = null
            own.picture = bitmap?.let { HeldPicture(s.account, own.avatarId, it) }
            publish()
        }
    }

    /**
     * Save [jpeg] (SavedPicture) as this account's picture, replacing any other: a new id and a new key, sealed,
     * the key wrapped for this account and for every circle whose key is in use here. False when it isn't saved,
     * and nothing changes then. Goes on when the screen that asked goes.
     */
    suspend fun setPicture(jpeg: ByteArray): Boolean = scope.async {
        val s = session() ?: return@async false
        val saved = ownMutex.withLock {
            try {
                put(s, jpeg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The picture wasn't saved: ${e.javaClass.simpleName}")
                unsure(s)
                false
            }
        }
        // The circles past the first, and any the save left out.
        if (saved) scheduleShareCheck()
        saved
    }.await()

    private suspend fun put(s: Session, jpeg: ByteArray): Boolean {
        val bitmap = decode(jpeg) ?: return false
        if (!cryptoManager.hasKeyInUse(LocationRepository.SELF_CIRCLE_ID) && !locationRepository.get().ensurePersonalKeyExists()) {
            Log.w(TAG, "The picture wasn't saved: no personal key")
            return false
        }
        val avatarId = UUID.randomUUID().toString()
        val keyHex = cryptoManager.generateAvatarKey()
        val sealed = cryptoManager.sealAvatar(keyHex, s.account, avatarId, jpeg)
        val forOwner = cryptoManager.wrapAvatarKeyForSelf(keyHex, s.account, avatarId)
        val wraps = LinkedHashMap<String, AvatarKeyWrap>()
        for (due in AvatarShares.due(avatarId, heldCircles(), shared = emptyMap(), tried = emptySet())) {
            if (wraps.size == AvatarShares.MAX_IN_SAVE) break
            wrapForCircle(due.circleId, keyHex, s.account, avatarId)?.let { wraps[due.circleId] = it }
        }
        val request = PutAvatarRequest(
            avatarId = avatarId,
            ciphertext = base64(sealed.ciphertext),
            nonce = base64(sealed.nonce),
            ownerWrappedKey = base64(forOwner.wrapped),
            ownerWrapNonce = base64(forOwner.nonce),
            shares = wraps.map { (circle, wrap) -> AvatarShareRequest(circle, base64(wrap.wrapped), base64(wrap.nonce), wrap.keyVersion) },
        )
        var response = tracksApi.putAvatar(request)
        if (!taken(response) && wraps.isNotEmpty() && (response.code() == 404 || response.code() == 400)) {
            // One of the circles isn't this account's any more, or isn't where this phone has it: the picture
            // goes alone, and the share check asks for each circle by itself.
            wraps.clear()
            response = tracksApi.putAvatar(request.copy(shares = emptyList()))
        }
        if (!taken(response)) {
            Log.w(TAG, "The picture wasn't saved: HTTP ${response.code()}")
            if (!isRefusal(response)) unsure(s)
            return false
        }
        setOwn(
            s,
            Own(
                avatarId = avatarId,
                ownerWrap = Wrap(forOwner.wrapped, forOwner.nonce),
                shares = wraps.mapValues { it.value.keyVersion },
                sealed = null,
                picture = HeldPicture(s.account, avatarId, bitmap),
            ),
        )
        return true
    }

    /** Remove this account's picture. False when the server didn't take it. Goes on when the screen that asked goes. */
    suspend fun removePicture(): Boolean = scope.async {
        val s = session() ?: return@async false
        ownMutex.withLock {
            try {
                val response = tracksApi.deleteAvatar()
                if (taken(response)) {
                    setOwn(s, null)
                    true
                } else {
                    Log.w(TAG, "The picture wasn't removed: HTTP ${response.code()}")
                    if (!isRefusal(response)) unsure(s)
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The picture wasn't removed: ${e.javaClass.simpleName}")
                unsure(s)
                false
            }
        }
    }.await()

    /**
     * A change of the picture got no answer, or none of the server's own: it may have been made. What the server
     * holds is read again, now and at each look until it answers. Until then the picture is shown as it was, and
     * shared with nobody else.
     */
    private fun unsure(s: Session) {
        synchronized(lock) { s.ownRead = false }
        scheduleShareCheck()
    }

    /** An answer that says the change wasn't made. */
    private fun isRefusal(response: Response<*>): Boolean = response.code() in 400..499

    // ===== The share check =====

    private val checkAsked = AtomicBoolean(false)
    private val checking = Mutex()

    /** Look soon, off the caller's path, at which circles this account's picture has to be wrapped for. */
    fun scheduleShareCheck() {
        checkAsked.set(true)
        scope.launch { ensureAvatarShares() }
    }

    /**
     * Wrap this account's picture for every circle that needs it ([AvatarShares.due]). Cheap when there is
     * nothing to do; one run at a time (asked for during one, it runs once more after it); never throws.
     */
    private suspend fun ensureAvatarShares() {
        while (checkAsked.get()) {
            // The one that runs sees what was asked.
            if (!checking.tryLock()) return
            try {
                while (checkAsked.getAndSet(false)) {
                    try {
                        checkShares()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "The share check failed: ${e.javaClass.simpleName}")
                    }
                }
            } finally {
                checking.unlock()
            }
        }
    }

    private suspend fun checkShares() {
        val s = session() ?: return
        val (started, read) = synchronized(lock) { s.started to s.ownRead }
        // Not read yet, or an earlier read got no answer; and one that waits for the personal key.
        if (read) openOwn(s) else if (started) readOwn(s) else return
        val own = synchronized(lock) { s.own.takeIf { session === s && s.ownRead } } ?: return
        val circles = heldCircles()
        val due = synchronized(lock) {
            if (circles.isNotEmpty()) forgetLeft(s, own, circles.mapTo(HashSet()) { it.circleId })
            AvatarShares.due(own.avatarId, circles, own.shares, s.tried)
        }
        if (due.isEmpty()) return
        val keyHex = ownKey(s, own) ?: return
        var readAgain = false
        for (one in due) {
            if (synchronized(lock) { session !== s || s.own !== own }) return
            val wrap = wrapForCircle(one.circleId, keyHex, s.account, own.avatarId) ?: continue
            val response = try {
                tracksApi.putAvatarShare(
                    one.circleId,
                    PutAvatarShareRequest(own.avatarId, base64(wrap.wrapped), base64(wrap.nonce), wrap.keyVersion),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No answer: the rest would get none either. The next call tries again.
                Log.w(TAG, "A share wasn't sent: ${e.javaClass.simpleName}")
                break
            }
            val answered = taken(response) || response.code() in ANSWERS
            if (!answered) {
                Log.w(TAG, "A share wasn't taken: HTTP ${response.code()}")
                break
            }
            // Once per circle and version: taken, or an answer about this wrap (a newer one stands, not in the
            // circle any more).
            synchronized(lock) {
                s.tried += AvatarShares.attempt(own.avatarId, one.circleId, wrap.keyVersion)
                if (taken(response)) own.shares = own.shares + (one.circleId to wrap.keyVersion)
            }
            // Or the picture isn't this account's any more: another device changed it.
            if (response.code() == 404) readAgain = true
        }
        if (readAgain) readOwn(s, maxAgeMs = 0)
    }

    /** A circle that isn't listed any more: joined again, it starts with no wrap (the server deleted it). Under [lock]. */
    private fun forgetLeft(s: Session, own: Own?, listed: Set<String>) {
        own?.let { it.shares = it.shares.filterKeys { circle -> circle in listed } }
        s.tried.removeAll { AvatarShares.circleOf(it) !in listed }
    }

    /**
     * This account's circles as this phone holds them: what it seals under in each, and whether the circle list
     * is ahead of that. The gate ([wrapForCircle]) has the last word on the rest.
     */
    private suspend fun heldCircles(): List<AvatarShares.Held> = circleDao.getAll()
        // The gate judges a circle by its stored row: never one under another spelling of its id.
        .filter { AccountIds.circle(it.id) == it.id }
        .map { circle ->
            val version = runCatching { cryptoManager.getActiveVersion(circle.id) }.getOrNull()
            AvatarShares.Held(circle.id, version, behind = (version ?: 0) < circle.keyVersion)
        }

    /**
     * The picture's key wrapped for [circleId]'s members under the key in use there. Null, and nothing wrapped,
     * while the circle's key moved on without this phone, as for this account's sealed name.
     */
    private suspend fun wrapForCircle(circleId: String, keyHex: String, owner: String, avatarId: String): AvatarKeyWrap? {
        if (!currentKeyGate.holdsCurrentKey(circleId)) return null
        return runCatching { cryptoManager.wrapAvatarKeyForCircle(circleId, keyHex, owner, avatarId) }.getOrNull()
    }

    // ===== Other people's pictures =====

    /**
     * [circleId]'s member list as this device shows it, whose picture each row names. While Track is in front,
     * what isn't here yet is fetched.
     */
    fun noteRoster(circleId: String, rows: List<RosterPicture>) {
        val s = session() ?: return
        val circle = AccountIds.circle(circleId) ?: return
        val named = HashMap<String, String>()
        var ownRow: RosterPicture? = null
        for (row in rows) {
            val user = AccountIds.canonical(row.userId) ?: continue
            if (user == s.account) ownRow = row else AccountIds.canonical(row.avatarId)?.let { named[user] = it }
        }
        synchronized(lock) {
            if (session !== s) return
            s.rosters[circle] = named
            s.dropUnnamed()
            publish()
        }
        if (!inFront) return
        scope.launch {
            ownRow?.let { noteOwnRow(s, circle, AccountIds.canonical(it.avatarId)) }
            loadMissing(s, circle)
        }
    }

    /**
     * This account's own row disagrees with what is held here (another device changed the picture, or the
     * circle's wrap went): read it again, at most once a minute.
     */
    private suspend fun noteOwnRow(s: Session, circle: String, listed: String?) {
        val differs = synchronized(lock) {
            val own = s.own
            session === s && s.ownRead && when {
                listed == null -> own != null && circle in own.shares
                else -> own?.avatarId != listed
            }
        }
        if (differs) readOwn(s, maxAgeMs = REREAD_GAP_MS)
    }

    private val fetches = Semaphore(AT_ONCE)

    /** [circle]'s pictures that aren't here: its wraps once, then each picture. */
    private suspend fun loadMissing(s: Session, circle: String) {
        readHidden(s)
        val missing = synchronized(lock) {
            if (session !== s || !inFront || !s.loading.add(circle)) return
            s.missing(circle, now())
        }
        try {
            if (missing.isEmpty()) return
            val shares = sharesIn(circle) ?: return
            coroutineScope {
                for ((user, avatar) in missing) {
                    // Another picture by now: the next list names that one.
                    val share = shares[user]?.takeIf { it.avatarId == avatar } ?: continue
                    launch { fetches.withPermit { open(s, circle, user, avatar, share) } }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "A circle's pictures weren't read: ${e.javaClass.simpleName}")
        } finally {
            synchronized(lock) { s.loading.remove(circle) }
        }
    }

    /** [circle]'s wraps by member, or null when they couldn't be read. */
    private suspend fun sharesIn(circle: String): Map<String, CircleAvatarResponse>? {
        val rows = fetches.withPermit { dataOf(tracksApi.getCircleAvatars(circle)) } ?: return null
        return rows.mapNotNull { row ->
            val user = AccountIds.canonical(row.userId)
            val avatar = AccountIds.canonical(row.avatarId)
            if (user == null || avatar == null) null else user to row.copy(avatarId = avatar)
        }.toMap()
    }

    /** Fetch and open [user]'s picture [avatar] through [circle]: one fetch at a time of one picture. */
    private suspend fun open(s: Session, circle: String, user: String, avatar: String, share: CircleAvatarResponse) {
        val key = key(user, avatar)
        synchronized(lock) { s.flights.getOrPut(key) { Mutex() } }.withLock {
            val wanted = synchronized(lock) {
                session === s && inFront && s.names(circle, user, avatar) && !s.hides(user) && key !in s.held && key !in s.unusable
            }
            if (!wanted) return
            try {
                when (val opened = fetch(s, circle, user, avatar, share)) {
                    Fetched.NotNow -> Unit
                    Fetched.NotOpened -> synchronized(lock) { s.waits["$circle|$key"] = now() + REOPEN_GAP_MS }
                    Fetched.Unusable -> synchronized(lock) { s.unusable += key }
                    is Fetched.Picture -> synchronized(lock) {
                        if (session !== s || !s.names(circle, user, avatar) || s.hides(user)) return
                        s.hold(key, HeldPicture(user, avatar, opened.bitmap))
                        publish()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "A picture wasn't read: ${e.javaClass.simpleName}")
            }
        }
    }

    private sealed interface Fetched {
        class Picture(val bitmap: Bitmap) : Fetched

        /** Not with the keys held: its owner may share it anew, or they are on their way. */
        data object NotOpened : Fetched

        /** Not what was shared, or nothing this app shows. */
        data object Unusable : Fetched

        /** Not answered, not shared any more, or replaced since: the next list says. */
        data object NotNow : Fetched
    }

    private suspend fun fetch(s: Session, circle: String, user: String, avatar: String, share: CircleAvatarResponse): Fetched {
        val version = share.keyVersion ?: return Fetched.NotOpened
        val wrapped = bytes(share.wrappedKey, WRAPPED_BASE64) ?: return Fetched.NotOpened
        val wrapNonce = bytes(share.nonce, NONCE_BASE64) ?: return Fetched.NotOpened
        val keyHex = runCatching { cryptoManager.unwrapAvatarKeyForCircle(circle, version, user, avatar, wrapNonce, wrapped) }
            .getOrNull() ?: return Fetched.NotOpened
        val blob = dataOf(tracksApi.getMemberAvatar(circle, user)) ?: return Fetched.NotNow
        if (!isCurrent(s) || AccountIds.canonical(blob.avatarId) != avatar) return Fetched.NotNow
        // Too long, or not base64: refused before it is opened.
        val ciphertext = ciphertext(blob.ciphertext) ?: return Fetched.Unusable
        val nonce = bytes(blob.nonce, NONCE_BASE64) ?: return Fetched.Unusable
        val opened = runCatching { cryptoManager.openAvatar(keyHex, user, avatar, nonce, ciphertext) }.getOrNull()
        return opened?.let(decode)?.let { Fetched.Picture(it) } ?: Fetched.Unusable
    }

    /** Keys arrived for [circleIds]: what didn't open there is tried again, and what this account shares is checked. */
    fun keysMoved(circleIds: Collection<String>) {
        scheduleShareCheck()
        val s = session() ?: return
        val again = synchronized(lock) {
            circleIds.mapNotNull { AccountIds.circle(it) }
                .filter { circle -> s.waits.keys.removeAll { it.startsWith("$circle|") } }
        }
        if (!inFront || again.isEmpty()) return
        scope.launch { for (circle in again) loadMissing(s, circle) }
    }

    /** This account isn't in [circleId] any more: what its list named goes, and its wraps with it. */
    fun forgetCircle(circleId: String) {
        val circle = AccountIds.circle(circleId) ?: return
        synchronized(lock) {
            val s = session ?: return
            s.rosters.remove(circle)
            s.waits.keys.removeAll { it.startsWith("$circle|") }
            s.own?.let { it.shares = it.shares - circle }
            s.tried.removeAll { AvatarShares.circleOf(it) == circle }
            s.dropUnnamed()
            publish()
        }
    }

    // ===== "Hide photo" =====

    private suspend fun readHidden(s: Session) {
        if (synchronized(lock) { s.hiddenKept != null }) return
        val kept = HiddenPhotoStore.hidden(context, s.account) ?: return
        synchronized(lock) {
            if (session !== s || s.hiddenKept != null) return
            s.hiddenKept = kept
            publish()
        }
    }

    /** Whether this account hid [userId]'s picture on this phone. */
    suspend fun isHidden(userId: String): Boolean = scope.async {
        val s = session() ?: return@async false
        val user = AccountIds.canonical(userId) ?: return@async false
        readHidden(s)
        synchronized(lock) { s.hiddenHere[user] ?: s.hiddenKept?.contains(user) ?: false }
    }.await()

    private val hiddenWrites = Mutex()

    /** Hide [userId]'s picture from this account on this phone, or show it again. */
    fun setHidden(userId: String, hide: Boolean) {
        val s = session() ?: return
        val user = AccountIds.canonical(userId) ?: return
        val circles = synchronized(lock) {
            if (session !== s) return
            s.hiddenHere[user] = hide
            if (hide) s.held.keys.removeAll { it.startsWith("$user|") }
            publish()
            s.rosters.filterValues { user in it }.keys.toList()
        }
        scope.launch {
            // The latest choice is what is kept, whichever write comes last.
            hiddenWrites.withLock {
                val latest = synchronized(lock) { s.hiddenHere[user] } ?: return@withLock
                HiddenPhotoStore.setHidden(context, s.account, user, latest, System.currentTimeMillis())
            }
            if (!hide) for (circle in circles) loadMissing(s, circle)
        }
    }

    /** Sign-out: every opened picture goes, and whatever is on its way is nobody's here. The hidden people stay kept. */
    fun wipeInMemory() = synchronized(lock) {
        session = null
        publish()
    }

    private fun <T> dataOf(response: Response<ApiResponse<T>>): T? =
        response.body()?.takeIf { response.isSuccessful && it.success }?.data

    private fun taken(response: Response<ApiResponse<Unit>>): Boolean = response.isSuccessful && response.body()?.success == true

    private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** [text]'s bytes; null for a text longer than [max] or not base64. */
    private fun bytes(text: String?, max: Int): ByteArray? =
        text?.takeIf { it.length <= max }?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

    /** A sealed picture's bytes; null when it is none, or more than one may be. */
    private fun ciphertext(text: String?): ByteArray? =
        bytes(text, ReceivedPicture.MAX_BASE64)?.takeIf { it.size <= ReceivedPicture.MAX_BYTES }

    companion object {
        private const val TAG = "AvatarRepository"

        /** The pictures of other people held at once. */
        const val MAX_PICTURES = 100

        /** Pictures fetched at the same time. */
        private const val AT_ONCE = 4

        /** The own picture is read again when its screen opens this much later. */
        internal const val OWN_MAX_AGE_MS = 5 * 60_000L

        /** ...and at most this often because a member list disagrees. */
        internal const val REREAD_GAP_MS = 60_000L

        /** A picture that didn't open with the keys held is tried again this much later. */
        internal const val REOPEN_GAP_MS = 120_000L

        /** A wrapped key is 48 bytes, a nonce 24: their base64. */
        private const val WRAPPED_BASE64 = 64
        private const val NONCE_BASE64 = 32

        /** The refusals that are an answer about a wrap: it isn't tried again. */
        private val ANSWERS = setOf(400, 404, 409)

        /** A picture is its owner's: what is held is found by both. */
        private fun key(userId: String, avatarId: String): String = "$userId|$avatarId"
    }
}
