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
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.data.local.entity.PendingCrossingEntity
import com.pingolin.track.data.local.entity.PlaceEntity
import com.pingolin.track.data.local.entity.PrivacySettingEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CrossingCodes
import com.pingolin.track.data.remote.dto.ReportBoundaryCrossingRequest
import com.pingolin.track.data.remote.dto.ReportBoundaryCrossingResponse
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.util.PauseIntervals
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import java.io.IOException

/**
 * A place's crossings reach the server in the order they happened, over the real queue: "left" and then "arrived"
 * would tell people someone is where they no longer are.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CrossingOrderTest {

    private companion object {
        const val HOME = "place-home"
        const val WORK = "place-work"
        const val ME = "user-me"
        const val CIRCLE = "circle-family"
        const val MINUTE = 60_000L
    }

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TrackDatabase::class.java)
        .allowMainThreadQueries().build()
    private val queue = db.pendingCrossingDao()
    private val now = System.currentTimeMillis()

    /** What the server took, as "place crossing". */
    private val landed = mutableListOf<String>()
    private var answer: suspend (ReportBoundaryCrossingRequest) -> Response<ApiResponse<ReportBoundaryCrossingResponse>> = { ok() }

    private val api = mockk<TrackApi> {
        coEvery { reportBoundaryCrossing(any()) } coAnswers {
            val request = firstArg<ReportBoundaryCrossingRequest>()
            answer(request).also { if (it.isSuccessful) landed += "${request.placeId} ${request.eventTypeHash}" }
        }
    }
    private val places = mockk<PlaceRepository> {
        every { placesReadLately() } returns true
        every { crossingOfOldRing(any(), any()) } returns false
        coEvery { getPlace(any()) } answers { place(firstArg()) }
    }
    private val crypto = mockk<CryptoManager> {
        every { hasCircleKey(any()) } returns true
        every { encryptDataV2(any(), any(), any()) } returns EncryptedData(nonce = "n", ciphertext = "c")
        // The hash is the crossing itself here, so a request can be read.
        every { computeEventTypeHash(any(), any()) } answers { secondArg() }
    }

    /** The record of pauses: a privacy row came just now, unless a test starts it over. */
    private val pauses = PauseIntervals.inMemory().apply { observe(CIRCLE, notSharing = false, deadlineMs = null, server = emptyList()) }
    private var sharing = true
    private var privacyReads = 0

    /** What reading the circle's privacy row does; nothing while there is no answer. */
    private var privacyRead: () -> Unit = {}

    private val boundaries = BoundaryRepository(
        tracksApi = api, placeRepository = places,
        sessionManager = mockk<SessionManager>(relaxed = true) { every { isLoggedIn() } returns true },
        cryptoManager = crypto, boundaryChecker = mockk(relaxed = true), boundaryMonitor = mockk(relaxed = true),
        privacySettingDao = mockk<PrivacySettingDao> { coEvery { this@mockk.get(any<String>()) } answers { PrivacySettingEntity(circleId = CIRCLE, shareRealtime = sharing, updatedAt = 0L) } },
        circleRepository = mockk(relaxed = true) {
            coEvery { holdsCurrentKey(any()) } returns true
            coEvery { refreshPrivacy(CIRCLE) } coAnswers { privacyReads++; privacyRead() }
        },
        pendingCrossingDao = queue,
        pauseIntervals = pauses,
        words = EnglishWords,
    )

    @After
    fun close() = db.close()

    private fun place(id: String) = PlaceEntity(
        id = id, circleId = PlaceRepository.PERSONAL_CIRCLE_ID, name = id, address = null, latitude = 37.0, longitude = -122.0,
        radius = 150, icon = null, color = null, createdAt = 0L, updatedAt = 0L, sharedCircles = CIRCLE,
    )

    private fun ok() = Response.success(ApiResponse(success = true, data = ReportBoundaryCrossingResponse(eventId = "e", notificationsSent = 0), error = null))
    private fun refusal(status: Int) = Response.error<ApiResponse<ReportBoundaryCrossingResponse>>(status, "{}".toResponseBody())
    private val down: suspend (ReportBoundaryCrossingRequest) -> Response<ApiResponse<ReportBoundaryCrossingResponse>> = { throw IOException("down") }

    private suspend fun crossed(type: String, minutesAgo: Int, at: String = HOME) =
        boundaries.reportCrossingFromMonitor(at, ME, "device-1", type, now - minutesAgo * MINUTE)

    private suspend fun waits(type: String, minutesAgo: Int, at: String = HOME) = queue.insert(
        PendingCrossingEntity(placeId = at, userId = ME, deviceId = "device-1", crossingType = type, occurredAtMs = now - minutesAgo * MINUTE, createdAt = now)
    )

    private suspend fun waiting() = queue.getPending().map { "${it.placeId} ${it.crossingType}" }

    @Test
    fun `a report says which code is which, one that waited too, and goes without them when one can't be made`() = runTest {
        val sent = mutableListOf<ReportBoundaryCrossingRequest>()
        every { crypto.computeEventTypeHash(any(), any()) } answers { "${firstArg<String>()} ${secondArg<String>()}" }
        answer = { sent += it; ok() }
        waits("enter", minutesAgo = 5)

        crossed("exit", minutesAgo = 0)

        val codes = CrossingCodes(CIRCLE, enter = "$CIRCLE enter", exit = "$CIRCLE exit")
        assertEquals(listOf("$CIRCLE enter" to codes, "$CIRCLE exit" to codes), sent.map { it.eventTypeHash to it.codes })

        every { crypto.computeEventTypeHash(any(), "enter") } throws IllegalStateException("no key")
        assertTrue(crossed("exit", minutesAgo = 0).isSuccess)
        assertEquals("$CIRCLE exit" to null, sent.last().let { it.eventTypeHash to it.codes })
    }

    @Test
    fun `each circle a place is shared into gets its own key's codes`() = runTest {
        val sent = mutableListOf<ReportBoundaryCrossingRequest>()
        val other = "circle-friends"
        pauses.observe(other, notSharing = false, deadlineMs = null, server = emptyList())
        coEvery { places.getPlace(any()) } answers { place(firstArg()).copy(sharedCircles = "$CIRCLE,$other") }
        every { crypto.computeEventTypeHash(any(), any()) } answers { "${firstArg<String>()} ${secondArg<String>()}" }
        answer = { sent += it; ok() }

        crossed("enter", minutesAgo = 0)

        assertEquals(setOf(CIRCLE, other), sent.mapNotNull { it.codes?.circleId }.toSet())
        sent.forEach { assertEquals(it.eventTypeHash, it.codes?.enter) }
    }

    @Test
    fun `an arrival that failed goes before the departure after it`() = runTest {
        answer = down
        assertTrue(crossed("enter", minutesAgo = 5).isFailure)
        answer = { ok() }

        assertTrue(crossed("exit", minutesAgo = 0).isSuccess)

        assertEquals(listOf("$HOME enter", "$HOME exit"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `while the arrival still fails, both wait in order, and a later pass sends them so`() = runTest {
        answer = down
        crossed("enter", minutesAgo = 5)
        // Only the arrival fails now: the departure would go through if it were tried.
        answer = { if (it.eventTypeHash == "enter") refusal(503) else ok() }

        assertTrue(crossed("exit", minutesAgo = 0).isFailure)

        assertEquals(emptyList<String>(), landed)
        assertEquals(listOf("$HOME enter", "$HOME exit"), waiting())

        answer = { ok() }
        assertEquals(2, boundaries.syncPendingCrossings().getOrThrow())
        assertEquals(listOf("$HOME enter", "$HOME exit"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `a new report is kept while an older one is on its way, and goes once, after it`() = runTest {
        waits("enter", minutesAgo = 5)
        val asked = CompletableDeferred<Unit>()
        val slow = CompletableDeferred<Unit>()
        answer = { if (it.eventTypeHash == "enter") { asked.complete(Unit); slow.await() }; ok() }
        val exit = launch { crossed("exit", minutesAgo = 0) }
        asked.await()

        assertEquals("nothing is lost if the app ends here", listOf("$HOME enter", "$HOME exit"), waiting())

        slow.complete(Unit)
        exit.join()
        assertEquals(listOf("$HOME enter", "$HOME exit"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `another place's report goes at once`() = runTest {
        waits("enter", minutesAgo = 5)
        answer = { if (it.placeId == HOME) refusal(503) else ok() }

        assertTrue(crossed("exit", minutesAgo = 0, at = WORK).isSuccess)

        assertEquals(listOf("$WORK exit"), landed)
        assertEquals(listOf("$HOME enter"), waiting())
    }

    @Test
    fun `another place's report goes while this place's is still on its way`() = runTest {
        val slow = CompletableDeferred<Unit>()
        answer = { if (it.placeId == HOME) slow.await(); ok() }
        val home = launch { crossed("enter", minutesAgo = 1) }
        runCurrent()

        crossed("exit", minutesAgo = 0, at = WORK)
        assertEquals(listOf("$WORK exit"), landed)

        slow.complete(Unit)
        home.join()
        assertEquals(listOf("$WORK exit", "$HOME enter"), landed)
    }

    @Test
    fun `a pass stops at a place's first that has to wait, and goes on with the other places`() = runTest {
        waits("enter", minutesAgo = 9)
        waits("exit", minutesAgo = 8)
        waits("enter", minutesAgo = 7, at = WORK)
        answer = { if (it.placeId == HOME && it.eventTypeHash == "enter") refusal(503) else ok() }

        assertEquals(1, boundaries.syncPendingCrossings().getOrThrow())

        assertEquals(listOf("$WORK enter"), landed)
        assertEquals(listOf("$HOME enter", "$HOME exit"), waiting())
    }

    @Test
    fun `two passes and a new report at once send each crossing once, in order`() = runTest {
        waits("enter", minutesAgo = 9)
        waits("exit", minutesAgo = 8)
        answer = { yield(); ok() }

        listOf(
            async { boundaries.syncPendingCrossings() },
            async { boundaries.syncPendingCrossings() },
            async { crossed("enter", minutesAgo = 0) },
        ).awaitAll()

        assertEquals(listOf("$HOME enter", "$HOME exit", "$HOME enter"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `two new reports of one place go in the order they came`() = runTest {
        val slow = CompletableDeferred<Unit>()
        answer = { if (it.eventTypeHash == "enter") slow.await(); ok() }
        val both = listOf(launch { crossed("enter", minutesAgo = 1) }, launch { crossed("exit", minutesAgo = 0) })
        runCurrent()
        assertEquals(emptyList<String>(), landed)

        slow.complete(Unit)
        both.forEach { it.join() }

        assertEquals(listOf("$HOME enter", "$HOME exit"), landed)
    }

    @Test
    fun `one the server refuses for what it is doesn't hold up the ones after it`() = runTest {
        waits("enter", minutesAgo = 5)
        answer = { if (it.eventTypeHash == "enter") refusal(400) else ok() }

        assertTrue(crossed("exit", minutesAgo = 0).isSuccess)

        assertEquals(listOf("$HOME exit"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `a refusal about now, not about the crossing, keeps it waiting`() = runTest {
        for (status in listOf(401, 408, 425, 429, 500, 503)) {
            queue.deleteByPlace(HOME)
            waits("enter", minutesAgo = 5)
            answer = { refusal(status) }
            boundaries.syncPendingCrossings()
            assertEquals("$status", listOf("$HOME enter"), waiting())
        }
    }

    // A crossing older than two minutes goes only once a privacy row read after it says there was no pause then.

    @Test
    fun `back after an outage, the pauses are read again and the late ones go before the new one`() = runTest {
        pauses.wipeAll()
        privacyRead = { pauses.observe(CIRCLE, notSharing = false, deadlineMs = null, server = emptyList()) }
        waits("enter", minutesAgo = 5)
        waits("exit", minutesAgo = 4)

        assertTrue(crossed("enter", minutesAgo = 0).isSuccess)

        assertEquals(listOf("$HOME enter", "$HOME exit", "$HOME enter"), landed)
        assertEquals("one read places them all", 1, privacyReads)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `one from a pause made elsewhere during the outage is dropped once that is read, and the new one goes`() = runTest {
        pauses.wipeAll()
        privacyRead = {
            pauses.observe(CIRCLE, notSharing = false, deadlineMs = null,
                server = listOf(PauseIntervals.Interval(now - 8 * MINUTE, now - 3 * MINUTE)))
        }
        waits("enter", minutesAgo = 5)

        assertTrue(crossed("exit", minutesAgo = 0).isSuccess)

        assertEquals(listOf("$HOME exit"), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `a pause that is on now, found by that read, sends neither`() = runTest {
        pauses.wipeAll()
        privacyRead = { sharing = false }
        waits("enter", minutesAgo = 5)

        crossed("exit", minutesAgo = 0)

        assertEquals(emptyList<String>(), landed)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun `while the pauses can't be read, both wait in order`() = runTest {
        pauses.wipeAll()
        waits("enter", minutesAgo = 5)

        assertTrue(crossed("exit", minutesAgo = 0).isFailure)

        assertEquals(emptyList<String>(), landed)
        assertEquals(listOf("$HOME enter", "$HOME exit"), waiting())
    }
}
