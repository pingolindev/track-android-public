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

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.data.local.TrackDatabase
import com.pingolin.track.data.local.entity.LocationEntity
import com.pingolin.track.data.local.entity.PendingCrossingEntity
import com.pingolin.track.data.local.entity.PlaceAlertEntity
import com.pingolin.track.data.local.entity.PlaceEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.EncryptedPayload
import com.pingolin.track.data.remote.dto.PlaceResponse
import com.pingolin.track.data.remote.dto.UpdatePlaceRequest
import com.pingolin.track.domain.placealerts.PlaceAlertEvaluator
import com.pingolin.track.domain.placealerts.PlaceMoves
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.util.AlertHandler
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import uniffi.pingolin_mobile.Boundary
import uniffi.pingolin_mobile.BoundaryChecker
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData

/**
 * A place that moves, end to end on this phone over the real tables: found by comparing two reads, everyone's standing
 * there forgotten, the new ring judged only from the move on, and the person told when their alert follows it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaceMoveTest {

    private companion object {
        const val HOME = "a0e0aaaa-0000-4000-8000-0000000000aa"
        const val ME = "0e0e0b1c-d2e3-4f40-9a1b-c2d3e4f5a6b7"
        const val ALICE = "a11ce000-0000-4000-8000-00000000a11c"
        const val A = 37.0
        /** 2.2 km north of [A]. */
        const val B = 37.02
        const val MINUTE = 60_000L
    }

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TrackDatabase::class.java)
        .allowMainThreadQueries().build()
    private val api = mockk<TrackApi>(relaxed = true)
    private val crypto = mockk<CryptoManager>()
    private val session = mockk<SessionManager>(relaxed = true) { every { getUserId() } returns ME }
    private val checker = mockk<BoundaryChecker>(relaxed = true)
    private val posted = mutableListOf<Pair<String, Map<String, String>>>()
    private val sent = mutableListOf<UpdatePlaceRequest>()
    private val alertHandler = mockk<AlertHandler> {
        every { handleAlert(any(), any()) } answers { posted += firstArg<String>() to secondArg<Map<String, String>>() }
    }
    /** This phone holds every circle's current key. */
    private val circles = mockk<CircleRepository>(relaxed = true) {
        coEvery { ensureCircleKey(any()) } returns true
        coEvery { holdsCurrentKey(any()) } returns true
    }
    private lateinit var evaluator: PlaceAlertEvaluator
    private lateinit var moves: PlaceMoves
    private lateinit var places: PlaceRepository
    private lateinit var boundaries: BoundaryRepository
    private val now = System.currentTimeMillis()

    /** What the server lists. Sealing is the identity here, so a ciphertext reads as its text. */
    private fun listed(
        latitude: Double,
        sealedAt: Long? = now - MINUTE,
        name: String = "Home",
        isOwner: Boolean = false,
        radius: Int = 150,
        address: String? = null,
    ) = PlaceResponse(
        id = HOME, circleId = null,
        encryptedName = EncryptedPayload("n", name),
        encryptedAddress = address?.let { EncryptedPayload("n", it) },
        encryptedLocation = EncryptedPayload("n", JSONObject().put("latitude", latitude).put("longitude", -122.0).apply { sealedAt?.let { put("timestamp", it) } }.toString()),
        radiusMeters = radius, icon = null, color = null, createdAt = "2026-10-04T00:00:00Z",
        wrappedKey = "w", wrappedKeyNonce = "n",
        alertsEnabled = true, isOwner = isOwner,
    )

    private fun page(vararg rows: PlaceResponse) = Response.success(ApiResponse(success = true, data = rows.toList(), error = null))
    private fun serves(vararg rows: PlaceResponse) {
        coEvery { api.getPlaces(any(), any(), any()) } returns page(*rows)
    }

    private suspend fun held() = db.placeDao().getById(HOME)!!

    private suspend fun alertOnAlice() = db.placeAlertDao().insert(
        PlaceAlertEntity(
            id = "alert-1", placeId = HOME, circleId = null, userId = ME, targetUserId = ALICE,
            alertOnArrival = true, alertOnDeparture = true, dayBucket = 0,
        )
    )

    private suspend fun fix(latitude: Double, at: Long, who: String = ALICE) = evaluator.onLocationsPersisted(
        listOf(LocationEntity(
            circleId = "self", userId = who, deviceId = "d", latitude = latitude, longitude = -122.0, altitude = null,
            speed = null, heading = null, accuracy = null, batteryLevel = null, timestamp = at,
        ))
    )

    @Before
    fun setup() {
        every { crypto.hasCircleKeyInUse(any()) } returns true
        every { crypto.hasCircleKey(any()) } returns true
        every { crypto.unwrapPlaceKey(any(), any(), any()) } returns "place-key"
        every { crypto.decryptWithPlaceKeyV2(any(), any(), any()) } answers { secondArg<EncryptedData>().ciphertext }
        every { crypto.encryptWithPlaceKeyV2(any(), any(), any()) } answers { EncryptedData("n", secondArg()) }
        coEvery { api.updatePlace(any(), capture(sent)) } returns Response.success(ApiResponse<PlaceResponse>(success = true, data = null, error = null))
        evaluator = PlaceAlertEvaluator(
            placeDao = db.placeDao(), placeAlertDao = db.placeAlertDao(), stateDao = db.placeAlertMemberStateDao(),
            eventDao = db.placeAlertEventDao(), shownDao = db.placeAlertShownDao(), notificationDao = db.notificationDao(),
            circleMemberDao = db.circleMemberDao(), sessionManager = session, eventTypeHasher = mockk(relaxed = true),
            alertHandler = { alertHandler }, uxEventBus = mockk(relaxed = true),
            circleRepository = { mockk(relaxed = true) }, words = EnglishWords,
        )
        moves = PlaceMoves(
            { evaluator }, { alertHandler }, checker, db.pendingCrossingDao(), db.placeAlertDao(), db.notificationDao(), EnglishWords,
        )
        places = PlaceRepository(
            tracksApi = api, placeDao = db.placeDao(), placeAlertDao = db.placeAlertDao(), cryptoManager = crypto,
            locationRepository = mockk(relaxed = true), sessionManager = session, circleRepository = { circles },
            pendingChanges = com.pingolin.track.testutil.quietPendingChanges(), words = EnglishWords, placeMoves = moves,
        )
        boundaries = BoundaryRepository(
            tracksApi = api, placeRepository = places, sessionManager = session, cryptoManager = crypto, boundaryChecker = checker,
            boundaryMonitor = mockk(relaxed = true), privacySettingDao = mockk(relaxed = true), circleRepository = mockk(relaxed = true),
            pendingCrossingDao = db.pendingCrossingDao(), pauseIntervals = com.pingolin.track.util.PauseIntervals.inMemory(), words = EnglishWords,
        )
    }

    @After
    fun close() = db.close()

    private fun crossings() = posted.map { it.first }.filter { it != AlertHandler.TYPE_PLACE_MOVED }
    private fun notices() = posted.filter { it.first == AlertHandler.TYPE_PLACE_MOVED }

    // ===== Finding a move =====

    @Test
    fun `a read that finds a new centre dates the move by when it was sealed, and later reads keep that and the order`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        assertNull("a place seen for the first time hasn't moved", held().movedAt)
        db.placeDao().updateSortOrder(HOME, 7)

        serves(listed(B, sealedAt = now - 10 * MINUTE))
        places.refreshPlaces(null)
        assertEquals(now - 10 * MINUTE, held().movedAt)
        assertEquals(B, held().latitude, 0.0)

        serves(listed(B, sealedAt = now - MINUTE, name = "House"))
        places.refreshPlaces(null)
        assertEquals("a rename is no move", now - 10 * MINUTE, held().movedAt)
        assertEquals("House", held().name)
        assertEquals(7, held().sortOrder)
    }

    @Test
    fun `a new radius, or a nudge within the margin, is no move`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        serves(listed(A + 0.0002, radius = 300)) // 22 m, margin 60 m
        places.refreshPlaces(null)
        assertNull(held().movedAt)
        assertEquals(300, held().radius)
        coVerify(exactly = 0) { checker.removeBoundary(any()) }
    }

    @Test
    fun `a read that began before the save that moved the place doesn't move it back`() = runTest {
        serves(listed(A, isOwner = true))
        places.refreshPlaces(null)

        coEvery { api.getPlaces(any(), any(), any()) } coAnswers {
            // The person's save, with its own read, lands while the old list is on its way.
            serves(listed(A, isOwner = true))
            places.updatePlace(HOME, latitude = B, longitude = -122.0, address = "2 New Rd").getOrThrow()
            page(listed(A, isOwner = true))
        }
        val answered = places.refreshPlaces(null).getOrThrow()

        assertEquals(B, held().latitude, 0.0)
        assertEquals("the caller gets what is kept", B, answered.single().latitude, 0.0)
        assertTrue(held().movedAt!! >= now)
    }

    @Test
    fun `a place this phone can't open in one read keeps its row, so a move meanwhile is still found`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        every { crypto.hasCircleKey(any()) } returns false
        places.refreshPlaces(null)
        assertEquals("kept as it was", A, held().latitude, 0.0)

        every { crypto.hasCircleKey(any()) } returns true
        serves(listed(B, sealedAt = now - 10 * MINUTE))
        places.refreshPlaces(null)
        assertEquals(now - 10 * MINUTE, held().movedAt)
    }

    // ===== Judging fixes =====

    @Test
    fun `nobody leaves the old ring, and the next arrival at the new one is told`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        alertOnAlice()
        fix(A, now - 20 * MINUTE)
        assertEquals(true, db.placeAlertMemberStateDao().get(HOME, ALICE)?.isInside)

        serves(listed(B, sealedAt = now - 10 * MINUTE))
        places.refreshPlaces(null)
        assertNull("her standing at the old spot is forgotten", db.placeAlertMemberStateDao().get(HOME, ALICE))

        fix(A, now - 5 * MINUTE)
        assertEquals("still at the old spot: no departure", emptyList<String>(), crossings())

        fix(B, now - MINUTE)
        assertEquals(listOf(AlertHandler.TYPE_PLACE_ARRIVAL), crossings())
    }

    @Test
    fun `a fix from before the move is never judged against the new ring, however late it comes`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        alertOnAlice()
        serves(listed(B, sealedAt = now - 10 * MINUTE))
        places.refreshPlaces(null)

        fix(B, now - 12 * MINUTE)
        assertNull(db.placeAlertMemberStateDao().get(HOME, ALICE))
        fix(B, now - 10 * MINUTE)
        assertNull("at the very moment: not after it", db.placeAlertMemberStateDao().get(HOME, ALICE))

        fix(A, now - 9 * MINUTE)
        assertEquals("the first fix after it says where she stands, and is no crossing", false, db.placeAlertMemberStateDao().get(HOME, ALICE)?.isInside)
        assertEquals(emptyList<String>(), crossings())
    }

    @Test
    fun `my own alert about me forgets the old spot the same way when I move the place`() = runTest {
        serves(listed(A, isOwner = true))
        places.refreshPlaces(null)
        db.placeAlertDao().insert(PlaceAlertEntity(
            id = "alert-1", placeId = HOME, circleId = null, userId = ME, targetUserId = ME,
            alertOnArrival = true, alertOnDeparture = true, dayBucket = 0,
        ))
        fix(A, now - MINUTE, who = ME)

        places.updatePlace(HOME, latitude = B, longitude = -122.0, address = "2 New Rd").getOrThrow()
        assertNull(db.placeAlertMemberStateDao().get(HOME, ME))
        fix(A, held().movedAt!! + 1_000, who = ME)
        assertEquals(emptyList<String>(), crossings())
    }

    @Test
    fun `a move noticed while the clock ran a day ahead doesn't silence the place once it is set back`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        alertOnAlice()
        fix(A, now - 20 * MINUTE)
        val ahead = now + 24 * 60 * MINUTE
        moves.store(listOf(held().copy(latitude = B, movedAt = ahead)), ahead) { db.placeDao().update(held().copy(latitude = B, movedAt = ahead)) }

        // The clock is right again: today's fixes are judged, the first one as no crossing.
        fix(A, now - 5 * MINUTE)
        assertEquals(emptyList<String>(), crossings())
        fix(B, now - MINUTE)
        assertEquals(listOf(AlertHandler.TYPE_PLACE_ARRIVAL), crossings())
        assertFalse("nor are this phone's own crossings dropped", places.crossingOfOldRing(held(), now))
    }

    // ===== This phone's own crossings =====

    @Test
    fun `a moved place is taken out of the native checker before it is loaded again, and an unmoved one isn't`() = runTest {
        serves(listed(A))
        boundaries.loadBoundariesForAllCircles(emptyList())
        serves(listed(A, name = "House"))
        boundaries.loadBoundariesForAllCircles(emptyList())
        coVerify(exactly = 0) { checker.removeBoundary(any()) }

        serves(listed(B))
        boundaries.loadBoundariesForAllCircles(emptyList())
        coVerifyOrder {
            checker.removeBoundary(HOME)
            checker.loadBoundaries(match<List<Boundary>> { it.single().centerLat == B })
        }
    }

    @Test
    fun `crossings of the old ring still waiting are dropped with it, and one after the move isn't`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        fun waiting(place: String) = PendingCrossingEntity(
            placeId = place, userId = ME, deviceId = "d", crossingType = "exit", occurredAtMs = now - 5 * MINUTE, createdAt = now,
        )
        db.pendingCrossingDao().insert(waiting(HOME))
        db.pendingCrossingDao().insert(waiting("other"))

        serves(listed(B, sealedAt = now - 10 * MINUTE))
        places.refreshPlaces(null)

        assertEquals(listOf("other"), db.pendingCrossingDao().getPending().map { it.placeId })
        assertTrue("after the move, before this phone knew", places.crossingOfOldRing(held(), now - 5 * MINUTE))
        assertFalse(places.crossingOfOldRing(held(), System.currentTimeMillis() + 1))
    }

    @Test
    fun `the places count as read lately for ten minutes after a whole read, and not after one that failed`() = runTest {
        var clock = 5_000_000L
        places.elapsedNow = { clock }
        assertFalse(places.placesReadLately())
        serves(listed(A))
        places.refreshPlaces(null)
        clock += 10 * MINUTE
        assertTrue(places.placesReadLately())
        clock += 1
        assertFalse(places.placesReadLately())

        coEvery { api.getPlaces(any(), any(), any()) } throws java.io.IOException("offline")
        assertNull(places.refreshPlacesWhole())
        assertFalse(places.placesReadLately())
    }

    // ===== The notice =====

    @Test
    fun `someone whose alert follows a place another person moved is told once`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        alertOnAlice()
        serves(listed(B))
        places.refreshPlaces(null)
        places.refreshPlaces(null)

        assertEquals("Home", notices().single().second["place_name"])
        val row = db.notificationDao().observeAll().first().single()
        assertEquals("Place moved", row.title)
        assertEquals("Home was moved. Your alert follows it.", row.body)
        assertTrue("never asked of the server", row.id.startsWith(NotificationRepository.LOCAL_ID_PREFIX))
        assertNotNull(notices().single().second["alert_id"])
    }

    @Test
    fun `no notice for the owner, without a live alert, or for a nudge`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        serves(listed(B))
        places.refreshPlaces(null)
        assertEquals("no alert", 0, notices().size)

        alertOnAlice()
        serves(listed(B + 0.0002))
        places.refreshPlaces(null)
        assertEquals("a nudge", 0, notices().size)

        serves(listed(A, isOwner = true))
        places.refreshPlaces(null)
        assertEquals("the owner moved it, on another phone", 0, notices().size)
    }

    // ===== Saving =====

    @Test
    fun `a move sends the new spot and its address, and an empty one when it has none`() = runTest {
        serves(listed(A, isOwner = true, address = "1 Old Rd"))
        places.refreshPlaces(null)

        places.updatePlace(HOME, latitude = B, longitude = -122.0, address = "2 New Rd").getOrThrow()
        assertEquals("2 New Rd", sent.last().encryptedAddress?.ciphertext)
        assertEquals(B, JSONObject(sent.last().encryptedLocation!!.ciphertext).getDouble("latitude"), 0.0)
        assertEquals("2 New Rd", held().address)

        serves(listed(B, isOwner = true, address = "2 New Rd"))
        places.updatePlace(HOME, latitude = A, longitude = -122.0).getOrThrow()
        assertEquals("sent, not left out: the server keeps an address left out", "", sent.last().encryptedAddress?.ciphertext)
        assertNull(held().address)
    }

    @Test
    fun `a rename sends no address, and the spot where the place is now, moved on another device or not`() = runTest {
        serves(listed(A, isOwner = true, address = "1 Old Rd"))
        places.refreshPlaces(null)
        // Moved on another device while an editor here stayed open, and this phone hasn't read it yet.
        serves(listed(B, isOwner = true, address = "2 New Rd"))

        places.updatePlace(HOME, name = "House").getOrThrow()

        assertNull(sent.last().encryptedAddress)
        assertEquals(B, JSONObject(sent.last().encryptedLocation!!.ciphertext).getDouble("latitude"), 0.0)
        assertEquals("2 New Rd", held().address)
    }

    @Test
    fun `with the places unreadable nothing is sent, since the place may be elsewhere by now`() = runTest {
        serves(listed(A, isOwner = true))
        places.refreshPlaces(null)
        coEvery { api.getPlaces(any(), any(), any()) } throws java.io.IOException("offline")

        assertTrue(places.updatePlace(HOME, name = "House").isFailure)
        assertEquals(0, sent.size)
        assertEquals("Home", held().name)
    }

    @Test
    fun `a pick is judged against where the place is now, so its address goes with it`() = runTest {
        serves(listed(A, isOwner = true, address = "1 Old Rd"))
        places.refreshPlaces(null)
        serves(listed(B, isOwner = true, address = "2 New Rd"))

        // Next door to where this phone last knew it, far from where it is.
        places.updatePlace(HOME, latitude = A + 0.0001, longitude = -122.0, address = "3 Next Door").getOrThrow()

        assertEquals("3 Next Door", sent.last().encryptedAddress?.ciphertext)
        assertEquals("3 Next Door", held().address)
    }

    @Test
    fun `a nudge is saved where the person put it and keeps the address`() = runTest {
        serves(listed(A, isOwner = true, address = "1 Old Rd"))
        places.refreshPlaces(null)

        places.updatePlace(HOME, latitude = A + 0.0001, longitude = -122.0, address = "3 Next Door").getOrThrow()

        assertNull(sent.last().encryptedAddress)
        assertEquals(A + 0.0001, held().latitude, 0.0)
        assertEquals("1 Old Rd", held().address)
        assertNull(held().movedAt)

        places.updatePlace(HOME, latitude = A + 0.0001, longitude = -122.0, address = "3 Next Door", addressPicked = true).getOrThrow()
        assertEquals("picked from the search: the person chose that address", "3 Next Door", sent.last().encryptedAddress?.ciphertext)
        assertEquals("3 Next Door", held().address)
        assertNull("and still no move", held().movedAt)
    }

    @Test
    fun `a place taken away and shared again elsewhere starts afresh`() = runTest {
        serves(listed(A))
        places.refreshPlaces(null)
        alertOnAlice()
        fix(A, now - 20 * MINUTE)
        serves()
        places.refreshPlaces(null)
        serves(listed(B))
        places.refreshPlaces(null)
        alertOnAlice()

        fix(A, now - 5 * MINUTE)
        assertEquals("no departure from a place she was never seen at", emptyList<String>(), crossings())
    }

    // ===== Other writers of a whole place =====

    /** An older circle place, sealed under its circle's key: no key of its own. */
    private fun older(latitude: Double) = listed(latitude, isOwner = true).copy(circleId = "c-1", wrappedKey = null, wrappedKeyNonce = null)

    private val resealed = mutableListOf<com.pingolin.track.data.remote.dto.MigratePlaceToEnvelopeRequest>()

    private fun olderPlacesOpen() {
        every { crypto.decryptLocation(any(), any()) } throws RuntimeException("not the SDK's form")
        every { crypto.decryptDataV2(any(), any(), any()) } answers { secondArg<EncryptedData>().ciphertext }
        every { crypto.generatePlaceKey() } returns "new-key"
        every { crypto.wrapPlaceKey(any(), any(), any(), any()) } returns mockk(relaxed = true) {
            every { wrappedKey } returns "w"
            every { wrappedKeyNonce } returns "n"
        }
        val ok = Response.success(ApiResponse(success = true, data = Unit, error = null))
        coEvery { api.migratePlaceToEnvelope(any(), capture(resealed)) } returns ok
        coEvery { api.sharePlace(any(), any()) } returns ok
    }

    @Test
    fun `sharing an older circle place seals it where it is now, not where this phone last knew it`() = runTest {
        olderPlacesOpen()
        serves(older(A))
        places.refreshPlaces(null)
        serves(older(B))

        places.sharePlaceWithCircle(HOME, "c-2").getOrThrow()

        assertEquals(B, JSONObject(resealed.single().encryptedLocation.ciphertext).getDouble("latitude"), 0.0)
        assertEquals("c-2", held().sharedCircles)
        assertEquals(B, held().latitude, 0.0)
    }

    @Test
    fun `an older circle place isn't shared when the places can't be read`() = runTest {
        olderPlacesOpen()
        serves(older(A))
        places.refreshPlaces(null)
        coEvery { api.getPlaces(any(), any(), any()) } throws java.io.IOException("offline")

        assertTrue(places.sharePlaceWithCircle(HOME, "c-2").isFailure)
        assertEquals(0, resealed.size)
        coVerify(exactly = 0) { api.sharePlace(any(), any()) }
        coVerify(exactly = 0) { api.createPlace(any()) }
    }

    @Test
    fun `sharing doesn't put back a spot the place moved from meanwhile`() = runTest {
        olderPlacesOpen()
        serves(listed(A, isOwner = true))
        places.refreshPlaces(null)
        coEvery { api.sharePlace(any(), any()) } coAnswers {
            // A refresh finds the move while the share is on its way.
            serves(listed(B, isOwner = true))
            places.refreshPlaces(null)
            Response.success(ApiResponse(success = true, data = Unit, error = null))
        }

        places.sharePlaceWithCircle(HOME, "c-2").getOrThrow()

        assertEquals(B, held().latitude, 0.0)
        assertNotNull(held().movedAt)
        assertEquals("c-2", held().sharedCircles)
    }

    @Test
    fun `copying a circle's places reads where they are first, and copies nothing when it can't`() = runTest {
        olderPlacesOpen()
        serves(older(A))
        places.refreshPlaces(null)
        coEvery { api.getPlaces(any(), any(), any()) } throws java.io.IOException("offline")
        assertTrue(places.copyAllPlacesToCircle("c-1", "c-2").isFailure)
        coVerify(exactly = 0) { api.createPlace(any()) }

        serves(older(B))
        every { crypto.encryptDataV2(any(), any(), any()) } answers { EncryptedData("n", secondArg()) }
        places.copyAllPlacesToCircle("c-1", "c-2")
        coVerify(exactly = 1) { api.createPlace(match { JSONObject(it.encryptedLocation.ciphertext).getDouble("latitude") == B }) }
    }
}
