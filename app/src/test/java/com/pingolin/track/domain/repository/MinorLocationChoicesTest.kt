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

import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.dao.CircleMemberDao
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiErrors
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.LocationChoiceRequest
import com.pingolin.track.data.remote.dto.LocationChoiceResponse
import com.pingolin.track.data.remote.dto.MemberResponse
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.ui.circles.ChooseWhoSeesSheet
import com.pingolin.track.ui.circles.MemberSharing
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.UxEventBus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager

/**
 * A minor chooses who sees their location: the members list's two flags,
 * the choice's PUT and what it keeps, who the sheet after a join asks about, and what a viewer is shown of a minor
 * who hasn't shared with them.
 */
class MinorLocationChoicesTest {

    private companion object {
        const val CIRCLE = "c0ffee00-0000-4000-8000-0000000000c1"
        const val ME = "aaaaaaaa-0000-4000-8000-000000000001"
        const val MUM = "bbbbbbbb-0000-4000-8000-000000000002"
        const val DAD = "cccccccc-0000-4000-8000-000000000003"
    }

    private val tracksApi = mockk<TrackApi>(relaxed = true)
    private val memberDao = mockk<CircleMemberDao>(relaxed = true)
    private val circleDao = mockk<CircleDao>(relaxed = true)
    private val cryptoManager = mockk<CryptoManager>(relaxed = true)
    private lateinit var repository: CircleRepository

    @Before
    fun setUp() {
        repository = CircleRepository(
            context = mockk(relaxed = true),
            tracksApi = tracksApi,
            circleDao = circleDao,
            circleSortOrderDao = mockk(relaxed = true),
            circleMemberDao = memberDao,
            pendingInviteDao = mockk(relaxed = true),
            privacySettingDao = mockk(relaxed = true),
            sessionManager = mockk<SessionManager>(relaxed = true),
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

    private fun member(userId: String, hiddenFromYou: Boolean = false, yoursHidden: Boolean = false) =
        CircleMemberEntity(circleId = CIRCLE, userId = userId, displayName = userId.take(4), role = "member", joinedAt = 0,
            locationHiddenFromYou = hiddenFromYou, yourLocationHidden = yoursHidden)

    @Test
    fun `the members list's flags are read, and absent from an older server they are false`() {
        val gson = com.google.gson.Gson()
        val now = gson.fromJson(
            """{"user_id":"$MUM","display_name":null,"role":"member","location_hidden_from_you":true,"your_location_hidden":true}""",
            MemberResponse::class.java,
        )
        assertTrue(now.locationHiddenFromYou)
        assertTrue(now.yourLocationHidden)
        val older = gson.fromJson("""{"user_id":"$MUM","display_name":null,"role":"member"}""", MemberResponse::class.java)
        assertFalse(older.locationHiddenFromYou)
        assertFalse(older.yourLocationHidden)
        assertEquals("""{"shared":false}""", gson.toJson(LocationChoiceRequest(false)))
    }

    @Test
    fun `a choice is one PUT, and what the server took is kept on the member's row at once`() = runTest {
        val body = slot<LocationChoiceRequest>()
        coEvery { tracksApi.setLocationChoice(CIRCLE, MUM, capture(body)) } returns
            Response.success(ApiResponse(success = true, data = LocationChoiceResponse(true), error = null))
        assertEquals(Result.success(true), repository.setLocationChoice(CIRCLE, MUM, shared = true))
        assertTrue(body.captured.shared)
        coVerify(exactly = 1) { memberDao.setYourLocationHidden(CIRCLE, MUM, false) }

        coEvery { tracksApi.setLocationChoice(CIRCLE, DAD, any()) } returns
            Response.success(ApiResponse(success = true, data = LocationChoiceResponse(false), error = null))
        assertEquals(Result.success(false), repository.setLocationChoice(CIRCLE, DAD, shared = false))
        coVerify(exactly = 1) { memberDao.setYourLocationHidden(CIRCLE, DAD, true) }
    }

    @Test
    fun `a refused or failed choice keeps nothing and says why in this app's words`() = runTest {
        coEvery { tracksApi.setLocationChoice(CIRCLE, MUM, any()) } returns
            Response.error(403, """{"success":false,"error":"Only accounts of people under 18 have this setting.","error_code":"not_a_minor"}""".toResponseBody())
        val refused = repository.setLocationChoice(CIRCLE, MUM, shared = true)
        assertTrue(refused.isFailure)
        assertEquals(ApiErrors.NOT_ALLOWED, refused.exceptionOrNull()?.message)

        coEvery { tracksApi.setLocationChoice(CIRCLE, MUM, any()) } returns Response.error(429, "{}".toResponseBody())
        assertEquals(ApiErrors.TOO_MANY, repository.setLocationChoice(CIRCLE, MUM, shared = true).exceptionOrNull()?.message)

        coEvery { tracksApi.setLocationChoice(CIRCLE, MUM, any()) } throws java.io.IOException("offline")
        assertTrue(repository.setLocationChoice(CIRCLE, MUM, shared = true).isFailure)
        coVerify(exactly = 0) { memberDao.setYourLocationHidden(any(), any(), any()) }
    }

    @Test
    fun `the sheet after a join asks about the members who don't see this account yet, never itself`() {
        val members = listOf(member(ME, yoursHidden = true), member(MUM), member(DAD, yoursHidden = true), member(ME.uppercase(), yoursHidden = true))
        assertEquals(listOf(DAD), ChooseWhoSeesSheet.askAbout(members, ME).map { it.userId })
        assertTrue(ChooseWhoSeesSheet.askAbout(listOf(member(MUM)), ME).isEmpty())
    }

    @Test
    fun `a minor who hasn't shared with this account is drawn nowhere and no alert can be about them`() {
        val members = listOf(member(ME), member(MUM, hiddenFromYou = true), member(DAD))
        assertEquals(setOf(CIRCLE to MUM), MemberSharing.hiddenOnMap(members, ME, 0L))
        assertEquals(listOf(ME, DAD), MemberSharing.alertTargets(members).map { it.userId })
        // Their own row is never hidden from themselves.
        assertTrue(MemberSharing.hiddenOnMap(listOf(member(ME, hiddenFromYou = true)), ME, 0L).isEmpty())
    }

    @Test
    fun `an alert refused about a minor is said as the contract words it`() {
        assertEquals(
            "They haven't shared their location with you.",
            ApiErrors.plainLine(403, "location_not_shared", "Couldn't create the alert just now."),
        )
    }
}
