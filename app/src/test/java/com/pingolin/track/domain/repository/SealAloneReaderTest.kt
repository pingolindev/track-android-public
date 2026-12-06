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

import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import com.pingolin.track.data.remote.dto.RefreshRecordsResponse
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import retrofit2.Response

/**
 * Seals alone: a device that holds the account root asks for copies that are an X-Wing seal with
 * no classical wrap (`seal_alone=1`) and stores them through the SDK with an empty wrap; one
 * without the root asks for nothing new. A seal alone of its own is never put up for a classical
 * signature.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SealAloneReaderTest {

    @After
    fun tearDown() = clearAllMocks()

    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"
    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val dan = "da400000-0000-4000-8000-0000000000d4"

    private fun TestScope.harness(root: Boolean) = TrustHarness(self = me, selfRole = "owner", canonicalIds = true, circleId = fam).also { h ->
        h.repository.deliveryScope = this
        h.earlierSeed(me, dan)
        every { h.cryptoManager.hasPqRoot() } returns root
        coEvery { h.tracksApi.refreshRecords(any()) } returns
            Response.success(ApiResponse(success = true, data = RefreshRecordsResponse(emptyList(), more = false), error = null))
        coEvery { h.tracksApi.getCircleKeys(any()) } returns Response.success(ApiResponse(success = true, error = null, data = listOf(
            CircleKeyBundleResponse(fam, null, null, 3, senderUserId = me, recipientUserId = me, pqWrap = "seal", pqWrapSignature = "seal-sig"),
        )))
    }

    @Test
    fun `a device with the root asks for seals alone and stores one through the SDK with an empty wrap`() = runTest {
        val h = harness(root = true)

        h.repository.importCircleKeys()

        coVerify { h.tracksApi.getCircleKeys(1) }
        verify { h.cryptoManager.storeCircleKeyWithSeal(fam, "", "", 3, me, me, null, null, "seal", "seal-sig") }
        verify(exactly = 0) { h.cryptoManager.storeCircleKey(fam, any(), any(), any(), any(), any(), any(), any()) }
        // No classical wrap: nothing of the kind to sign as our own.
        coVerify(exactly = 0) { h.tracksApi.signOwnWrap(any(), any()) }
    }

    @Test
    fun `a seal's ML-DSA half goes to the SDK with the seal`() = runTest {
        val h = harness(root = true)
        coEvery { h.tracksApi.getCircleKeys(any()) } returns Response.success(ApiResponse(success = true, error = null, data = listOf(
            CircleKeyBundleResponse(
                fam, null, null, 3, senderUserId = me, recipientUserId = me, pqWrap = "seal", pqWrapSignature = "seal-sig",
                pqWrapSignatureMldsa = "seal-half",
            ),
        )))

        h.repository.importCircleKeys()

        verify { h.cryptoManager.storeCircleKeyWithSeal(fam, "", "", 3, me, me, null, null, "seal", "seal-sig", "seal-half") }
    }

    @Test
    fun `a device without the root asks for nothing new`() = runTest {
        val h = harness(root = false)
        coEvery { h.tracksApi.getCircleKeys(any()) } returns Response.success(ApiResponse(success = true, error = null, data = emptyList()))

        h.repository.importCircleKeys()

        coVerify { h.tracksApi.getCircleKeys(null) }
        coVerify(exactly = 0) { h.tracksApi.getCircleKeys(1) }
    }
}
