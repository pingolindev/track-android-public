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

package com.pingolin.track.domain.pending

import com.pingolin.track.data.local.dao.DestinationDao
import com.pingolin.track.data.local.entity.DestinationEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CreateDestinationRequest
import com.pingolin.track.data.remote.dto.DestinationResponse
import com.pingolin.track.data.remote.dto.QuotaException
import com.pingolin.track.data.remote.dto.RefusedException
import com.pingolin.track.domain.repository.CircleRepository
import com.pingolin.track.domain.repository.DestinationRepository
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.InMemoryPendingChangeDao
import com.pingolin.track.testutil.pendingChangesIn
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import java.io.File

/**
 * A destination the person shares from the map or the list.
 * The share runs in the repository, so the screen
 * going away doesn't cancel it; one that can't go out now is kept under the request id it
 * went out with, so the resend is the same request; a refusal is shown, not kept.
 */
class DestinationShareTest {

    private val now = 1_700_000_000_000L
    private val me = "a1b2c3d4-0000-4000-8000-00000000000e"
    private val tracksApi = mockk<TrackApi>()
    private val cryptoManager = mockk<CryptoManager>(relaxed = true) {
        every { encryptLocation(any(), any()) } returns EncryptedData("n", "ct")
        every { encryptDataV2(any(), any(), any()) } returns EncryptedData("n", "ct")
    }
    // Holds the circle's current key: nothing waits for a catch-up here.
    private val circleRepository = mockk<CircleRepository>(relaxed = true)
    private val destinationDao = mockk<DestinationDao>(relaxed = true)
    private val dao = InMemoryPendingChangeDao()

    private fun repository(scope: CoroutineScope) = DestinationRepository(
        tracksApi, destinationDao, mockk(relaxed = true), mockk(relaxed = true),
        mockk<SessionManager>(relaxed = true) { every { getUserId() } returns me },
        cryptoManager, mockk(relaxed = true), circleRepository, pendingChangesIn(dao, now = { now }),
        words = EnglishWords,
    ).also { it.shareScope = scope }

    private fun created(id: String): Response<ApiResponse<DestinationResponse>> = Response.success(
        ApiResponse(
            true,
            com.google.gson.GsonBuilder().create().fromJson(
                """{"id":"$id","user_id":"$me","encrypted_user_id":{"nonce":"n","ciphertext":"c"},""" +
                    """"circle_id":"c-1","encrypted_destination":{"nonce":"n","ciphertext":"c"},"notify_arrival":true,""" +
                    """"status":"active","started_day_bucket":0,"created_day_bucket":0,"updated_day_bucket":0}""",
                DestinationResponse::class.java,
            ),
            null,
        ),
    )

    private fun refused(status: Int, body: String): Response<ApiResponse<DestinationResponse>> =
        Response.error(status, body.toResponseBody())

    private val waitingLine = "Waiting to sync. Gym will be shared with Family as soon as this phone catches up."

    @Test
    fun `a share outlives the screen that asked for it`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val request = slot<CreateDestinationRequest>()
        coEvery { tracksApi.createDestination(capture(request)) } coAnswers { gate.await(); created("d-1") }
        val repository = repository(backgroundScope)

        var share: Deferred<Result<DestinationEntity>>? = null
        val screen = launch {
            val started = repository.shareDestination("c-1", "Gym", 51.5, -0.1)
            share = started
            started.await()
        }
        runCurrent()
        // The person leaves the map while the share is on its way.
        screen.cancel()
        gate.complete(Unit)

        assertTrue("the share finished without the screen", share!!.await().isSuccess)
        assertTrue(screen.isCancelled)
        coVerify(exactly = 1) { tracksApi.createDestination(any()) }
        coVerify(exactly = 1) { destinationDao.insert(match { it.id == "d-1" }) }
        assertNotNull("it went out under a request id of its own", request.captured.clientRequestId)
        assertTrue("nothing kept: it went out", dao.changes.value.isEmpty())
    }

    @Test
    fun `a share that timed out is kept under the request id it went out with, as maybe sent`() = runTest {
        val first = slot<CreateDestinationRequest>()
        coEvery { tracksApi.createDestination(capture(first)) } throws java.net.SocketTimeoutException("timeout")
        val repository = repository(backgroundScope)

        val result = repository.shareDestination("c-1", "Gym", 51.5, -0.1).await()

        assertEquals(waitingLine, result.exceptionOrNull()?.message)
        val kept = dao.changes.value.single()
        assertEquals("the resend is the same request", first.captured.clientRequestId, kept.id)
        assertEquals(PendingChanges.LOST_ANSWER, kept.lastOutcome)
        assertEquals(PendingInputs.Destination("Family", "Gym", 51.5, -0.1, null, true), PendingInputs.read(kept))
        assertEquals(now + PendingKind.DAY_MS, kept.expiresAt)

        // The waiting change goes out by the same function, under the same request id.
        val resent = slot<CreateDestinationRequest>()
        coEvery { tracksApi.createDestination(capture(resent)) } returns created("d-1")
        assertTrue(repository.createDestination("c-1", "Gym", 51.5, -0.1, pendingRun = PendingRun(kept.id, kept.id)).isSuccess)
        assertEquals(first.captured.clientRequestId, resent.captured.clientRequestId)
    }

    @Test
    fun `a share that never left is kept as not sent`() = runTest {
        coEvery { tracksApi.createDestination(any()) } throws java.net.UnknownHostException("no network")

        val result = repository(backgroundScope).shareDestination("c-1", "Gym", 51.5, -0.1).await()

        assertEquals(waitingLine, result.exceptionOrNull()?.message)
        assertNull(dao.changes.value.single().lastOutcome)
    }

    @Test
    fun `a server error or a busy server keeps it, with its arrival time as the limit`() = runTest {
        val eta = now + 2 * PendingKind.HOUR_MS
        coEvery { tracksApi.createDestination(any()) } returns refused(500, """{"success":false,"error":"Failed to create destination"}""")
        val repository = repository(backgroundScope)

        assertTrue(repository.shareDestination("c-1", "Gym", 51.5, -0.1, estimatedArrivalAtMs = eta).await().exceptionOrNull() is QueuedForSync)
        val kept = dao.changes.value.single()
        assertEquals(PendingChanges.LOST_ANSWER, kept.lastOutcome)
        assertEquals(eta, kept.expiresAt)

        coEvery { tracksApi.createDestination(any()) } returns refused(429, """{"success":false,"error":"Too many requests"}""")
        assertTrue(repository.shareDestination("c-1", "Pool", 51.6, -0.2).await().exceptionOrNull() is QueuedForSync)
        assertNull(dao.changes.value.single { PendingInputs.read(it)?.let { i -> (i as PendingInputs.Destination).name } == "Pool" }.lastOutcome)
    }

    @Test
    fun `a refusal is shown, not kept`() = runTest {
        val repository = repository(backgroundScope)

        coEvery { tracksApi.createDestination(any()) } returns refused(403, """{"success":false,"error":"Not a member of this circle"}""")
        val notMember = repository.shareDestination("c-1", "Gym", 51.5, -0.1).await().exceptionOrNull()
        assertTrue(notMember is RefusedException && notMember !is QueuedForSync)

        coEvery { tracksApi.createDestination(any()) } returns refused(
            402, """{"success":false,"error":"limit","error_code":"quota_destinations_exceeded"}""",
        )
        assertTrue(repository.shareDestination("c-1", "Gym", 51.5, -0.1).await().exceptionOrNull() is QuotaException)

        assertTrue(dao.changes.value.isEmpty())
    }

    @Test
    fun `screens share through shareDestination, never createDestination`() {
        val direct = File("src/main/java/com/pingolin/track/ui").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""[Rr]epository\.createDestination\(""").containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertTrue("a screen's share is cancelled with the screen: $direct", direct.isEmpty())
        for (path in listOf("ui/map/MapFragment.kt", "ui/destinations/DestinationsViewModel.kt")) {
            val source = File("src/main/java/com/pingolin/track/$path").readText()
            assertTrue("$path shares through the repository", source.contains("destinationRepository.shareDestination("))
        }
    }
}
