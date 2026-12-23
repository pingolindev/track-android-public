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

import com.google.gson.Gson
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.data.local.dao.QueuedCircleLocationDao
import com.pingolin.track.data.local.entity.PrivacySettingEntity
import com.pingolin.track.data.local.entity.QueuedCircleLocationEntity
import com.pingolin.track.data.local.entity.SosAlertEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import com.pingolin.track.data.remote.dto.EncryptedPayload
import com.pingolin.track.data.remote.dto.PlaceResponse
import com.pingolin.track.data.remote.dto.PrivacyZonesBlob
import com.pingolin.track.domain.privacyzones.PrivacyZone
import com.pingolin.track.domain.privacyzones.PrivacyZoneCodec
import com.pingolin.track.domain.privacyzones.PrivacyZoneList
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.privacyzones.PrivacyZoneStore
import com.pingolin.track.domain.privacyzones.StoredPrivacyZones
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.FakeSosAlertDao
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import uniffi.pingolin_mobile.EnvelopeEncryptedLocation
import uniffi.pingolin_mobile.KeyWrap
import uniffi.pingolin_mobile.MobileException
import uniffi.pingolin_mobile.OpenedText
import uniffi.pingolin_mobile.PersonalKeyVerdict
import uniffi.pingolin_mobile.PqOnlyKept
import uniffi.pingolin_mobile.RetiredCopyKeep
import uniffi.pingolin_mobile.SessionEncryptedData
import java.io.IOException

/**
 * An account whose personal key was replaced, with its places and privacy zones still sealed under the old one, on a
 * phone that was handed only the new one: the old key is kept to read with, before anything is read with the new one.
 * The repositories are the real ones; the SDK is a stand-in with its two personal slots, and so is the server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReplacedPersonalKeysTest {

    private val self = LocationRepository.SELF_CIRCLE_ID
    private val nil = LocationRepository.SELF_CIRCLE_UUID
    private val me = "be5e1f00-0000-4000-8000-0000000000be"
    private val ann = "a11ce000-0000-4000-8000-00000000000a"
    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"
    private val work = "f0000000-0000-4000-8000-0000000000f0"

    /** The requests, the keys that came and what was read again, in order. */
    private val events = mutableListOf<String>()

    // ===== the SDK: a seal is "key|text" and opens in a slot that holds the key =====

    private val inUse = mutableMapOf<String, String>()
    private val kept = mutableMapOf<String, MutableSet<String>>()
    private var restoredIdentities = 0
    private var root = true

    /** The keys whose copy doesn't open here, and those the SDK refuses. */
    private val closed = mutableSetOf<String>()
    private val refused = mutableSetOf<String>()

    /** What the SDK was offered, in order: the key, when it was replaced, and the record it was offered with. */
    private data class Offer(val account: String, val key: String, val replacedAt: Long, val recorded: String)
    private val offers = mutableListOf<Offer>()

    private fun use(slot: String, key: String) {
        val before = inUse.put(slot, key)
        if (before != null && before != key) kept.getOrPut(slot) { mutableSetOf() } += before
    }

    private fun open(slot: String, sealed: String): String {
        val (key, text) = sealed.split("|", limit = 2)
        if (inUse[slot] != key && key !in kept[slot].orEmpty()) throw MobileException.DecryptionFailed("not under a key held here")
        return text
    }

    private fun pseudonym(key: String?, account: String = me) = "$account under $key"

    /** As the SDK decides on a copy: only on the recorded key, and into every slot that holds one. */
    private fun keep(offer: Offer): RetiredCopyKeep {
        if (inUse.isEmpty() || inUse.values.any { pseudonym(it, offer.account) != offer.recorded }) return RetiredCopyKeep.NOT_YET
        if (offer.key in closed) return RetiredCopyKeep.CANNOT_OPEN
        if (offer.key in refused) return RetiredCopyKeep.REFUSED
        val lacking = inUse.keys.filter { offer.key != inUse[it] && offer.key !in kept[it].orEmpty() }
        for (slot in lacking) kept.getOrPut(slot) { mutableSetOf() } += offer.key
        return if (lacking.isEmpty()) RetiredCopyKeep.ALREADY_HELD else RetiredCopyKeep.ADDED
    }

    private val crypto = mockk<CryptoManager>(relaxed = true) {
        every { ownPqOnly(any()) } returns PqOnlyKept.NONE
        every { hasPqRoot() } answers { root }
        every { previousIdentityCount() } answers { restoredIdentities.toUInt() }
        every { hasCircleKeyInUse(any()) } answers { firstArg<String>() in inUse || firstArg<String>() in listOf(fam, work) }
        every { hasCircleKey(any()) } answers { firstArg<String>() in inUse || firstArg<String>() in listOf(fam, work) }
        every { hasActiveSessionKey(any()) } returns true
        every { envelopeEncryptLocationV2(any(), any()) } answers {
            val circle = secondArg<List<String>>().single()
            sent += Sent(circle, firstArg<uniffi.pingolin_mobile.Location>().latitude, elapsed())
            EnvelopeEncryptedLocation("c", "n", 0, listOf(KeyWrap(circle, "n", "w")))
        }
        every { encryptLocationWithSessionKey(any(), any()) } answers {
            sent += Sent(firstArg(), secondArg<uniffi.pingolin_mobile.Location>().latitude, elapsed())
            SessionEncryptedData(EncryptedData("n", "c"), "c:1")
        }
        every { deriveUserPseudonym(any(), any()) } answers {
            pseudonym(inUse[firstArg()] ?: throw MobileException.KeyNotFound("no key in use"), secondArg())
        }
        every { storeCircleKey(nil, any(), any(), any(), any(), any(), any(), any()) } answers {
            use(nil, secondArg<String>().substringAfter(':'))
            events += "new key"
        }
        every { copyPersonalKey(any(), any()) } answers { use(secondArg(), inUse.getValue(firstArg())) }
        every { personalCopySupersededByReset(any(), any()) } returns false
        every { adoptPersonalKey(any(), any(), any(), any(), any(), any()) } answers {
            use(nil, secondArg<String>().substringAfter(':'))
            PersonalKeyVerdict.ADOPT
        }
        every { encryptDataV2(any(), any(), any()) } answers { EncryptedData("n", inUse.getValue(firstArg()) + "|" + secondArg<String>()) }
        every { decryptDataV2(any(), any(), any()) } answers { open(firstArg(), secondArg<EncryptedData>().ciphertext) }
        every { decryptDataV2Opened(any(), any(), any()) } answers {
            val sealed = secondArg<EncryptedData>().ciphertext
            OpenedText(open(firstArg(), sealed), if (sealed.startsWith(inUse[firstArg()] + "|")) 1 else 0)
        }
        every { unwrapPlaceKey(any(), any(), any()) } answers { open(firstArg(), secondArg()) }
        every { decryptWithPlaceKeyV2(any(), any(), any()) } answers { secondArg<EncryptedData>().ciphertext }
        every { keepRetiredPersonalCopy(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            // The key by its name, from the wrap or, for a seal alone, from the seal.
            val copy = secondArg<String>().ifEmpty { arg<String?>(5).orEmpty() }
            val offer = Offer(firstArg(), copy.substringAfter(':'), arg(8), arg(9))
            offers += offer
            keep(offer).also { events += "offer ${offer.key}: $it" }
        }
    }

    // ===== the server =====

    /** The personal key the server hands out, and the one the account's record names. */
    private var published = "new"
    private var recorded: String? = "new"

    /** The personal key the account's zones are sealed under. */
    private var zonesUnder = "old"

    /** The replaced copies as the server's JSON has them, the one replaced last first. */
    private var replaced = listOf(replacedCopy("old", "2026-10-14T17:00:00.123456Z"))

    /** What answers in place of the server's own answer, by request, one at a time. */
    private val instead = mutableMapOf<String, ArrayDeque<suspend () -> Response<*>>>()

    /** The connection is up and nothing comes back. */
    private var silent = false

    /** How long an answer takes, by request. */
    private val slow = mutableMapOf<String, Long>()

    private fun <T> ok(data: T?) = Response.success(ApiResponse(success = true, data = data, error = null))
    private fun error(code: Int): Response<*> = Response.error<Any>(code, """{"success":false,"error":"No"}""".toResponseBody(null))

    private fun next(request: String, vararg answers: suspend () -> Response<*>) {
        instead.getOrPut(request) { ArrayDeque() }.addAll(answers)
    }

    private suspend fun <T> answer(request: String, own: () -> Response<T>): Response<T> {
        events += request
        if (silent) awaitCancellation()
        slow[request]?.let { delay(it) }
        @Suppress("UNCHECKED_CAST")
        return (instead[request]?.removeFirstOrNull()?.invoke() ?: own()) as Response<T>
    }

    private fun replacedCopy(key: String, at: String?, fields: String = """"encrypted_circle_key":{"nonce":"n:","ciphertext":"$key"},"ephemeral_public_key":"e",""") =
        Gson().fromJson(
            """{"circle_id":"$nil",$fields"key_version":1,"wrap_signature":"s"${at?.let { ""","retired_at":"$it"""" }.orEmpty()}}""",
            CircleKeyBundleResponse::class.java,
        )

    private val home = PrivacyZone("0f1e2d3c-0000-4000-8000-000000000001", "Home", 52.52, 13.405, 500)

    private val api = mockk<TrackApi>(relaxed = true) {
        coEvery { getSelfKey(any()) } coAnswers {
            answer("self-key") {
                ok(
                    CircleKeyBundleResponse(
                        circleId = nil, encryptedCircleKey = EncryptedPayload("n:", published), ephemeralPublicKey = "e", keyVersion = 1,
                        wrapSignature = "s", userPseudonym = recorded?.let { pseudonym(it, account!!) },
                    ),
                )
            }
        }
        coEvery { listRetiredSelfKeys(any()) } coAnswers {
            val seals = firstArg<Int?>()
            answer("replaced") { ok(replaced.filter { seals == 1 || it.encryptedCircleKey != null }) }
        }
        coEvery { getPrivacyZones() } coAnswers {
            answer("zones") { ok(PrivacyZonesBlob(1, "n", zonesUnder + "|" + PrivacyZoneCodec.encode(PrivacyZoneList(1, listOf(home))))) }
        }
        coEvery { getPlaces(any(), any(), any()) } coAnswers {
            answer("places") {
                ok(
                    listOf(
                        PlaceResponse(
                            id = "a0e0aaaa-0000-4000-8000-0000000000aa", circleId = null,
                            encryptedName = EncryptedPayload("n", "Home"), encryptedAddress = null,
                            encryptedLocation = EncryptedPayload("n", """{"latitude":52.52,"longitude":13.405}"""),
                            radiusMeters = 150, icon = null, color = null, createdAt = "2026-10-04T00:00:00Z",
                            wrappedKey = "old|the place's key", wrappedKeyNonce = "n", isOwner = true,
                        ),
                    ),
                )
            }
        }
    }

    // ===== the phone =====

    private var account: String? = me
    private val session = mockk<SessionManager>(relaxed = true) {
        every { getUserId() } answers { account }
        every { getDeviceId() } returns "d-1"
        every { isDeviceRegistered() } returns true
        // No stream opens here: a position is sealed for its circle, and then waits for one.
        every { getAccessToken() } returns null
    }
    private val sos = FakeSosAlertDao()

    /** A position sealed for a circle, and how long after the start of the test. */
    private data class Sent(val circle: String, val latitude: Double, val at: Long)

    private val sent = mutableListOf<Sent>()
    private var elapsed: () -> Long = { 0 }

    private val settings = mockk<PrivacySettingDao>().also { dao ->
        coEvery { dao.get(any()) } answers { PrivacySettingEntity(circleId = firstArg(), updatedAt = 0) }
    }

    private val pauses = com.pingolin.track.util.PauseIntervals.inMemory()

    /** The points kept for a circle from before. */
    private var keptBefore = emptyList<QueuedCircleLocationEntity>()
    private val queue = mockk<QueuedCircleLocationDao>(relaxed = true) {
        coEvery { circleIds() } answers { keptBefore.map { it.circleId }.distinct() }
        coEvery { oldest(any(), any()) } answers { keptBefore.filter { it.circleId == firstArg<String>() } }
        coEvery { insert(any()) } answers { events += "kept for ${firstArg<QueuedCircleLocationEntity>().circleId}" }
        coEvery { deleteById(any()) } answers { keptBefore = keptBefore.filter { it.id != firstArg<Long>() } }
    }
    private var clock = 5_000_000L

    private class Memory : PrivacyZoneStore {
        var stored: StoredPrivacyZones? = null
        override fun read() = stored
        override fun write(stored: StoredPrivacyZones) { this.stored = stored }
        override fun wipeAll() { stored = null }
    }

    private lateinit var zones: PrivacyZoneRepository
    private lateinit var locations: LocationRepository
    private lateinit var places: PlaceRepository

    /** What the reload of the places and their geofences waits for. */
    private var reload = CompletableDeferred(Unit)

    /** The app, started: what the SDK's store holds stays, and nothing else is known yet. */
    private fun TestScope.start() {
        elapsed = { currentTime }
        zones = PrivacyZoneRepository(mockk(relaxed = true), api, crypto, session).also { it.store = Memory() }
        locations = LocationRepository(
            locationProvider = mockk(relaxed = true),
            locationDao = mockk(relaxed = true),
            pendingLocationDao = mockk(relaxed = true),
            circleDao = mockk(relaxed = true),
            privacySettingDao = settings,
            tracksApi = api,
            authApi = mockk(relaxed = true),
            sessionManager = session,
            tokenRefresher = mockk(relaxed = true),
            cryptoManager = crypto,
            uxEventBus = com.pingolin.track.util.UxEventBus(),
            queueMonitor = mockk(relaxed = true),
            circleRepository = { mockk<CircleRepository>(relaxed = true) { coEvery { ensurePrivacyPrimed(any()) } returns true } },
            boundaryRepository = {
                mockk<BoundaryRepository> {
                    coEvery { loadBoundariesForAllCircles(any()) } coAnswers { events += "geofences"; reload.await(); Result.success(1) }
                }
            },
            placeAlertEvaluator = mockk(relaxed = true),
            currentKeyGate = CurrentKeyGate(mockk(relaxed = true), crypto, sos, session, EnglishWords),
            queuedCircleLocationDao = queue,
            approximateMembers = com.pingolin.track.util.ApproximateMembersStore.inMemory(),
            newestOwnFix = com.pingolin.track.location.NewestOwnFix(session),
            pauseIntervals = pauses,
            approximateIntervals = com.pingolin.track.util.ApproximateIntervals.inMemory(),
            words = EnglishWords,
            privacyZones = zones,
            avatars = { mockk<AvatarRepository> { every { scheduleShareCheck() } answers { events += "picture" } } },
        )
        locations.elapsedNow = { clock }
        locations.replacedKeys.scope = backgroundScope
        places = PlaceRepository(
            tracksApi = api, placeDao = mockk(relaxed = true), placeAlertDao = mockk(relaxed = true), cryptoManager = crypto,
            locationRepository = locations, sessionManager = session, circleRepository = { mockk(relaxed = true) },
            pendingChanges = com.pingolin.track.testutil.quietPendingChanges(), words = EnglishWords,
            placeMoves = com.pingolin.track.testutil.quietPlaceMoves(),
        )
    }

    /** This phone signed in after the replacement, and nothing kept the old key then. */
    private fun holdsOnlyTheNewKey() {
        use(self, "new")
        use(nil, "new")
    }

    private fun lists() = events.count { it == "replaced" }
    private val added = "offer old: ADDED"

    private suspend fun placesHere(circleId: String? = null) = places.refreshPlaces(circleId).getOrThrow().map { it.name }

    // ===== When it runs =====

    @Test
    fun `a sign-in after a replacement has the old key before the zones are first read`() = runTest {
        start()

        assertTrue(locations.ensurePersonalKeyExists())

        assertEquals(listOf("self-key", "new key", "replaced", "self-key", added, "zones"), events.take(6))
        assertEquals(listOf(home), zones.zones.value)
        assertEquals("and they are read once", 1, events.count { it == "zones" })
    }

    @Test
    fun `a sign-in where nothing was replaced has the zones as soon as the key is there`() = runTest {
        replaced = emptyList()
        zonesUnder = "new"
        start()
        // The app looks at them as it opens, before the key has come.
        assertFalse(zones.syncIfDue())
        events.clear()

        assertTrue(locations.ensurePersonalKeyExists())

        assertEquals(listOf("self-key", "new key", "replaced", "zones"), events)
        assertEquals(listOf(home), zones.zones.value)
    }

    @Test
    fun `zones known before the key came are not read again for it`() = runTest {
        replaced = emptyList()
        start()
        next("zones", { ok<PrivacyZonesBlob>(null) })
        assertTrue("none saved", zones.syncIfDue())
        events.clear()

        assertTrue(locations.ensurePersonalKeyExists())
        runCurrent()

        assertEquals(listOf("self-key", "new key", "replaced"), events)
    }

    @Test
    fun `zones that don't open are not asked for here at every send`() = runTest {
        holdsOnlyTheNewKey()
        replaced = emptyList()
        start()

        repeat(3) { assertTrue(locations.ensurePersonalKeyExists()) }

        assertFalse("the send asks for them itself", "zones" in events)
        assertFalse(zones.known())
    }

    @Test
    fun `a sign-in that reads the places first has it before them`() = runTest {
        start()

        assertEquals(listOf("Home"), placesHere())

        assertTrue(events.indexOf(added) in 0 until events.indexOf("places"))
        assertTrue(zones.known())
    }

    @Test
    fun `a phone that signed in before this was done has it at its next start, on its way to a send`() = runTest {
        holdsOnlyTheNewKey()
        start()

        assertTrue(locations.ensurePersonalKeyExists())

        assertTrue("known when the send goes on", zones.known())
        assertEquals(listOf(home), zones.zones.value)
        assertEquals(setOf("old"), kept[self])
        assertEquals(setOf("old"), kept[nil])
    }

    @Test
    fun `a phone that has its zones sends on meanwhile, and its places wait for the key`() = runTest {
        holdsOnlyTheNewKey()
        start()
        next("zones", { ok<PrivacyZonesBlob>(null) })
        assertTrue("none saved", zones.sync())
        val list = CompletableDeferred<Unit>()
        next("replaced", { list.await(); ok(replaced) })

        assertTrue(locations.ensurePersonalKeyExists())
        assertFalse(added in events)

        val read = async { placesHere() }
        runCurrent()
        assertFalse("places" in events)
        list.complete(Unit)
        assertEquals(listOf("Home"), read.await())
        assertEquals("one pass for both", 1, lists())
    }

    @Test
    fun `a phone that sends nothing has it before it reads the places, those of a circle too`() = runTest {
        holdsOnlyTheNewKey()
        start()

        assertEquals("the list has the personal places whichever circle was asked about", listOf("Home"), placesHere(fam))
        assertTrue(events.indexOf(added) in 0 until events.indexOf("places"))
    }

    @Test
    fun `a phone that is only ever woken has it`() = runTest {
        holdsOnlyTheNewKey()
        start()

        locations.onSilentWake()

        assertTrue(added in events)
        assertTrue(zones.known())
    }

    @Test
    fun `what may open now is read again, the zones first, then the places, then the picture`() = runTest {
        holdsOnlyTheNewKey()
        start()

        locations.ensurePersonalKeyExists()
        runCurrent()

        assertEquals(listOf(added, "zones", "geofences", "picture"), events.takeLast(4))
    }

    @Test
    fun `nothing is read again where no key was lacking`() = runTest {
        holdsOnlyTheNewKey()
        replaced = emptyList()
        start()
        locations.keepReplacedPersonalKeys()
        runCurrent()
        assertEquals("one request in the life of the process", listOf("replaced"), events)

        events.clear()
        replaced = listOf(replacedCopy("old", null))
        kept[self] = mutableSetOf("old")
        kept[nil] = mutableSetOf("old")
        start()
        locations.keepReplacedPersonalKeys()
        runCurrent()
        assertEquals(listOf("replaced", "self-key", "offer old: ALREADY_HELD"), events)
    }

    @Test
    fun `once it is done, a send or a read of the places asks for nothing more`() = runTest {
        holdsOnlyTheNewKey()
        start()
        locations.ensurePersonalKeyExists()
        runCurrent()
        events.clear()

        repeat(3) {
            clock += 24 * 60 * 60_000L
            assertTrue(locations.ensurePersonalKeyExists())
            placesHere(fam)
        }

        assertEquals(listOf("places", "places", "places"), events)
    }

    @Test
    fun `without a personal key here there is nothing to ask for yet`() = runTest {
        start()
        locations.keepReplacedPersonalKeys()
        placesHere(fam)
        assertEquals(listOf("places"), events)
    }

    // ===== No answer is not "none" =====

    @Test
    fun `an error, or an answer without the list, is asked about again, and not at every send`() = runTest {
        holdsOnlyTheNewKey()
        start()
        val answers = listOf<suspend () -> Response<*>>(
            { error(403) },
            { error(404) },
            { Response.success(ApiResponse(success = false, data = listOf<CircleKeyBundleResponse>(), error = "No")) },
            { ok<List<CircleKeyBundleResponse>>(null) },
        )
        next("replaced", *answers.toTypedArray())

        var pause = ReplacedPersonalKeys.AGAIN_MS
        for (tries in 1..answers.size) {
            locations.ensurePersonalKeyExists()
            assertEquals(tries, lists())
            clock += pause - 1
            locations.ensurePersonalKeyExists()
            assertEquals("not before its pause is over", tries, lists())
            clock += 1
            pause *= 2
        }
        assertTrue("nothing was concluded", offers.isEmpty())
        assertFalse(zones.known())

        locations.ensurePersonalKeyExists()
        assertTrue(added in events)
        assertTrue(zones.known())
    }

    @Test
    fun `misses in a row are never more than about half an hour apart`() = runTest {
        holdsOnlyTheNewKey()
        start()
        next("replaced", *Array(12) { suspend { error(404) } })
        repeat(12) {
            locations.keepReplacedPersonalKeys()
            clock += 32 * 60_000L
        }
        assertEquals(12, lists())
        locations.keepReplacedPersonalKeys()
        assertTrue(added in events)
    }

    /** [answer] eight times in a row, asked for once a minute, and then the server's own. */
    private fun askedEveryMinuteThrough(answer: suspend (Int) -> Response<*>) = runTest {
        holdsOnlyTheNewKey()
        start()
        next("replaced", *Array(8) { suspend { answer(it) } })
        repeat(8) {
            locations.keepReplacedPersonalKeys()
            locations.keepReplacedPersonalKeys()
            assertEquals(it + 1, lists())
            clock += ReplacedPersonalKeys.AGAIN_MS
        }
        assertTrue(offers.isEmpty())

        locations.keepReplacedPersonalKeys()
        assertTrue(added in events)
    }

    @Test
    fun `offline, it is asked again a minute later, however long that lasts`() = askedEveryMinuteThrough { throw IOException("offline") }

    @Test
    fun `a server that can't answer now is asked again a minute later too, so an outage lasts no longer here`() =
        askedEveryMinuteThrough { error(listOf(500, 502, 503, 504, 429, 429, 503, 429)[it]) }

    @Test
    fun `a sign-in ends the pause after a refusal`() = runTest {
        holdsOnlyTheNewKey()
        start()
        next("replaced", { error(401) })
        locations.keepReplacedPersonalKeys()
        locations.keepReplacedPersonalKeys()
        assertEquals("the pause", 1, lists())

        // Over a forced sign-out: the keys are still here, and so is this process.
        locations.onSignedIn()
        locations.keepReplacedPersonalKeys()

        assertEquals(2, lists())
        assertTrue(added in events)
    }

    @Test
    fun `a request without an answer holds a send for a quarter of a minute at most`() = runTest {
        holdsOnlyTheNewKey()
        start()
        next("replaced", { awaitCancellation() })
        assertTrue(locations.ensurePersonalKeyExists())
        assertEquals(15_000L, currentTime)
        assertTrue(offers.isEmpty())

        runCurrent()
        clock += ReplacedPersonalKeys.AGAIN_MS
        locations.keepReplacedPersonalKeys()
        assertTrue("given up, and asked again", added in events)
    }

    @Test
    fun `a slow connection holds a caller no longer than that either, and the keys come behind it`() = runTest {
        holdsOnlyTheNewKey()
        start()
        slow["replaced"] = 10_000
        slow["self-key"] = 10_000

        locations.keepReplacedPersonalKeys()
        assertEquals(15_000L, currentTime)
        assertTrue(offers.isEmpty())

        advanceTimeBy(5_001)
        assertTrue(added in events)
        assertTrue(zones.known())
    }

    // ===== An own SOS =====

    private suspend fun raiseSos() = sos.insert(
        SosAlertEntity(
            id = "5050aaaa-0000-4000-8000-0000000000aa", circleId = fam, userId = me, status = "active",
            latitude = null, longitude = null, acknowledgedBy = null, createdAt = 0, resolvedAt = null,
        ),
    )

    private fun fix() = android.location.Location("test").apply {
        latitude = 52.53
        longitude = 13.38
        time = System.currentTimeMillis()
    }

    /** A point kept for [fam] an hour ago, whose pauses this phone has read since. */
    private fun keepsOneFromBefore() {
        val then = System.currentTimeMillis() - 60 * 60_000
        keptBefore = listOf(QueuedCircleLocationEntity(id = 7, circleId = fam, latitude = 52.4, longitude = 13.1, timestamp = then, createdAt = then))
        pauses.observe(fam, notSharing = false, deadlineMs = null, server = emptyList())
    }

    @Test
    fun `an own SOS's positions wait for no answer, and those for another circle are kept`() = runTest {
        holdsOnlyTheNewKey()
        keepsOneFromBefore()
        start()
        raiseSos()
        silent = true

        withTimeout(60_000) {
            repeat(3) { locations.sendEnvelopeLocation(listOf(fam, work), fix(), null) }
            locations.sendLocation(fam, fix(), null)
        }

        assertEquals("each at once and exact, with nothing from before in its way", List(4) { Sent(fam, 52.53, 0) }, sent)
        assertEquals(3, events.count { it == "kept for $work" })
        runCurrent()
        assertEquals("what is asked for beside them is asked once", listOf("self-key"), events.filterNot { it.startsWith("kept for") })
    }

    @Test
    fun `beside an own SOS's positions the keys come, and the zones`() = runTest {
        holdsOnlyTheNewKey()
        start()
        raiseSos()

        assertTrue(locations.ensurePersonalKeyExists())
        assertEquals("nothing was waited for", emptyList<String>(), events)

        runCurrent()
        assertTrue(added in events)
        assertTrue(zones.known())
    }

    @Test
    fun `zones that only waited to be read come beside an own SOS's positions too, with one request at a time`() = runTest {
        holdsOnlyTheNewKey()
        replaced = emptyList()
        zonesUnder = "new"
        start()
        raiseSos()
        slow["zones"] = 10_000
        next("zones", { throw IOException("offline") })

        repeat(3) {
            locations.sendEnvelopeLocation(listOf(fam), fix(), null)
            advanceTimeBy(4_000)
        }
        assertEquals("the first has failed by now", 1, events.count { it == "zones" })
        assertFalse(zones.known())

        locations.sendEnvelopeLocation(listOf(fam), fix(), null)
        advanceTimeBy(60_000)
        assertEquals("asked again with the next position", 2, events.count { it == "zones" })
        assertTrue(zones.known())
        assertEquals(listOf(0L, 4_000L, 8_000L, 12_000L), sent.map { it.at })
    }

    @Test
    fun `what goes wrong beside an own SOS's positions stops none of them, and not the app`() = runTest {
        // The account's key is another one by now, and this phone's storage refuses to note that it was taken.
        use(self, "before")
        use(nil, "before")
        every { session.setUnusableSelfKeyCopy(any()) } throws IllegalStateException("not written")
        start()
        raiseSos()

        repeat(2) {
            locations.sendEnvelopeLocation(listOf(fam), fix(), null)
            runCurrent()
        }

        assertEquals("the key was taken", "new", inUse[nil])
        assertEquals(2, sent.size)
    }

    @Test
    fun `without an SOS, what was kept waits for the zones and goes before the position sent now`() = runTest {
        holdsOnlyTheNewKey()
        start()
        next("zones", { throw IOException("offline") })
        assertTrue(locations.ensurePersonalKeyExists())
        assertFalse(zones.known())

        keepsOneFromBefore()
        locations.sendLocation(fam, fix(), null)

        assertEquals(listOf("from before", "now"), sent.map { if (it.latitude == 52.53) "now" else "from before" })
    }

    @Test
    fun `with the zones known, what was kept for the circle goes before an SOS's position as before any other`() = runTest {
        holdsOnlyTheNewKey()
        start()
        locations.ensurePersonalKeyExists()
        assertTrue(zones.known())
        raiseSos()

        keepsOneFromBefore()
        locations.sendEnvelopeLocation(listOf(fam), fix(), null)
        assertEquals(listOf("from before", "now"), sent.map { if (it.latitude == 52.53) "now" else "from before" })

        sent.clear()
        keepsOneFromBefore()
        locations.sendLocation(fam, fix(), null)
        assertEquals(listOf("from before", "now"), sent.map { if (it.latitude == 52.53) "now" else "from before" })
    }

    @Test
    fun `without the account's record no copy is offered, and the list is read again with it`() = runTest {
        holdsOnlyTheNewKey()
        start()
        for (without in listOf<suspend () -> Response<*>>({ error(500) }, { ok<CircleKeyBundleResponse>(null) })) {
            next("self-key", without)
            locations.keepReplacedPersonalKeys()
            clock += 10 * ReplacedPersonalKeys.AGAIN_MS
        }
        recorded = null
        locations.keepReplacedPersonalKeys()
        assertEquals(3, lists())
        assertTrue(offers.isEmpty())

        clock += 10 * ReplacedPersonalKeys.AGAIN_MS
        recorded = "new"
        events.clear()
        locations.keepReplacedPersonalKeys()
        assertEquals("the record is read after the list", listOf("replaced", "self-key", added, "zones"), events.take(4))
    }

    // ===== The copies =====

    @Test
    fun `every copy is offered, the one replaced last first, with its time in seconds`() = runTest {
        holdsOnlyTheNewKey()
        closed += "closed"
        refused += "refused"
        // Out of order, in both spellings the server has for a time, one that says nothing and one without any.
        replaced = listOf(
            replacedCopy("odd", "some day"),
            replacedCopy("old", "2026-10-14T17:00:00.123456Z"),
            replacedCopy("none", null),
            replacedCopy("closed", "2026-10-14T19:00:00.123456+00:00"),
            replacedCopy("refused", "2026-10-14T18:00:00+00:00"),
        )
        start()

        locations.keepReplacedPersonalKeys()

        val five = 1_791_997_200L // 2026-10-14T17:00:00Z
        val record = pseudonym("new")
        assertEquals(
            listOf(
                Offer(me, "closed", five + 7200, record), Offer(me, "refused", five + 3600, record), Offer(me, "old", five, record),
                Offer(me, "odd", 0, record), Offer(me, "none", 0, record),
            ),
            offers,
        )
        assertEquals(setOf("old", "odd", "none"), kept[self])
        clock += 24 * 60 * 60_000L
        locations.keepReplacedPersonalKeys()
        assertEquals("one that can't be used is no reason to ask again", 1, lists())
    }

    @Test
    fun `a copy goes to the SDK as it was served, a seal alone without a wrap`() = runTest {
        holdsOnlyTheNewKey()
        replaced = listOf(
            replacedCopy("old", null, """"encrypted_circle_key":{"nonce":"n:","ciphertext":"old"},"ephemeral_public_key":"e","pq_wrap":"w","pq_wrap_signature":"ps","pq_wrap_signature_mldsa":"pm","""),
            replacedCopy("sealed", null, """"pq_wrap":"p:sealed","pq_wrap_signature":"ps","pq_wrap_signature_mldsa":"pm",""").copy(wrapSignature = null),
        )
        start()

        locations.keepReplacedPersonalKeys()

        verify(exactly = 1) { crypto.keepRetiredPersonalCopy(me, "n:old", "e", 1, "s", "w", "ps", "pm", 0, pseudonym("new")) }
        verify(exactly = 1) { crypto.keepRetiredPersonalCopy(me, "", "", 1, null, "p:sealed", "ps", "pm", 0, pseudonym("new")) }
    }

    @Test
    fun `a phone behind on the current key takes no copy, and starts again from a new list`() = runTest {
        holdsOnlyTheNewKey()
        published = "newest"
        recorded = "newest"
        replaced = listOf(replacedCopy("new", "2026-10-15T17:00:00Z"), replacedCopy("old", "2026-10-14T17:00:00Z"))
        start()

        locations.keepReplacedPersonalKeys()
        assertEquals("the first says enough", listOf("replaced", "self-key", "offer new: NOT_YET"), events)
        locations.keepReplacedPersonalKeys()
        assertEquals("not at the next send", 1, lists())

        // It takes the current key: no waiting for the pause.
        locations.onSilentWake()
        assertEquals("newest", inUse[self])
        assertEquals(2, lists())
        assertTrue(events.containsAll(listOf("offer new: ALREADY_HELD", added)))
        assertTrue(zones.known())
        verify(exactly = 2) { crypto.beginBulkKeyImport() }
        verify(exactly = 2) { crypto.endBulkKeyImport() }
    }

    @Test
    fun `an account's record that is put right later is found at the next try`() = runTest {
        holdsOnlyTheNewKey()
        recorded = "another"
        start()
        locations.keepReplacedPersonalKeys()
        assertEquals("offer old: NOT_YET", events.last())

        recorded = "new"
        clock += ReplacedPersonalKeys.AGAIN_MS
        locations.keepReplacedPersonalKeys()

        assertEquals(2, lists())
        assertTrue(added in events)
    }

    @Test
    fun `one the SDK fails on keeps none of the others back, and is offered again later`() = runTest {
        holdsOnlyTheNewKey()
        replaced = listOf(replacedCopy("odd", "2026-10-15T17:00:00Z"), replacedCopy("old", "2026-10-14T17:00:00Z"))
        every { crypto.keepRetiredPersonalCopy(any(), "n:odd", any(), any(), any(), any(), any(), any(), any(), any()) } throws IllegalStateException("no")
        start()

        locations.keepReplacedPersonalKeys()
        assertTrue(added in events)
        assertTrue("and what it opens is read", zones.known())

        clock += ReplacedPersonalKeys.AGAIN_MS
        locations.keepReplacedPersonalKeys()
        assertEquals(2, lists())
    }

    // ===== When it is asked again =====

    @Test
    fun `after the account's newer key is taken here the list is read again`() = runTest {
        holdsOnlyTheNewKey()
        start()
        locations.ensurePersonalKeyExists()
        assertEquals(1, lists())

        // Another phone replaces the key; this one adopts it. Meanwhile the list grew by one this phone never held.
        published = "newest"
        recorded = "newest"
        replaced = listOf(replacedCopy("new", null), replacedCopy("between", null), replacedCopy("old", null))
        locations.onSilentWake()

        assertEquals(2, lists())
        assertEquals(setOf("new", "between", "old"), kept[nil])
    }

    @Test
    fun `a slot that gets its key later gets the replaced ones too`() = runTest {
        use(self, "new")
        start()
        placesHere()
        assertEquals(setOf("old"), kept[self])

        assertTrue(locations.ensurePersonalKeyExists())

        assertEquals("new", inUse[nil])
        assertEquals("the slot the zones open in", setOf("old"), kept[nil])
        assertTrue(zones.known())
    }

    @Test
    fun `an identity restored here is a reason to look again`() = runTest {
        holdsOnlyTheNewKey()
        closed += "old"
        start()
        locations.ensurePersonalKeyExists()
        assertEquals("offer old: CANNOT_OPEN", events.last())

        // Loaded a little after the start, as every identity is.
        restoredIdentities = 1
        closed.clear()
        locations.ensurePersonalKeyExists()

        assertEquals(2, lists())
        assertTrue(zones.known())
    }

    @Test
    fun `a restore that brings only an identity's other keys is one too`() = runTest {
        holdsOnlyTheNewKey()
        restoredIdentities = 1
        closed += "old"
        start()
        locations.ensurePersonalKeyExists()

        closed.clear()
        locations.onIdentitiesRestored()

        assertEquals(2, lists())
        assertTrue(zones.known())
    }

    @Test
    fun `copies that are a seal alone are asked for once the account's root is here`() = runTest {
        holdsOnlyTheNewKey()
        root = false
        replaced = listOf(replacedCopy("old", null, """"pq_wrap":"p:old","pq_wrap_signature":"ps",""").copy(wrapSignature = null))
        start()
        locations.keepReplacedPersonalKeys()
        assertTrue(offers.isEmpty())

        root = true
        locations.keepReplacedPersonalKeys()
        assertEquals(2, lists())
        assertTrue(added in events)
    }

    @Test
    fun `keys gone from the running app come back with the replaced ones`() = runTest {
        start()
        locations.ensurePersonalKeyExists()
        inUse.clear()
        kept.clear()

        assertTrue(locations.ensurePersonalKeyExists())
        runCurrent()

        assertEquals(2, lists())
        assertEquals(setOf("old"), kept[self])
    }

    // ===== Accounts, and callers that go away =====

    @Test
    fun `another account's sign-in starts from its own list`() = runTest {
        start()
        locations.ensurePersonalKeyExists()
        runCurrent()

        locations.wipeInMemory()
        zones.wipe()
        inUse.clear()
        kept.clear()
        account = ann
        published = "hers"
        recorded = "hers"
        replaced = listOf(replacedCopy("her old one", null))
        offers.clear()
        assertTrue(locations.ensurePersonalKeyExists())

        assertEquals(listOf(Offer(ann, "her old one", 0, pseudonym("hers", ann))), offers)
        assertEquals(setOf("her old one"), kept[self])
        assertFalse("sealed under a key she never had", zones.known())
    }

    @Test
    fun `the same account signed in again reads the list again`() = runTest {
        start()
        locations.ensurePersonalKeyExists()
        locations.wipeInMemory()
        // The sign-in gave the slots their key before anybody asked here.
        kept.clear()

        locations.keepReplacedPersonalKeys()

        assertEquals(2, lists())
        assertEquals(setOf("old"), kept[self])
    }

    @Test
    fun `a sign-out in the middle of it keeps nothing and reads nothing`() = runTest {
        holdsOnlyTheNewKey()
        start()
        val list = CompletableDeferred<Unit>()
        next("replaced", { list.await(); ok(replaced) })
        val send = launch { locations.keepReplacedPersonalKeys() }
        runCurrent()
        assertEquals(listOf("replaced"), events)

        locations.wipeInMemory()
        list.complete(Unit)
        runCurrent()

        assertTrue("whoever waited goes on", send.isCompleted)
        assertEquals(listOf("replaced"), events)
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `a sign-out while the zones are read again stops the rest`() = runTest {
        holdsOnlyTheNewKey()
        start()
        val answer = CompletableDeferred<Unit>()
        next("zones", { answer.await(); error(500) })
        val send = launch { locations.keepReplacedPersonalKeys() }
        runCurrent()
        assertEquals("zones", events.last())

        locations.wipeInMemory()
        answer.complete(Unit)
        runCurrent()

        assertTrue(send.isCompleted)
        assertEquals("zones", events.last())
    }

    @Test
    fun `a sign-out while the places are read again leaves the picture`() = runTest {
        holdsOnlyTheNewKey()
        start()
        reload = CompletableDeferred()
        locations.keepReplacedPersonalKeys()
        runCurrent()
        assertEquals("geofences", events.last())

        locations.wipeInMemory()
        reload.complete(Unit)
        runCurrent()

        assertEquals("geofences", events.last())
    }

    @Test
    fun `a caller that goes away leaves it whole`() = runTest {
        holdsOnlyTheNewKey()
        start()
        val list = CompletableDeferred<Unit>()
        next("replaced", { list.await(); ok(replaced) })
        val screen = launch { placesHere(fam) }
        runCurrent()
        screen.cancel()
        list.complete(Unit)
        runCurrent()

        assertEquals(listOf("replaced", "self-key", added, "zones", "geofences", "picture"), events)
        assertTrue(zones.known())
    }

    @Test
    fun `callers at the same time share one`() = runTest {
        holdsOnlyTheNewKey()
        start()
        val list = CompletableDeferred<Unit>()
        next("replaced", { list.await(); ok(replaced) })
        val callers = List(3) { launch { locations.keepReplacedPersonalKeys(); assertTrue(zones.known()) } }
        runCurrent()
        list.complete(Unit)
        callers.forEach { it.join() }

        assertEquals(1, lists())
        assertEquals(1, offers.size)
    }
}
