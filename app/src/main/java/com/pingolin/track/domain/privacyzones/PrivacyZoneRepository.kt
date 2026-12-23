/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.domain.privacyzones

import android.content.Context
import android.util.Log
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.PrivacyZonesBlob
import com.pingolin.track.data.remote.dto.SavePrivacyZonesRequest
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.hasKeyInUse
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import javax.inject.Inject
import javax.inject.Singleton

/** The privacy zones as the send paths use them ([PrivacyZoneRepository]). */
interface PrivacyZoneLock {
    /** Whether this phone has the account's zones: read or saved here since sign-in. */
    fun known(): Boolean

    /** Read the server's list; true when the zones are known afterwards. */
    suspend fun sync(): Boolean

    /** [sync] at most every 15 minutes once known. */
    suspend fun syncIfDue(): Boolean

    /** The fix for a circle from the live stream: a zone's centre while in one, with the margin. */
    fun lockedLive(location: android.location.Location): android.location.Location

    /** The same outside the live stream (a kept point): no margin. */
    fun lockedStateless(location: android.location.Location): android.location.Location

    /** Whether a point is in a zone, without the margin. */
    fun inZone(lat: Double, lng: Double): Boolean

    companion object {
        /** Known, and no zones: for the send paths' own tests. */
        val NONE = object : PrivacyZoneLock {
            override fun known() = true
            override suspend fun sync() = true
            override suspend fun syncIfDue() = true
            override fun lockedLive(location: android.location.Location) = location
            override fun lockedStateless(location: android.location.Location) = location
            override fun inZone(lat: Double, lng: Double) = false
        }
    }
}

/** Where a point goes to a circle while this phone may be in a privacy zone (check-ins, arrivals). */
fun interface PrivacyZonePoint {
    /** A zone's centre for a point in one, the point itself outside them, or null while the zones aren't known here. */
    suspend fun forCircle(lat: Double, lng: Double): Pair<Double, Double>?

    companion object {
        /** No zones, for the classes' own tests. */
        val NONE = PrivacyZonePoint { lat, lng -> lat to lng }
    }
}

/**
 * The account's privacy zones: synced with the server (one list sealed with the personal key, and a revision),
 * kept on this phone ([PrivacyZoneStore]), and applied to every location this phone sends a circle but an own
 * SOS's ([lockedLive], [lockedStateless]).
 *
 * Two rules keep a failure from showing where someone is:
 * - Unreadable is not empty. A list this phone can't open (no personal key in use yet, a newer format) or doesn't
 *   believe ([taken]) leaves the phone's copy as it is, and nothing is saved over it.
 * - No answer is not "no zones". Until this phone has read or saved the account's list once since sign-in
 *   ([known]), the locations it would send a circle are kept instead (LocationRepository), and sent with the
 *   zones applied once they are known.
 */
@Singleton
class PrivacyZoneRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val trackApi: TrackApi,
    private val cryptoManager: CryptoManager,
    private val sessionManager: SessionManager,
) : PrivacyZonePoint, PrivacyZoneLock {
    /** Replaced in tests. */
    internal var store: PrivacyZoneStore = SecurePrefsPrivacyZoneStore(context, { sessionManager.getUserId() })

    /** Replaced in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    private val mutex = Mutex()

    private val _zones = MutableStateFlow<List<PrivacyZone>>(emptyList())

    /** The zones the lock uses now, for the screens. */
    val zones: StateFlow<List<PrivacyZone>> = _zones.asStateFlow()

    private val _liveZone = MutableStateFlow<PrivacyZone?>(null)

    /** The zone the live stream is locked to now, as of the last [lockedLive]: the map's sign shows it. */
    val liveZone: StateFlow<PrivacyZone?> = _liveZone.asStateFlow()

    private val _knownNow = MutableStateFlow(false)

    /**
     * [known], as it changes. While it is false only an own SOS's positions go to a circle live, and the map's sign
     * says so. It follows the first read of this phone's copy: ask [known] once before the first value.
     */
    val knownNow: StateFlow<Boolean> = _knownNow.asStateFlow()

    /** The account the in-memory copy is of, and whether it was read from the store for it. */
    @Volatile
    private var loadedFor: String? = null

    @Volatile
    private var cached: StoredPrivacyZones? = null

    /** The zone the live stream is locked to, for the margin ([PrivacyZoneRule.lock]). In memory only. */
    @Volatile
    private var liveZoneId: String? = null

    @Volatile
    private var lastSyncAt: Long = 0

    private fun owner(): String? = sessionManager.getUserId()?.takeIf { it.isNotEmpty() }

    /** This phone's copy for the signed-in account, read once per account and process. */
    private fun current(): StoredPrivacyZones? {
        val owner = owner() ?: return null
        if (loadedFor != owner) synchronized(this) {
            if (loadedFor != owner) {
                cached = store.read()
                liveZoneId = null
                loadedFor = owner
                _zones.value = cached?.zones.orEmpty()
                _knownNow.value = cached != null
            }
        }
        return cached
    }

    private fun keep(owner: String, stored: StoredPrivacyZones) {
        if (owner() != owner) return
        store.write(stored)
        cached = stored
        loadedFor = owner
        _zones.value = stored.zones
        _knownNow.value = true
    }

    /** Whether this phone has the account's zones: read or saved here since sign-in. */
    override fun known(): Boolean = current() != null

    // ===== The lock =====

    /**
     * The fix to send a circle from the live stream: the zone's centre while this phone is in one (staying with
     * it up to its margin), else [location] itself. Updates which zone the stream is locked to.
     */
    override fun lockedLive(location: android.location.Location): android.location.Location {
        val zones = current()?.zones.orEmpty()
        val zone = PrivacyZoneRule.lock(zones, location.latitude, location.longitude, liveZoneId)
        liveZoneId = zone?.id
        _liveZone.value = zone
        return if (zone == null) location else locked(location, zone)
    }

    /** The same for a point outside the live stream (a kept point, a check-in, an arrival): no margin. */
    override fun lockedStateless(location: android.location.Location): android.location.Location {
        val zone = PrivacyZoneRule.choose(current()?.zones.orEmpty(), location.latitude, location.longitude)
        return if (zone == null) location else locked(location, zone)
    }

    override suspend fun forCircle(lat: Double, lng: Double): Pair<Double, Double>? {
        if (!known() && !sync()) return null
        val zone = PrivacyZoneRule.choose(current()?.zones.orEmpty(), lat, lng) ?: return lat to lng
        return zone.lat to zone.lng
    }

    /** Whether a point is in a zone, without the margin. */
    override fun inZone(lat: Double, lng: Double): Boolean =
        PrivacyZoneRule.choose(current()?.zones.orEmpty(), lat, lng) != null

    /** Whether the live stream is locked to a zone now (as of the last [lockedLive]). */
    fun liveLocked(): Boolean = liveZoneId != null && current() != null

    private fun locked(location: android.location.Location, zone: PrivacyZone): android.location.Location =
        android.location.Location(location.provider ?: "privacy_zone").apply {
            latitude = zone.lat
            longitude = zone.lng
            accuracy = PrivacyZoneRule.lockedAccuracyM(zone, if (location.hasAccuracy()) location.accuracy.toDouble() else null).toFloat()
            time = location.time
            elapsedRealtimeNanos = location.elapsedRealtimeNanos
        }

    // ===== Sync =====

    /** Where a due read runs once the zones are known: never in the way of the send that noticed it was due. */
    internal var background: kotlinx.coroutines.CoroutineScope =
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /**
     * Read the list when [SYNC_EVERY_MS] passed since the last read: in the background once the zones are known
     * (the send goes on with this phone's copy), at once while they aren't (the send waits for the answer).
     */
    override suspend fun syncIfDue(): Boolean {
        if (!known()) return sync()
        if (clock() - lastSyncAt >= SYNC_EVERY_MS) {
            lastSyncAt = clock()
            background.launch { sync() }
        }
        return true
    }

    /** Read the server's list. True when this phone's zones are known afterwards. */
    override suspend fun sync(): Boolean = mutex.withLock {
        val owner = owner() ?: return@withLock false
        val read = fetch() ?: return@withLock known()
        lastSyncAt = clock()
        val local = current()
        val taken = taken(read, local)
        if (taken != null) {
            keep(owner, taken)
        } else {
            val why = when (read) {
                is Read.Unreadable -> "The account's zones don't open here"
                is Read.NoneSaved -> "Served no zones, and this phone holds a list"
                is Read.Opened -> "Served revision ${read.list.revision}, older than what this phone goes by"
            }
            Log.w(TAG, "$why: this phone's copy stays")
        }
        known()
    }

    /**
     * What this phone holds once it has [read] the server's answer over its own copy, [local]; null when that copy stays.
     *
     * The revision decides, whichever personal key held here opened the list: another of the account's devices can still
     * save under a key the account has replaced, and a zone added there counts at once. Only a list under the key in use
     * raises the highest revision seen, though. Whoever has an old key can make a list with it, and one at a high revision
     * would shut out the account's own lists for good.
     *
     * Nor does a list under a replaced key come over a newer one held here. A server needs no key for that, only a list it
     * stored before the replacement, and a zone added since would be missing.
     *
     * That no list was ever saved is believed only while this phone holds none.
     */
    private fun taken(read: Read, local: StoredPrivacyZones?): StoredPrivacyZones? {
        val highest = local?.highest ?: 0
        return when (read) {
            is Read.Unreadable -> null
            is Read.NoneSaved -> StoredPrivacyZones(0, highest, emptyList()).takeIf { local == null || local.revision == 0L }
            is Read.Opened -> {
                val revision = read.list.revision
                val oldest = if (read.keyInUse) highest else maxOf(highest, local?.revision ?: 0)
                StoredPrivacyZones(revision, if (read.keyInUse) maxOf(highest, revision) else highest, read.list.zones)
                    .takeIf { revision >= oldest }
            }
        }
    }

    /** What the server holds, opened; null when it couldn't be asked. */
    private suspend fun fetch(): Read? {
        val response = try {
            trackApi.getPrivacyZones()
        } catch (e: Exception) {
            Log.w(TAG, "The zones couldn't be read: ${e.javaClass.simpleName}")
            return null
        }
        // A server without privacy zones (404) holds none: read as "none saved", which a phone that holds a list never
        // believes ([taken]). Any other failure is no answer.
        if (response.code() == 404) return Read.NoneSaved
        if (!response.isSuccessful) {
            Log.w(TAG, "The zones couldn't be read: HTTP ${response.code()}")
            return null
        }
        val blob = response.body()?.data ?: return Read.NoneSaved
        return open(blob) ?: Read.Unreadable
    }

    private fun open(blob: PrivacyZonesBlob): Read.Opened? {
        if (!cryptoManager.hasKeyInUse(PERSONAL_KEY)) return null
        val opened = try {
            cryptoManager.decryptDataV2Opened(PERSONAL_KEY, EncryptedData(nonce = blob.nonce, ciphertext = blob.ciphertext), FIELD_TAG)
        } catch (e: Exception) {
            return null
        }
        // The revision inside is the one the server keeps: a list relabelled as another revision doesn't read.
        val list = PrivacyZoneCodec.decode(opened.text)?.takeIf { it.revision == blob.revision } ?: return null
        // The personal keys kept to read with are below version 1.
        return Read.Opened(list, keyInUse = opened.keyVersion >= 1)
    }

    private sealed interface Read {
        /** [keyInUse]: sealed under the personal key in use here, not one the account has replaced. */
        data class Opened(val list: PrivacyZoneList, val keyInUse: Boolean) : Read
        data object NoneSaved : Read
        data object Unreadable : Read
    }

    // ===== Edits =====

    enum class SaveResult { SAVED, NOT_LOADED, FAILED }

    /**
     * Apply [edit] to the newest list and save it: read the server's list, change it, save naming its revision;
     * when another device saved in between, read again and apply the same edit once more. An answer this phone
     * can't open or doesn't believe ([taken]) is never saved over ([SaveResult.NOT_LOADED]). A list that opened with a
     * replaced personal key goes back under the one in use, and only here, with a person's edit.
     */
    suspend fun save(edit: (List<PrivacyZone>) -> List<PrivacyZone>): SaveResult = mutex.withLock {
        val owner = owner() ?: return@withLock SaveResult.FAILED
        repeat(ATTEMPTS) {
            val read = fetch() ?: return@withLock SaveResult.FAILED
            val base = taken(read, current()) ?: return@withLock SaveResult.NOT_LOADED
            val zones = edit(base.zones)
            if (zones.size > PrivacyZoneRule.MAX_ZONES || !zones.all(PrivacyZoneCodec::isValid)) return@withLock SaveResult.FAILED
            if (!cryptoManager.hasKeyInUse(PERSONAL_KEY)) return@withLock SaveResult.NOT_LOADED
            val next = PrivacyZoneList(base.revision + 1, zones)
            val sealed = try {
                cryptoManager.encryptDataV2(PERSONAL_KEY, PrivacyZoneCodec.encode(next), FIELD_TAG)
            } catch (e: Exception) {
                return@withLock SaveResult.FAILED
            }
            val response = try {
                trackApi.savePrivacyZones(SavePrivacyZonesRequest(base.revision, sealed.nonce, sealed.ciphertext))
            } catch (e: Exception) {
                return@withLock SaveResult.FAILED
            }
            when {
                response.isSuccessful && response.body()?.data?.revision == next.revision -> {
                    lastSyncAt = clock()
                    keep(owner, StoredPrivacyZones(next.revision, maxOf(base.highest, next.revision), zones))
                    return@withLock SaveResult.SAVED
                }
                response.code() == 409 -> Unit
                else -> return@withLock SaveResult.FAILED
            }
        }
        SaveResult.FAILED
    }

    /** Sign-out and erasure: this phone's copies go, and the lock forgets its zone. */
    fun wipe() {
        runCatching { store.wipeAll() }
        synchronized(this) {
            cached = null
            loadedFor = null
            liveZoneId = null
            lastSyncAt = 0
            _zones.value = emptyList()
            _liveZone.value = null
            _knownNow.value = false
        }
    }

    companion object {
        private const val TAG = "PrivacyZones"

        /** The personal key's id, spelled as iOS spells it: the seal binds the id string. */
        const val PERSONAL_KEY = "00000000-0000-0000-0000-000000000000"
        const val FIELD_TAG = "privacy_zones"
        const val SYNC_EVERY_MS = 15 * 60 * 1000L
        private const val ATTEMPTS = 2
    }
}
