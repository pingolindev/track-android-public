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

import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import com.pingolin.track.data.remote.dto.EncryptedPayload
import com.pingolin.track.data.remote.dto.PersonalCopySealAloneRequest
import com.pingolin.track.data.remote.dto.PersonalCopySealAloneResponse
import com.pingolin.track.data.remote.dto.StoreSelfKeyRequest
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CircleCreationData
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import uniffi.pingolin_mobile.PersonalCopySealAlonePlan

/**
 * Retiring classical wraps for the personal copy: once every session of the account reads seals
 * alone and this build writes them, a published copy that still has a classical wrap is replaced
 * by a new personal key sealed alone, and each retired copy with a classical wrap loses it, named
 * by the wrap's sha256, as the SDK's plan says.
 */
class PersonalCopySealsAloneTest {

    private val tracksApi = mockk<TrackApi>(relaxed = true)
    private val authApi = mockk<com.pingolin.track.data.remote.api.AuthApi>(relaxed = true)
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val cryptoManager = mockk<CryptoManager>(relaxed = true)
    private lateinit var repository: LocationRepository
    private var now = 1_800_000_000_000L

    private val creation = CircleCreationData(
        encryptedCircleKey = EncryptedData(nonce = "n0", ciphertext = "c0"),
        ephemeralPublicKey = "eph0",
        tempCircleId = "temp_1",
    )

    private fun copy(tag: String, sealed: Boolean) = CircleKeyBundleResponse(
        circleId = LocationRepository.SELF_CIRCLE_UUID,
        encryptedCircleKey = EncryptedPayload(nonce = tag.repeat(24), ciphertext = tag.repeat(48)),
        ephemeralPublicKey = tag.repeat(32),
        keyVersion = 1,
        wrapSignature = "ab".repeat(64),
        pqWrap = if (sealed) "01".repeat(1193) else null,
        pqWrapSignature = if (sealed) "02".repeat(64) else null,
    )

    private fun sha(c: CircleKeyBundleResponse): String {
        fun raw(hex: String) = ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        val d = java.security.MessageDigest.getInstance("SHA-256")
        d.update(raw(c.encryptedCircleKey!!.ciphertext))
        d.update(raw(c.encryptedCircleKey!!.nonce))
        d.update(raw(c.ephemeralPublicKey!!))
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private val kept = copy("aa", sealed = true)
    private val bare = copy("bb", sealed = false)
    private val published = copy("cc", sealed = true)

    @Before
    fun setUp() {
        every { sessionManager.getUserId() } returns "me"
        // No post-quantum-only statement is kept here: a
        // relaxed stand-in would answer "kept", and the writers' rule would then hold this account to pairs.
        every { cryptoManager.ownPqOnly(any()) } returns uniffi.pingolin_mobile.PqOnlyKept.NONE
        every { cryptoManager.memberPqOnly(any(), any()) } returns uniffi.pingolin_mobile.PqOnlyKept.NONE
        every { cryptoManager.prepareCircleCreation() } returns creation
        every { cryptoManager.publishablePersonalKey("temp_1", "me") } returns uniffi.pingolin_mobile.PublishablePersonalKey(
            EncryptedData("n0", "c0"), "eph0", 1, "publish-sig", "pseudo-0", pqWrapHex = "seal", pqWrapSignatureHex = "seal-sig",
        )
        every { cryptoManager.hasPqRoot() } returns true
        every { cryptoManager.personalCopySealAlonePlan("me", any(), any(), 1, any(), any(), any(), any()) } answers {
            if (secondArg<String>().startsWith("aa")) {
                PersonalCopySealAlonePlan.Drop
            } else {
                PersonalCopySealAlonePlan.Seal("05".repeat(1193), "06".repeat(64), "07".repeat(3309))
            }
        }
        coEvery { tracksApi.storeSelfKey(any()) } returns Response.success(ApiResponse(success = true, data = Unit, error = null))
        coEvery { tracksApi.listRetiredSelfKeys(1) } returns
            Response.success(ApiResponse(success = true, data = listOf(kept, bare, copy("dd", sealed = true).copy(encryptedCircleKey = null)), error = null))
        coEvery { tracksApi.sealPersonalCopyAlone(any()) } returns
            Response.success(ApiResponse(success = true, data = PersonalCopySealAloneResponse("retired"), error = null))
        repository = LocationRepository(
            locationProvider = mockk(relaxed = true),
            locationDao = mockk(relaxed = true),
            pendingLocationDao = mockk(relaxed = true),
            circleDao = mockk(relaxed = true),
            privacySettingDao = mockk(relaxed = true),
            tracksApi = tracksApi,
            authApi = authApi,
            sessionManager = sessionManager,
            tokenRefresher = mockk(relaxed = true),
            cryptoManager = cryptoManager,
            uxEventBus = com.pingolin.track.util.UxEventBus(),
            queueMonitor = mockk(relaxed = true),
            circleRepository = mockk(relaxed = true),
            boundaryRepository = mockk(relaxed = true),
            placeAlertEvaluator = mockk(relaxed = true),
            currentKeyGate = CurrentKeyGate(mockk(relaxed = true), cryptoManager, mockk(relaxed = true), sessionManager, EnglishWords),
            queuedCircleLocationDao = mockk(relaxed = true),
            approximateMembers = com.pingolin.track.util.ApproximateMembersStore.inMemory(),
            newestOwnFix = com.pingolin.track.location.NewestOwnFix(sessionManager),
            pauseIntervals = com.pingolin.track.util.PauseIntervals.inMemory(),
            approximateIntervals = com.pingolin.track.util.ApproximateIntervals.inMemory(),
            words = EnglishWords,
        )
        repository.pqSealWritersEnabled = { true }
        repository.wallNow = { now }
        accountReads(13)
    }

    /** `/auth/me` says every session of the account reads [reads] (Track readiness bits). */
    private fun accountReads(reads: Int) {
        val me = mockk<com.pingolin.track.data.remote.dto.UserResponse>(relaxed = true)
        every { me.pqReads } returns com.pingolin.track.data.remote.dto.AccountPqReads(track = reads)
        coEvery { authApi.getCurrentUser() } returns Response.success(ApiResponse(success = true, data = me, error = null))
    }

    @Test
    fun `nothing is asked while not every session reads a seal alone, or with the writers off`() = runTest {
        accountReads(5)
        repository.finishPersonalCopyAlone(published, "me")
        repository.pqSealWritersEnabled = { false }
        accountReads(13)
        repository.finishPersonalCopyAlone(published, "me")
        coVerify(exactly = 0) { tracksApi.storeSelfKey(any()) }
        coVerify(exactly = 0) { tracksApi.listRetiredSelfKeys(any()) }
    }

    @Test
    fun `a published copy with a wrap is replaced by a seal alone, then the retired wraps go by their sha256`() = runTest {
        val sent = slot<StoreSelfKeyRequest>()
        coEvery { tracksApi.storeSelfKey(capture(sent)) } returns Response.success(ApiResponse(success = true, data = Unit, error = null))
        val asked = mutableListOf<PersonalCopySealAloneRequest>()
        coEvery { tracksApi.sealPersonalCopyAlone(capture(asked)) } returns
            Response.success(ApiResponse(success = true, data = PersonalCopySealAloneResponse("retired"), error = null))

        repository.finishPersonalCopyAlone(published, "me")

        assertEquals(true, sent.captured.replace)
        assertNull("no classical copy goes over the published one", sent.captured.encryptedSelfKey)
        assertEquals("seal", sent.captured.pqWrap)
        assertEquals(
            listOf(
                PersonalCopySealAloneRequest(copySha256 = sha(kept)),
                PersonalCopySealAloneRequest(sha(bare), "05".repeat(1193), "06".repeat(64), "07".repeat(3309)),
            ),
            asked,
        )
    }

    @Test
    fun `the replacement is tried hourly, the retired copies six-hourly, and a copy already alone is not replaced`() = runTest {
        val alone = published.copy(encryptedCircleKey = null, ephemeralPublicKey = null)
        repository.finishPersonalCopyAlone(alone, "me")
        coVerify(exactly = 0) { tracksApi.storeSelfKey(any()) }
        coVerify(exactly = 1) { tracksApi.listRetiredSelfKeys(1) }

        now += 5 * 60 * 60 * 1000L
        coEvery { tracksApi.storeSelfKey(any()) } returns Response.error(500, "".toResponseBody(null))
        repository.finishPersonalCopyAlone(published, "me")
        repository.finishPersonalCopyAlone(published, "me")
        coVerify(exactly = 1) { tracksApi.storeSelfKey(any()) }
        coVerify(exactly = 1) { tracksApi.listRetiredSelfKeys(1) }
    }

    @Test
    fun `with no seal for the new key here nothing is minted over the published copy`() = runTest {
        every { cryptoManager.publishablePersonalKey("temp_1", "me") } returns uniffi.pingolin_mobile.PublishablePersonalKey(
            EncryptedData("n0", "c0"), "eph0", 1, "publish-sig", "pseudo-0",
        )
        repository.finishPersonalCopyAlone(published, "me")
        coVerify(exactly = 0) { tracksApi.storeSelfKey(any()) }
        coVerify(exactly = 1) { tracksApi.listRetiredSelfKeys(1) }
    }
}
