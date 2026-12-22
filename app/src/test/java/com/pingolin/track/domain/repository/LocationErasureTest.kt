package com.pingolin.track.domain.repository

import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.LocationErasureResponse
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.UxEventBus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager

/**
 * "Delete my locations in this circle": the member's own route, and its outcome as the screen
 * words it; and leaving asks for it only when the box was ticked.
 */
class LocationErasureTest {

    private companion object {
        const val CIRCLE = "c0ffee00-0000-4000-8000-0000000000c1"
    }

    private val tracksApi = mockk<TrackApi>(relaxed = true)
    private val circleDao = mockk<CircleDao>(relaxed = true)
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val cryptoManager = mockk<CryptoManager>(relaxed = true)
    private lateinit var repository: CircleRepository

    @Before
    fun setUp() {
        repository = CircleRepository(
            context = mockk(relaxed = true),
            tracksApi = tracksApi,
            circleDao = circleDao,
            circleSortOrderDao = mockk(relaxed = true),
            circleMemberDao = mockk(relaxed = true),
            pendingInviteDao = mockk(relaxed = true),
            privacySettingDao = mockk(relaxed = true),
            sessionManager = sessionManager,
            cryptoManager = cryptoManager,
            locationRepository = dagger.Lazy<LocationRepository> { mockk(relaxed = true) },
            previousIdentityLoader = mockk(relaxed = true),
            uxEventBus = UxEventBus(),
            currentKeyGate = CurrentKeyGate(circleDao, cryptoManager, mockk(relaxed = true), mockk(relaxed = true), EnglishWords),
            keyStoreRecovery = mockk(relaxed = true),
            pendingChanges = com.pingolin.track.testutil.quietPendingChanges(),
            sosRepository = dagger.Lazy<SosRepository> { mockk(relaxed = true) },
            pauseIntervals = com.pingolin.track.util.PauseIntervals.inMemory(),
            approximateIntervals = com.pingolin.track.util.ApproximateIntervals.inMemory(),
            avatars = dagger.Lazy<AvatarRepository> { mockk(relaxed = true) },
            words = EnglishWords,
        )
    }

    private fun failed(code: Int): Response<ApiResponse<LocationErasureResponse>> =
        Response.error(code, """{"success":false}""".toResponseBody())

    @Test
    fun each_answer_is_one_outcome() = runTest {
        coEvery { tracksApi.eraseMyLocations(CIRCLE) } returns
            Response.success(ApiResponse(success = true, data = LocationErasureResponse("2026-11-27T08:00:00.000Z", false), error = null))
        assertEquals(CircleRepository.LocationErasure.DONE, repository.eraseMyLocations(CIRCLE))

        coEvery { tracksApi.eraseMyLocations(CIRCLE) } returns failed(429)
        assertEquals(CircleRepository.LocationErasure.TOO_MANY, repository.eraseMyLocations(CIRCLE))

        coEvery { tracksApi.eraseMyLocations(CIRCLE) } returns failed(500)
        assertEquals(CircleRepository.LocationErasure.FAILED, repository.eraseMyLocations(CIRCLE))

        coEvery { tracksApi.eraseMyLocations(CIRCLE) } throws java.io.IOException("offline")
        assertEquals(CircleRepository.LocationErasure.FAILED, repository.eraseMyLocations(CIRCLE))
    }

    @Test
    fun leaving_asks_for_the_erasure_only_when_ticked() = runTest {
        coEvery { tracksApi.leaveCircle(any(), any()) } returns Response.success(ApiResponse(success = true, data = Unit, error = null))
        repository.leaveCircle(CIRCLE, eraseLocations = true)
        coVerify(exactly = 1) { tracksApi.leaveCircle(CIRCLE, true) }
        repository.leaveCircle(CIRCLE)
        coVerify(exactly = 1) { tracksApi.leaveCircle(CIRCLE, null) }
    }
}
