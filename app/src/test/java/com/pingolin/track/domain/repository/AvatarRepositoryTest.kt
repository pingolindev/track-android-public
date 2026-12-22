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

import android.graphics.Bitmap
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.AvatarBlobResponse
import com.pingolin.track.data.remote.dto.AvatarShareStateResponse
import com.pingolin.track.data.remote.dto.CircleAvatarResponse
import com.pingolin.track.data.remote.dto.OwnAvatarResponse
import com.pingolin.track.data.remote.dto.PutAvatarRequest
import com.pingolin.track.data.remote.dto.PutAvatarShareRequest
import com.pingolin.track.domain.repository.AvatarRepository.OwnPicture
import com.pingolin.track.domain.repository.AvatarRepository.RosterPicture
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.InMemoryPrefs
import com.pingolin.track.util.HiddenPhotoStore
import com.pingolin.track.util.SessionManager
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.AvatarKeyWrap
import uniffi.pingolin_mobile.AvatarSealed
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MobileException
import java.io.IOException
import java.util.Base64

/**
 * Profile pictures against a server that keeps what it is sent and a crypto manager that opens a picture or a
 * wrap only as what it was made for, as the SDK does. The circles' gate is the real one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AvatarRepositoryTest {

    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val ann = "a0000000-0000-4000-8000-0000000000a1"
    private val ben = "b0000000-0000-4000-8000-0000000000b1"
    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"
    private val work = "f0000000-0000-4000-8000-0000000000f0"

    @After
    fun tearDown() {
        HiddenPhotoStore.prefsFor = originalPrefs
        clearAllMocks()
    }

    private val originalPrefs = HiddenPhotoStore.prefsFor

    // ===== the crypto: what opens what =====

    private data class Wrapped(val circle: String, val version: Int, val owner: String, val avatar: String, val key: String)
    private data class SealedPicture(val key: String, val owner: String, val avatar: String, val image: String)

    private val wraps = mutableListOf<Wrapped>()
    private val ownerWraps = mutableListOf<Wrapped>()
    private val sealed = mutableListOf<SealedPicture>()

    /** What this phone holds of each circle: the version it seals under, and those it opens. */
    private val inUse = mutableMapOf(fam to 3, work to 1)
    private val holds = mutableMapOf(fam to mutableSetOf(1, 2, 3), work to mutableSetOf(1))
    private var personalKey = true
    private var keys = 0

    private fun token(prefix: Int, index: Int, size: Int) = ByteArray(size) { 0 }.also { it[0] = prefix.toByte(); it[1] = (index shr 8).toByte(); it[2] = index.toByte() }
    private fun indexOf(bytes: ByteArray, prefix: Int): Int =
        if (bytes[0].toInt() != prefix) -1 else ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)

    private val crypto: CryptoManager = mockk(relaxed = true) {
        every { getActiveVersion(any()) } answers { inUse[firstArg()] ?: throw MobileException.KeyNotFound("none") }
        every { newestHeldVersion(any()) } answers { holds[firstArg<String>()]?.maxOrNull() }
        every { isBehind(any()) } returns false
        every { hasCircleKeyInUse(any()) } answers { personalKey }
        every { generateAvatarKey() } answers { "key-${++keys}" }
        every { sealAvatar(any(), any(), any(), any()) } answers {
            sealed += SealedPicture(arg(0), arg(1), arg(2), String(arg<ByteArray>(3)))
            AvatarSealed(ByteArray(24), token(1, sealed.lastIndex, 60))
        }
        every { openAvatar(any(), any(), any(), any(), any()) } answers {
            val picture = sealed.getOrNull(indexOf(arg(4), 1)) ?: throw MobileException.DecryptionFailed("no picture")
            if (picture.key != arg<String>(0) || picture.owner != arg<String>(1) || picture.avatar != arg<String>(2)) throw MobileException.DecryptionFailed("not this one's")
            picture.image.toByteArray()
        }
        every { wrapAvatarKeyForCircle(any(), any(), any(), any()) } answers {
            val version = inUse[firstArg<String>()] ?: throw MobileException.KeyNotFound("none")
            wraps += Wrapped(arg(0), version, arg(2), arg(3), arg(1))
            AvatarKeyWrap(version, ByteArray(24), token(2, wraps.lastIndex, 48))
        }
        every { unwrapAvatarKeyForCircle(any(), any(), any(), any(), any(), any()) } answers {
            if (arg<Int>(1) !in holds[firstArg<String>()].orEmpty()) throw MobileException.KeyNotFound("version not held")
            val wrap = wraps.getOrNull(indexOf(arg(5), 2)) ?: throw MobileException.DecryptionFailed("no wrap")
            if (wrap != Wrapped(arg(0), arg(1), arg(2), arg(3), wrap.key)) throw MobileException.DecryptionFailed("not this one's")
            wrap.key
        }
        every { wrapAvatarKeyForSelf(any(), any(), any()) } answers {
            if (!personalKey) throw MobileException.KeyNotFound("No personal key in use")
            ownerWraps += Wrapped("self", 0, arg(1), arg(2), arg(0))
            AvatarKeyWrap(0, ByteArray(24), token(3, ownerWraps.lastIndex, 48))
        }
        every { unwrapAvatarKeyForSelf(any(), any(), any(), any()) } answers {
            if (!personalKey) throw MobileException.KeyNotFound("No personal key held")
            val wrap = ownerWraps.getOrNull(indexOf(arg(3), 3)) ?: throw MobileException.DecryptionFailed("no wrap")
            if (wrap.owner != arg<String>(0) || wrap.avatar != arg<String>(1)) throw MobileException.DecryptionFailed("not this one's")
            wrap.key
        }
    }

    // ===== the server =====

    private class Stored(val avatar: String, val ciphertext: String, val nonce: String, val ownerWrapped: String, val ownerNonce: String)
    private class Share(val avatar: String, val wrapped: String, val nonce: String, val version: Int)

    private val stored = mutableMapOf<String, Stored>()
    /** circle -> member -> their share. */
    private val shared = mutableMapOf<String, MutableMap<String, Share>>()
    private val calls = mutableListOf<String>()
    private val puts = mutableListOf<PutAvatarRequest>()
    private val sharePuts = mutableListOf<Pair<String, PutAvatarShareRequest>>()

    /** What the server answers in place of its own answer to the next calls of a name. */
    private val instead = mutableMapOf<String, ArrayDeque<suspend () -> Response<*>>>()

    private fun <T> ok(data: T?) = Response.success(ApiResponse(success = true, data = data, error = null))
    private fun <T> refused(code: Int, body: String = """{"success":false,"error":"No","error_code":null}"""): Response<T> =
        Response.error(code, body.toResponseBody(null))

    private suspend fun <T> answer(call: String, own: suspend () -> Response<T>): Response<T> {
        calls += call
        val name = call.substringBefore(' ')
        @Suppress("UNCHECKED_CAST")
        return (instead[name]?.removeFirstOrNull()?.invoke() ?: own()) as Response<T>
    }

    private fun onNext(name: String, vararg answers: suspend () -> Response<*>) {
        instead.getOrPut(name) { ArrayDeque() }.addAll(answers)
    }

    private val api: TrackApi = mockk {
        coEvery { getOwnAvatar() } coAnswers {
            answer("own") {
                stored[me]?.let { mine ->
                    ok(
                        OwnAvatarResponse(
                            mine.avatar, mine.ciphertext, mine.nonce, mine.ownerWrapped, mine.ownerNonce,
                            shared.mapNotNull { (circle, rows) -> rows[me]?.takeIf { it.avatar == mine.avatar }?.let { AvatarShareStateResponse(circle, it.version) } },
                        ),
                    )
                } ?: refused(404, """{"success":false,"error":"No photo"}""")
            }
        }
        coEvery { putAvatar(any()) } coAnswers {
            val request = firstArg<PutAvatarRequest>()
            puts += request
            answer("put") { take(request); ok(Unit) }
        }
        coEvery { deleteAvatar() } coAnswers {
            answer("delete") { remove(); ok(Unit) }
        }
        coEvery { putAvatarShare(any(), any()) } coAnswers {
            val circle = firstArg<String>()
            val request = secondArg<PutAvatarShareRequest>()
            sharePuts += circle to request
            answer("share $circle") {
                if (stored[me]?.avatar != request.avatarId) refused(404)
                else {
                    shared.getOrPut(circle) { mutableMapOf() }[me] = Share(request.avatarId, request.wrappedKey, request.nonce, request.keyVersion)
                    ok(Unit)
                }
            }
        }
        coEvery { getCircleAvatars(any()) } coAnswers {
            val circle = firstArg<String>()
            answer("list $circle") {
                ok(shared[circle].orEmpty().map { (user, share) -> CircleAvatarResponse(user, share.avatar, share.wrapped, share.nonce, share.version) })
            }
        }
        coEvery { getMemberAvatar(any(), any()) } coAnswers {
            val circle = firstArg<String>()
            val user = secondArg<String>()
            answer("blob $user") {
                val share = shared[circle]?.get(user)
                val picture = stored[user]?.takeIf { it.avatar == share?.avatar }
                if (picture == null) refused(404) else ok(AvatarBlobResponse(picture.avatar, picture.ciphertext, picture.nonce))
            }
        }
    }

    private fun take(request: PutAvatarRequest) {
        remove()
        stored[me] = Stored(request.avatarId, request.ciphertext, request.nonce, request.ownerWrappedKey, request.ownerWrapNonce)
        for (share in request.shares) shared.getOrPut(share.circleId) { mutableMapOf() }[me] = Share(request.avatarId, share.wrappedKey, share.nonce, share.keyVersion)
    }

    private fun remove() {
        stored.remove(me)
        for (rows in shared.values) rows.remove(me)
    }

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private var ids = 0
    private fun newId() = "%08d-aaaa-4000-8000-00000000000a".format(++ids)

    /** [user] has a picture, [image] its bytes, shared with each circle under the version in use there. Its id. */
    private fun pictureOf(user: String, image: String, vararg circles: String, avatar: String = newId()): String {
        val key = "$user-key-${++keys}"
        sealed += SealedPicture(key, user, avatar, image)
        stored[user] = Stored(avatar, b64(token(1, sealed.lastIndex, 60)), b64(ByteArray(24)), "", "")
        for (circle in circles) share(user, avatar, key, circle, inUse.getValue(circle))
        return avatar
    }

    private fun share(user: String, avatar: String, key: String, circle: String, version: Int) {
        wraps += Wrapped(circle, version, user, avatar, key)
        shared.getOrPut(circle) { mutableMapOf() }[user] = Share(avatar, b64(token(2, wraps.lastIndex, 48)), b64(ByteArray(24)), version)
    }

    /** This account has a picture on the server, shared with each circle under [version]. Its id. */
    private fun ownPicture(image: String = "mine", vararg circles: Pair<String, Int>): String {
        val avatar = newId()
        val key = "own-key-${++keys}"
        sealed += SealedPicture(key, me, avatar, image)
        ownerWraps += Wrapped("self", 0, me, avatar, key)
        stored[me] = Stored(avatar, b64(token(1, sealed.lastIndex, 60)), b64(ByteArray(24)), b64(token(3, ownerWraps.lastIndex, 48)), b64(ByteArray(24)))
        for ((circle, version) in circles) share(me, avatar, key, circle, version)
        return avatar
    }

    // ===== the rest of the phone =====

    private var account: String? = me
    private val session: SessionManager = mockk { every { getUserId() } answers { account } }
    private val circles = linkedMapOf(fam to circle(fam, 3), work to circle(work, 1))

    private fun circle(id: String, version: Int) =
        CircleEntity(id = id, name = id, encryptedKey = null, createdAt = 0, updatedAt = 0, keyVersion = version)

    private val circleDao: CircleDao = mockk {
        coEvery { getAll() } answers { circles.values.toList() }
        coEvery { getById(any()) } answers { circles[firstArg()] }
    }
    private val gate = CurrentKeyGate(circleDao, crypto, mockk(relaxed = true), session, EnglishWords)
    private val locations: LocationRepository = mockk { coEvery { ensurePersonalKeyExists() } answers { personalKey } }

    /** What the pictures' bytes decode to, one bitmap per picture; what doesn't decode isn't in it. */
    private val bitmaps = HashMap<String, Bitmap>()
    private val undecodable = mutableSetOf<String>()

    /** What [image] was opened as. One that was never opened fails here: nothing shown isn't what is expected. */
    private fun opened(image: String): Bitmap = bitmaps[image] ?: throw AssertionError("$image was never opened")
    private var clock = 0L
    private val screen = Any()

    private fun TestScope.repository(inFront: Boolean = true, start: Boolean = false, hidden: InMemoryPrefs = InMemoryPrefs()): AvatarRepository {
        HiddenPhotoStore.prefsFor = { hidden }
        val scope = this
        val repository = AvatarRepository(mockk(relaxed = true), api, circleDao, session, crypto, gate, dagger.Lazy { locations }).also {
            it.scope = scope
            it.now = { clock }
            it.decode = { bytes -> String(bytes).takeIf { image -> image !in undecodable }?.let { image -> bitmaps.getOrPut(image) { mockk() } } }
        }
        if (inFront) repository.setInFront(screen, true)
        if (start) repository.start()
        return repository
    }

    private fun AvatarRepository.shown(circle: String?, user: String): Bitmap? = pictures.value.of(circle, user)?.bitmap
    private fun AvatarRepository.own() = pictures.value.own
    private fun AvatarRepository.ownShown() = (own() as? OwnPicture.Has)?.picture?.bitmap
    private fun AvatarRepository.roster(circle: String, vararg rows: Pair<String, String?>) =
        noteRoster(circle, rows.map { (user, avatar) -> RosterPicture(user, avatar) })
    private fun count(call: String) = calls.count { it == call }

    // ===== this account's own picture =====

    @Test
    fun `the own picture is read once, opened and shown, and its sealed bytes are opened once`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()

        assertSame(opened("mine"), repository.ownShown())
        assertSame("its own marker and row, in any circle and in none", opened("mine"), repository.shown(null, me))
        assertSame(opened("mine"), repository.shown(fam, me.uppercase()))

        repeat(3) { repository.scheduleShareCheck(); repository.start() }
        advanceUntilIdle()
        assertEquals(listOf("own"), calls)
        verify(exactly = 1) { crypto.openAvatar(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `none is the server's own word - a proxy's 404 says nothing, and is asked again`() = runTest {
        onNext("own", { refused<OwnAvatarResponse>(404, "404 page not found") }, { refused<OwnAvatarResponse>(503, "<html>") }, { throw IOException("no network") })
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(OwnPicture.Unknown, repository.own())

        repeat(2) { repository.scheduleShareCheck(); advanceUntilIdle(); assertEquals(OwnPicture.Unknown, repository.own()) }

        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(OwnPicture.None, repository.own())
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(4, count("own"))
    }

    @Test
    fun `nothing is read before the app has started, nor while it isn't in front`() = runTest {
        ownPicture()
        val repository = repository(inFront = false)
        repository.scheduleShareCheck()
        repository.start()
        repository.scheduleShareCheck()
        repository.keysMoved(listOf(fam))
        repository.refreshOwn()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)

        repository.setInFront(screen, true)
        advanceUntilIdle()
        assertEquals(listOf("own"), calls.take(1))
        assertNotNull(repository.ownShown())
    }

    @Test
    fun `in front is by screen - one made again can start before the one before it stops`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(inFront = false)
        val before = Any()
        val after = Any()
        repository.setInFront(before, true)
        repository.setInFront(after, true)
        repository.setInFront(before, false)
        repository.start()
        advanceUntilIdle()
        assertEquals(1, count("own"))
    }

    @Test
    fun `a personal key that comes later opens it, and a replaced one leaves initials with a photo to remove or replace`() = runTest {
        val avatar = ownPicture("mine", fam to 3, work to 1)
        personalKey = false
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(OwnPicture.Has(avatar, null), repository.own())

        personalKey = true
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertSame(opened("mine"), repository.ownShown())
        assertEquals("not read again for it", 1, count("own"))
    }

    @Test
    fun `an own picture this app wouldn't show leaves initials, and isn't opened again`() = runTest {
        val avatar = ownPicture("broken", fam to 3, work to 1)
        undecodable += "broken"
        val repository = repository(start = true)
        advanceUntilIdle()
        repeat(2) { repository.scheduleShareCheck(); advanceUntilIdle() }
        assertEquals(OwnPicture.Has(avatar, null), repository.own())
        verify(exactly = 1) { crypto.openAvatar(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `Settings reads it again after five minutes, and what another device changed is shown`() = runTest {
        ownPicture("first", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        ownPicture("second", fam to 3, work to 1)

        clock += AvatarRepository.OWN_MAX_AGE_MS - 1
        repository.refreshOwn()
        advanceUntilIdle()
        assertEquals(1, count("own"))

        clock += 1
        repository.refreshOwn()
        advanceUntilIdle()
        assertEquals(2, count("own"))
        assertSame(opened("second"), repository.ownShown())

        stored.remove(me)
        clock += AvatarRepository.OWN_MAX_AGE_MS
        repository.refreshOwn()
        advanceUntilIdle()
        assertEquals(OwnPicture.None, repository.own())
    }

    @Test
    fun `saving - sealed under a new key and a new id, wrapped for the owner and each circle, shown at once`() = runTest {
        val repository = repository(start = true)
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()

        val put = puts.single()
        assertEquals(sealed.single(), SealedPicture("key-1", me, put.avatarId, "new"))
        assertEquals("a random UUID", 4, java.util.UUID.fromString(put.avatarId).version())
        assertEquals(listOf(Wrapped("self", 0, me, put.avatarId, "key-1")), ownerWraps)
        assertEquals(listOf(work to 1, fam to 3), put.shares.map { it.circleId to it.keyVersion })
        assertEquals(listOf(Wrapped(work, 1, me, put.avatarId, "key-1"), Wrapped(fam, 3, me, put.avatarId, "key-1")), wraps)
        for (text in listOf(put.nonce, put.ownerWrapNonce, put.shares[0].nonce)) assertEquals(24, Base64.getDecoder().decode(text).size)
        for (text in listOf(put.ownerWrappedKey, put.shares[0].wrappedKey)) assertEquals(48, Base64.getDecoder().decode(text).size)
        assertSame(opened("new"), repository.ownShown())
        assertEquals("nothing left for the share check", emptyList<Any>(), sharePuts)

        // Another one: another key, another id.
        assertTrue(repository.setPicture("newer".toByteArray()))
        advanceUntilIdle()
        assertNotEquals(put.avatarId, puts.last().avatarId)
        assertEquals("key-2", sealed.last().key)
        assertSame(opened("newer"), repository.ownShown())
    }

    @Test
    fun `saving - a circle this phone is behind in gets no wrap`() = runTest {
        circles[fam] = circle(fam, 4)
        val repository = repository()
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals(listOf(work), puts.single().shares.map { it.circleId })
        assertEquals("nor from the share check after it", emptyList<Any>(), sharePuts)
        verify(exactly = 0) { crypto.wrapAvatarKeyForCircle(fam, any(), any(), any()) }
    }

    @Test
    fun `saving - nor one its records say it is behind in, nor one it holds no key of, nor the personal key's slot`() = runTest {
        every { crypto.isBehind(fam) } returns true
        inUse.remove(work)
        circles["self"] = circle("self", 0)
        val slot = com.pingolin.track.util.AccountIds.PERSONAL_SLOT
        circles[slot] = circle(slot, 0)
        inUse[slot] = 1
        inUse["self"] = 1
        val repository = repository()
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), puts.single().shares)
        assertEquals(emptyList<Any>(), sharePuts)
        verify(exactly = 0) { crypto.wrapAvatarKeyForCircle(any(), any(), any(), any()) }
    }

    @Test
    fun `saving - fifty circles by id go with it, the rest by the share check, one at a time`() = runTest {
        circles.clear()
        fun id(i: Int) = "%08d-0000-4000-8000-0000000000c0".format(i)
        for (i in (1..120).shuffled(java.util.Random(5))) {
            circles[id(i)] = circle(id(i), 2)
            inUse[id(i)] = 2
        }
        val repository = repository()
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals((1..50).map { id(it) }, puts.single().shares.map { it.circleId })
        assertEquals((51..120).map { id(it) }, sharePuts.map { it.first })
        assertTrue(sharePuts.all { it.second.avatarId == puts.single().avatarId && it.second.keyVersion == 2 })

        // Each has its share now.
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(70, sharePuts.size)
    }

    @Test
    fun `saving - a circle the server refuses lets the picture go alone, and each circle is asked by itself`() = runTest {
        onNext("put", { refused<Unit>(404) })
        val repository = repository()
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals(listOf(2, 0), puts.map { it.shares.size })
        assertEquals("the same picture, byte for byte", 1, puts.map { it.copy(shares = emptyList()) }.distinct().size)
        assertEquals(listOf(work, fam), sharePuts.map { it.first })
    }

    @Test
    fun `saving that fails changes nothing`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        onNext("put", { refused<Unit>(500) }, { refused<Unit>(429) }, { refused<Unit>(409) }, { throw IOException("no network") }, { refused<Unit>(404) }, { refused<Unit>(404) })
        repeat(5) { assertFalse(repository.setPicture("new".toByteArray())) }
        undecodable += "odd"
        assertFalse("what isn't a picture", repository.setPicture("odd".toByteArray()))
        advanceUntilIdle()
        assertEquals("five tries, one of them twice, and nothing for what isn't a picture", 6, puts.size)
        assertSame(opened("mine"), repository.ownShown())
        assertEquals(emptyList<Any>(), sharePuts)
        // An id names one picture for good (the server refuses other bytes under it): each try has its own.
        assertEquals(5, puts.map { it.avatarId }.distinct().size)
        for ((id, sent) in puts.groupBy { it.avatarId }) assertEquals(id, 1, sent.map { it.ciphertext }.distinct().size)
    }

    @Test
    fun `saving sets the personal key up first, and without one nothing is sent`() = runTest {
        every { crypto.hasCircleKeyInUse(any()) } returns false
        coEvery { locations.ensurePersonalKeyExists() } returns false
        val repository = repository()
        assertFalse(repository.setPicture("new".toByteArray()))
        assertEquals(emptyList<Any>(), puts)

        coEvery { locations.ensurePersonalKeyExists() } returns true
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals(1, puts.size)
    }

    @Test
    fun `a save goes on when the screen that asked goes`() = runTest {
        val arrived = CompletableDeferred<Unit>()
        onNext("put", { arrived.await(); ok(Unit) })
        val repository = repository()
        val asked = launch { repository.setPicture("new".toByteArray()) }
        advanceUntilIdle()
        asked.cancel()
        arrived.complete(Unit)
        advanceUntilIdle()
        assertSame(opened("new"), repository.ownShown())
    }

    @Test
    fun `removing - gone when the server took it, and left when it didn't`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        onNext("delete", { refused<Unit>(500) }, { throw IOException("no network") })
        repeat(2) { assertFalse(repository.removePicture()) }
        assertSame(opened("mine"), repository.ownShown())

        assertTrue(repository.removePicture())
        assertEquals(OwnPicture.None, repository.own())
        assertNull(stored[me])
        circles[fam] = circle(fam, 4)
        inUse[fam] = 4
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertEquals("nothing to share any more", emptyList<Any>(), sharePuts)
    }

    @Test
    fun `a change whose answer is lost - what the server holds is read again, and shown`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()

        // Made on the server, its answer lost: on the way, or something in front of the server answered.
        for (lost in listOf<suspend () -> Response<Unit>>({ throw IOException("timeout") }, { refused(502, "<html>Bad Gateway</html>") })) {
            onNext("put", { take(puts.last()); lost() })
            assertFalse(repository.setPicture("new".toByteArray()))
            advanceUntilIdle()
            assertEquals(puts.last().avatarId, (repository.own() as OwnPicture.Has).avatarId)
            assertSame(opened("new"), repository.ownShown())

            onNext("delete", { remove(); lost() })
            assertFalse(repository.removePicture())
            advanceUntilIdle()
            assertEquals(OwnPicture.None, repository.own())
        }

        // Not made, and no answer either: as it was.
        assertTrue(repository.setPicture("new".toByteArray()))
        onNext("delete", { refused<Unit>(500) })
        onNext("put", { throw IOException("no network") })
        assertFalse(repository.removePicture())
        assertFalse(repository.setPicture("newer".toByteArray()))
        advanceUntilIdle()
        assertSame(opened("new"), repository.ownShown())
        assertEquals("nothing to share again", emptyList<Any>(), sharePuts)
    }

    @Test
    fun `until the server answers, the photo is shown as it was, and nothing more of it is shared`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        onNext("delete", { remove(); throw IOException("no network") })
        onNext("own", { throw IOException("no network") }, { refused<OwnAvatarResponse>(503) })
        assertFalse(repository.removePicture())
        advanceUntilIdle()
        assertSame(opened("mine"), repository.ownShown())
        rotate(fam, 4)
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertSame(opened("mine"), repository.ownShown())
        assertEquals(emptyList<Any>(), sharePuts)
        assertEquals(3, count("own"))

        // Not while Track isn't in front; and once it is, at the next look.
        repository.setInFront(screen, false)
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(3, count("own"))
        repository.setInFront(screen, true)
        advanceUntilIdle()
        assertEquals(OwnPicture.None, repository.own())
        assertEquals(emptyList<Any>(), sharePuts)
    }

    @Test
    fun `a refusal is an answer - nothing is read again for it`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        onNext("delete", { refused<Unit>(429) })
        onNext("put", { refused<Unit>(429) }, { refused<Unit>(409) })
        assertFalse(repository.removePicture())
        repeat(2) { assertFalse(repository.setPicture("new".toByteArray())) }
        advanceUntilIdle()
        assertEquals(1, count("own"))
        assertSame(opened("mine"), repository.ownShown())
    }

    // ===== the share check =====

    private fun rotate(circle: String, version: Int) {
        circles[circle] = circle(circle, version)
        inUse[circle] = version
        holds.getOrPut(circle) { mutableSetOf() } += version
    }

    @Test
    fun `a circle whose key moved on gets a wrap under the new version, once`() = runTest {
        val avatar = ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), sharePuts)

        rotate(fam, 4)
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        val (circle, put) = sharePuts.single()
        assertEquals(fam, circle)
        assertEquals(avatar to 4, put.avatarId to put.keyVersion)
        assertEquals(Wrapped(fam, 4, me, avatar, ownerWraps.single().key), wraps.last())

        repeat(3) { repository.scheduleShareCheck(); advanceUntilIdle() }
        assertEquals(1, sharePuts.size)
    }

    @Test
    fun `a circle joined or created since gets its first`() = runTest {
        val avatar = ownPicture("mine", fam to 3)
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(listOf(work), sharePuts.map { it.first })
        val made = "c4ea7ed0-0000-4000-8000-0000000000c4"
        circles[made] = circle(made, 1)
        inUse[made] = 1
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(listOf(work, made), sharePuts.map { it.first })
        assertTrue(sharePuts.all { it.second.avatarId == avatar })
    }

    @Test
    fun `never while this phone is behind the circle - by its list, its records, or a re-key it owes`() = runTest {
        ownPicture("mine", work to 1)
        circles[fam] = circle(fam, 4)
        val repository = repository(start = true)
        advanceUntilIdle()
        rotate(fam, 4)
        every { crypto.isBehind(fam) } returns true
        repository.scheduleShareCheck()
        advanceUntilIdle()
        every { crypto.isBehind(fam) } returns false
        gate.reKeyPending = { it.id == fam }
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), sharePuts)

        gate.reKeyPending = { false }
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(listOf(fam to 4), sharePuts.map { it.first to it.second.keyVersion })
    }

    @Test
    fun `a newer share that stands ends that one, and the rest go on`() = runTest {
        ownPicture("mine")
        onNext("share", { refused<Unit>(409, """{"success":false,"error":"A newer key is already shared.","error_code":"avatar_share_stale"}""") })
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(listOf(work, fam), sharePuts.map { it.first })
        repeat(2) { repository.scheduleShareCheck(); advanceUntilIdle() }
        assertEquals("not asked again for that version", 2, sharePuts.size)

        rotate(work, 2)
        repository.keysMoved(listOf(work))
        advanceUntilIdle()
        assertEquals("the next version is", listOf(work, fam, work), sharePuts.map { it.first })
    }

    @Test
    fun `no answer, a busy server or too many - tried again on the next call, and never thrown`() = runTest {
        ownPicture("mine")
        onNext("share", { throw IOException("no network") }, { refused<Unit>(503) }, { refused<Unit>(429) }, { refused<Unit>(401) })
        val repository = repository(start = true)
        repeat(6) { repository.scheduleShareCheck(); advanceUntilIdle() }
        // The first that gets none ends that check: the rest would get none either.
        assertEquals(List(4) { work } + listOf(work, fam), sharePuts.map { it.first })
    }

    @Test
    fun `a picture replaced, or a sign-out, ends the check under way`() = runTest {
        val first = ownPicture("mine")
        val replaced = CompletableDeferred<Unit>()
        onNext("share", { replaced.await(); ok(Unit) })
        val repository = repository(start = true)
        advanceUntilIdle()
        assertTrue(repository.setPicture("new".toByteArray()))
        replaced.complete(Unit)
        advanceUntilIdle()
        assertEquals("nothing more of the old one", listOf(work to first), sharePuts.map { it.first to it.second.avatarId })

        rotate(fam, 4)
        rotate(work, 2)
        val left = CompletableDeferred<Unit>()
        onNext("share", { left.await(); ok(Unit) })
        repository.keysMoved(listOf(fam, work))
        advanceUntilIdle()
        repository.wipeInMemory()
        account = null
        left.complete(Unit)
        advanceUntilIdle()
        assertEquals("nothing more of an account that signed out", listOf(work, work), sharePuts.map { it.first })
    }

    @Test
    fun `one check at a time - asked for during one, it runs once more after it`() = runTest {
        ownPicture("mine")
        val answered = CompletableDeferred<Unit>()
        onNext("share", { answered.await(); ok(Unit) })
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(1, sharePuts.size)

        repeat(5) { repository.scheduleShareCheck() }
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertEquals("the one under way is the only one", 1, sharePuts.size)

        rotate(work, 2)
        answered.complete(Unit)
        advanceUntilIdle()
        // Fam's, from the check that was under way; and work's new version, from the one asked for meanwhile.
        assertEquals(listOf(work to 1, fam to 3, work to 2), sharePuts.map { it.first to it.second.keyVersion })
    }

    @Test
    fun `a picture that isn't this account's any more is read again, and the new one is shared`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        // Another device saved another picture, shared with fam alone.
        val newer = ownPicture("newer", fam to 3)
        shared.getValue(work).remove(me)
        rotate(fam, 4)
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertSame(opened("newer"), repository.ownShown())
        assertEquals(2, count("own"))
        assertEquals(setOf(fam to 4, work to 1), sharePuts.drop(1).map { it.first to it.second.keyVersion }.toSet())
        assertTrue(sharePuts.drop(1).all { it.second.avatarId == newer })
    }

    @Test
    fun `a circle left and joined again starts with no wrap`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), sharePuts)
        repository.forgetCircle(work)
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(listOf(work), sharePuts.map { it.first })

        // Or one the list lost by itself, between two checks.
        val kept = circles.remove(fam)!!
        repository.scheduleShareCheck()
        advanceUntilIdle()
        circles[fam] = kept
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(listOf(work, fam), sharePuts.map { it.first })

        // No circles at all, as while the tables are made anew: that says nothing about any of them.
        val all = circles.toMap()
        circles.clear()
        repository.scheduleShareCheck()
        advanceUntilIdle()
        circles.putAll(all)
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertEquals(listOf(work, fam), sharePuts.map { it.first })
    }

    @Test
    fun `in the background a picture that is known is shared, and nothing is fetched`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        repository.setInFront(screen, false)
        calls.clear()
        rotate(fam, 4)
        repository.keysMoved(listOf(fam))
        pictureOf(ann, "ann", fam).let { repository.roster(fam, ann to it, me to "other-picture") }
        advanceUntilIdle()
        assertEquals(listOf("share $fam"), calls)
    }

    @Test
    fun `a circle stored under another spelling of its id is never wrapped for - the gate judges its stored row`() = runTest {
        circles.remove(fam)
        circles[fam.uppercase()] = circle(fam.uppercase(), 9)
        inUse[fam.uppercase()] = 3
        ownPicture("mine", work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        assertTrue(repository.setPicture("new".toByteArray()))
        advanceUntilIdle()
        assertEquals(listOf(work), puts.single().shares.map { it.circleId })
        assertEquals(emptyList<Any>(), sharePuts)
    }

    // ===== other people's pictures =====

    @Test
    fun `a member's picture is fetched once, opened, and shown in the circles whose list names it`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        repository.roster(fam, me to null, ann to avatar, ben to null)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
        assertNull(repository.shown(fam, ben))
        assertNull("not where her row doesn't name it", repository.shown(work, ann))
        assertEquals(listOf("list $fam", "blob $ann"), calls)

        repeat(3) { repository.roster(fam, me to null, ann to avatar, ben to null); advanceUntilIdle() }
        assertEquals("held: nothing more is asked", 2, calls.size)
    }

    @Test
    fun `one person's picture is never drawn for whoever's row the server puts its id on`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        repository.roster(fam, ann to avatar, ben to null)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))

        // Ann's picture is held; the server now lists her picture's id, her wrap and her bytes as Ben's.
        shared.getValue(fam)[ben] = shared.getValue(fam).getValue(ann)
        stored[ben] = stored.getValue(ann)
        repository.roster(fam, ann to avatar, ben to avatar)
        advanceUntilIdle()
        assertNull("initials", repository.shown(fam, ben))
        assertSame(opened("ann"), repository.shown(fam, ann))
        // Nor with Ann's row gone, in another circle, or in another spelling of the id.
        repository.roster(fam, ben to avatar.uppercase())
        shared.getOrPut(work) { mutableMapOf() }[ben] = shared.getValue(fam).getValue(ann)
        repository.roster(work, ben to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ben))
        assertNull(repository.shown(work, ben))
    }

    @Test
    fun `one person's unusable picture is nobody else's`() = runTest {
        // The same id on both rows, both listed before either is fetched: Ann's bytes are no picture, Ben's are.
        val avatar = pictureOf(ann, "broken", fam)
        undecodable += "broken"
        pictureOf(ben, "ben", fam, work, avatar = avatar)
        val repository = repository()
        repository.roster(fam, ann to avatar)
        repository.roster(work, ben to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertSame(opened("ben"), repository.shown(work, ben))
        // Nor when his row turns up beside hers.
        repository.forgetCircle(work)
        repository.roster(fam, ann to avatar, ben to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertSame(opened("ben"), repository.shown(fam, ben))
    }

    @Test
    fun `nor is one that didn't open, or one still on its way`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        // Ann's wrap is under a version this phone doesn't hold; Ben's, with the same id, under the one it does.
        share(ann, avatar, "ann-key-$keys", fam, 9)
        pictureOf(ben, "ben", fam, avatar = avatar)
        val repository = repository()
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        repository.roster(fam, ann to avatar, ben to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertSame(opened("ben"), repository.shown(fam, ben))

        // Another id on two rows, and the first one's bytes never come.
        val other = pictureOf(ann, "ann-2", fam)
        pictureOf(ben, "ben-2", work, avatar = other)
        val never = CompletableDeferred<Unit>()
        onNext("blob", { never.await(); refused<AvatarBlobResponse>(404) })
        repository.roster(fam, ann to other)
        repository.roster(work, ben to other)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertSame(opened("ben-2"), repository.shown(work, ben))
        never.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `the list, the wraps and the bytes must all name the same picture`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        // A row that names another picture than her wrap: nothing is fetched for it.
        repository.roster(fam, ann to newId())
        advanceUntilIdle()
        assertEquals(listOf("list $fam"), calls)
        assertNull(repository.shown(fam, ann))

        // Bytes that name another picture than the row and the wrap: nothing is drawn, and the next list asks again.
        onNext("blob", { ok(AvatarBlobResponse(newId(), stored.getValue(ann).ciphertext, stored.getValue(ann).nonce)) })
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    @Test
    fun `wraps read from a copy that lags behind the member list are asked for again at the next list`() = runTest {
        pictureOf(ann, "first", fam)
        val before = shared.getValue(fam).getValue(ann)
        val second = pictureOf(ann, "second", fam)
        onNext("list", { ok(listOf(CircleAvatarResponse(ann, before.avatar, before.wrapped, before.nonce, before.version))) })
        val repository = repository()
        repository.roster(fam, ann to second)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        verify(exactly = 0) { crypto.unwrapAvatarKeyForCircle(any(), any(), any(), any(), any(), any()) }

        repository.roster(fam, ann to second)
        advanceUntilIdle()
        assertSame(opened("second"), repository.shown(fam, ann))
    }

    @Test
    fun `hidden or replaced while it was on its way, a picture isn't held`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val bytes = AvatarBlobResponse(avatar, stored.getValue(ann).ciphertext, stored.getValue(ann).nonce)
        val repository = repository()

        val hidden = CompletableDeferred<Unit>()
        onNext("blob", { hidden.await(); ok(bytes) })
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        repository.setHidden(ann, true)
        hidden.complete(Unit)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        repository.setHidden(ann, false)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
        assertEquals("fetched again", 2, count("blob $ann"))

        repository.roster(fam, ann to null)
        val replaced = CompletableDeferred<Unit>()
        onNext("blob", { replaced.await(); ok(bytes) })
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        repository.roster(fam, ann to null)
        replaced.complete(Unit)
        advanceUntilIdle()
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
        assertEquals("fetched again", 4, count("blob $ann"))
    }

    @Test
    fun `nothing is fetched while the app isn't in front, and the next list in front is`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository(inFront = false)
        repository.roster(fam, ann to avatar)
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)

        repository.setInFront(screen, true)
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    @Test
    fun `what is on its way when the app leaves the front is let be`() = runTest {
        val avatars = (1..9).map { i -> "%08d-bbbb-4000-8000-0000000000bb".format(i).let { it to pictureOf(it, "p$i", fam) } }
        val repository = repository()
        // The first answer arrives as the app leaves.
        onNext("blob", { repository.setInFront(screen, false); refused<AvatarBlobResponse>(404) })
        repository.roster(fam, *avatars.map { it.first to it.second as String? }.toTypedArray())
        advanceUntilIdle()
        assertTrue("${calls.size} calls", calls.count { it.startsWith("blob") } <= 4)
    }

    @Test
    fun `a ciphertext that is too long, or isn't base64, is refused before it is opened`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        onNext("blob", { ok(AvatarBlobResponse(avatar, b64(ByteArray(131_073)), stored.getValue(ann).nonce)) })
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        verify(exactly = 0) { crypto.openAvatar(any(), any(), any(), any(), any()) }
        assertNull(repository.shown(fam, ann))

        val other = pictureOf(ben, "ben", fam)
        onNext("blob", { ok(AvatarBlobResponse(other, "not base64!", stored.getValue(ben).nonce)) })
        repository.roster(fam, ann to avatar, ben to other)
        advanceUntilIdle()
        verify(exactly = 0) { crypto.openAvatar(any(), any(), any(), any(), any()) }
        assertNull(repository.shown(fam, ben))
    }

    @Test
    fun `what opens and isn't a picture is initials, and isn't fetched again`() = runTest {
        val avatar = pictureOf(ann, "svg", fam)
        undecodable += "svg"
        val repository = repository()
        repeat(3) { repository.roster(fam, ann to avatar); advanceUntilIdle() }
        assertNull(repository.shown(fam, ann))
        assertEquals(listOf("list $fam", "blob $ann"), calls)

        // A new picture is another one.
        val next = pictureOf(ann, "ann", fam)
        repository.roster(fam, ann to next)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    @Test
    fun `a wrap under a version not held is tried again after a while, or when the circle's keys move`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        holds[fam] = mutableSetOf(1, 2)
        val repository = repository()
        repeat(3) { repository.roster(fam, ann to avatar); advanceUntilIdle() }
        assertEquals("asked once, its bytes never", listOf("list $fam"), calls)

        clock += AvatarRepository.REOPEN_GAP_MS
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertEquals(2, count("list $fam"))

        holds.getValue(fam) += 3
        repository.keysMoved(listOf(work))
        advanceUntilIdle()
        assertNull("another circle's keys say nothing about it", repository.shown(fam, ann))
        repository.keysMoved(listOf(fam))
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    @Test
    fun `a wrap that doesn't open in one circle opens the picture through another`() = runTest {
        val avatar = pictureOf(ann, "ann", fam, work)
        holds[fam] = mutableSetOf(1, 2)
        val repository = repository()
        repository.roster(fam, ann to avatar)
        repository.roster(work, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(work, ann))
        assertSame("hers in both, opened once as hers", opened("ann"), repository.shown(fam, ann))
        assertEquals(1, count("blob $ann"))
    }

    @Test
    fun `no answer is asked again at the next list, and not before`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        onNext("list", { throw IOException("no network") }, { refused<List<CircleAvatarResponse>>(503) })
        onNext("blob", { throw IOException("no network") }, { refused<AvatarBlobResponse>(404) })
        val repository = repository()
        repeat(4) {
            repository.roster(fam, ann to avatar)
            advanceUntilIdle()
            assertNull(repository.shown(fam, ann))
        }
        assertEquals(4, count("list $fam"))
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    @Test
    fun `one fetch of one picture, whichever circles' lists name it at once`() = runTest {
        val avatar = pictureOf(ann, "ann", fam, work)
        val answered = CompletableDeferred<Unit>()
        onNext("blob", { answered.await(); ok(AvatarBlobResponse(avatar, stored.getValue(ann).ciphertext, stored.getValue(ann).nonce)) })
        val repository = repository()
        repository.roster(fam, ann to avatar)
        repository.roster(work, ann to avatar)
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertEquals(1, count("blob $ann"))
        assertEquals("a circle's list is read once at a time", 1, count("list $fam"))
        answered.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, count("blob $ann"))
        assertSame(opened("ann"), repository.shown(fam, ann))
        assertSame(opened("ann"), repository.shown(work, ann))
    }

    @Test
    fun `a replaced picture takes the old one's place, and a removed one leaves initials at once`() = runTest {
        val repository = repository()
        val first = pictureOf(ann, "first", fam)
        repository.roster(fam, ann to first)
        advanceUntilIdle()
        val second = pictureOf(ann, "second", fam)
        repository.roster(fam, ann to second)
        assertNull("the old one isn't shown while the new one is on its way", repository.shown(fam, ann))
        advanceUntilIdle()
        assertSame(opened("second"), repository.shown(fam, ann))

        repository.roster(fam, ann to null)
        assertNull(repository.shown(fam, ann))
        // Back, the same one: it had gone from memory.
        repository.roster(fam, ann to second)
        advanceUntilIdle()
        assertEquals(3, count("blob $ann"))
    }

    @Test
    fun `somebody not listed any more, or a circle left, takes their picture from memory`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        repository.forgetCircle(fam)
        assertNull(repository.shown(fam, ann))
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertEquals(2, count("blob $ann"))
    }

    @Test
    fun `an id that is no UUID names no picture`() = runTest {
        val repository = repository()
        repository.roster(fam, ann to "../../etc", ben to "")
        repository.roster("self", ann to newId())
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a hundred pictures are held - a circle with more fetches no more than fit, and doesn't fetch them over and over`() = runTest {
        assertEquals(100, AvatarRepository.MAX_PICTURES)
        val people = (1..130).map { "%08d-cccc-4000-8000-0000000000cc".format(it) }
        val rows = people.map { it to pictureOf(it, "p-$it", fam) as String? }.toTypedArray()
        val repository = repository()
        repeat(3) { repository.roster(fam, *rows); advanceUntilIdle() }
        assertEquals(100, people.count { repository.shown(fam, it) != null })
        assertEquals(100, calls.count { it.startsWith("blob") })

        // Another circle's come in place of those named longest ago.
        val avatar = pictureOf(ann, "ann", work)
        repository.roster(work, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(work, ann))
        assertEquals(99, people.count { repository.shown(fam, it) != null })
    }

    @Test
    fun `this account's own row that disagrees is read again, at most once a minute`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val repository = repository(start = true)
        advanceUntilIdle()
        val newer = ownPicture("newer", fam to 3, work to 1)
        repository.roster(fam, me to newer)
        advanceUntilIdle()
        assertEquals("a copy of the server that lags says nothing for a minute", 1, count("own"))

        clock += AvatarRepository.REREAD_GAP_MS
        repository.roster(fam, me to newer)
        advanceUntilIdle()
        assertSame(opened("newer"), repository.ownShown())
        clock += AvatarRepository.REREAD_GAP_MS
        repository.roster(fam, me to newer)
        repository.roster("00000000-dddd-4000-8000-0000000000dd", me to null)
        advanceUntilIdle()
        assertEquals("it agrees, and a circle it was never shared with says nothing", 2, count("own"))
    }

    // ===== "Hide photo" =====

    @Test
    fun `nothing is done for somebody hidden, and they are shown again when that ends`() = runTest {
        val hiddenAvatar = pictureOf(ann, "ann", fam)
        val avatar = pictureOf(ben, "ben", fam)
        val repository = repository()
        assertFalse(repository.isHidden(ann))
        repository.setHidden(ann, true)
        repository.roster(fam, ann to hiddenAvatar, ben to avatar)
        advanceUntilIdle()
        assertTrue(repository.isHidden(ann))
        assertNull(repository.shown(fam, ann))
        assertSame(opened("ben"), repository.shown(fam, ben))
        assertEquals(listOf("list $fam", "blob $ben"), calls)
        verify(exactly = 0) { crypto.unwrapAvatarKeyForCircle(any(), any(), ann, any(), any(), any()) }

        repository.setHidden(ann, false)
        advanceUntilIdle()
        assertSame("at once, not at the next list", opened("ann"), repository.shown(fam, ann))
        assertFalse(repository.isHidden(ann))

        repository.setHidden(ann, true)
        assertNull("gone at once", repository.shown(fam, ann))
        advanceUntilIdle()
        repository.setHidden(ann, false)
        advanceUntilIdle()
        assertEquals("and from memory: fetched again", 2, count("blob $ann"))
    }

    @Test
    fun `alone with hidden people, a list asks for nothing`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        repository.setHidden(ann, true)
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `whom somebody hid is kept across a sign-out, on this phone`() = runTest {
        val kept = InMemoryPrefs()
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository(hidden = kept)
        repository.setHidden(ann.uppercase(), true)
        advanceUntilIdle()
        repository.wipeInMemory()

        val again = repository(hidden = kept)
        again.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertTrue(again.isHidden(ann))
        assertNull(again.shown(fam, ann))
        assertEquals(emptyList<String>(), calls)
        assertEquals(setOf("$me|$ann"), kept.data.keys)
    }

    @Test
    fun `while whom they hid can't be read, nobody's picture is shown or fetched`() = runTest {
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository()
        HiddenPhotoStore.prefsFor = { throw SecurityException("the keystore is busy") }
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertEquals(emptyList<String>(), calls)

        HiddenPhotoStore.prefsFor = { InMemoryPrefs() }
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertSame(opened("ann"), repository.shown(fam, ann))
    }

    // ===== sign-out, and another account =====

    @Test
    fun `a sign-out drops every picture, and what was on its way is nobody's`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val avatar = pictureOf(ann, "ann", fam)
        val late = pictureOf(ben, "ben", fam)
        val repository = repository(start = true)
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        val answered = CompletableDeferred<Unit>()
        onNext("blob", { answered.await(); ok(AvatarBlobResponse(late, stored.getValue(ben).ciphertext, stored.getValue(ben).nonce)) })
        repository.roster(fam, ann to avatar, ben to late)
        advanceUntilIdle()

        repository.wipeInMemory()
        account = null
        assertEquals(AvatarRepository.Pictures(), repository.pictures.value)
        answered.complete(Unit)
        advanceUntilIdle()
        assertEquals(AvatarRepository.Pictures(), repository.pictures.value)

        // The same account back: everything is read anew.
        account = me
        calls.clear()
        repository.start()
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertEquals(setOf("own", "list $fam", "blob $ann"), calls.toSet())
    }

    @Test
    fun `a save that lands after the sign-out is nobody's here`() = runTest {
        val arrived = CompletableDeferred<Unit>()
        onNext("put", { arrived.await(); ok(Unit) })
        val repository = repository()
        val saving = launch { repository.setPicture("new".toByteArray()) }
        advanceUntilIdle()
        repository.wipeInMemory()
        account = ann
        arrived.complete(Unit)
        saving.join()
        advanceUntilIdle()
        assertNull(repository.ownShown())
        assertNull(repository.shown(null, me))
    }

    @Test
    fun `another account on this phone never sees the one before's`() = runTest {
        ownPicture("mine", fam to 3, work to 1)
        val avatar = pictureOf(ann, "ann", fam)
        val repository = repository(start = true)
        repository.roster(fam, ann to avatar)
        advanceUntilIdle()
        assertNotNull(repository.shown(fam, ann))

        account = ben
        repository.scheduleShareCheck()
        advanceUntilIdle()
        assertNull(repository.shown(fam, ann))
        assertNull(repository.shown(null, me))
        assertEquals(OwnPicture.Unknown, repository.own())
    }

    @Test
    fun `with nobody signed in, or a session store that can't be read, nothing happens`() = runTest {
        account = null
        val repository = repository(start = true)
        repository.roster(fam, ann to pictureOf(ann, "ann", fam))
        repository.keysMoved(listOf(fam))
        repository.refreshOwn()
        assertFalse(repository.setPicture("new".toByteArray()))
        assertFalse(repository.removePicture())
        assertFalse(repository.isHidden(ann))
        repository.setHidden(ann, true)
        repository.forgetCircle(fam)
        every { session.getUserId() } throws SecurityException("Cannot initialize secure session storage.")
        repository.scheduleShareCheck()
        repository.start()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)
        assertEquals(AvatarRepository.Pictures(), repository.pictures.value)
    }
}
