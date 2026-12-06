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
import com.pingolin.track.data.remote.dto.MemberPublicKeyResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MlDsaPinState
import uniffi.pingolin_mobile.MobileException

/**
 * The ML-DSA pin pass: asks for the members' statements only when someone just
 * pinned has no ML-DSA key yet, at most hourly per circle; pins only the members it was given,
 * and only those listed with a whole statement; a changed key or a refusal is reported and never
 * fails the pass; a list it can't read waits for the next pass.
 */
class MlDsaPinPassTest {
    private val circle = "c1c1e0ab-0000-4000-8000-000000000001"
    private val bob = "b0b0b0b0-aaaa-4bbb-8ccc-dddddddddddd"
    private val carol = "ca501ca5-0000-4000-8000-00000000ca51"
    private val dan = "da400000-0000-4000-8000-0000000000d4"

    private fun listed(userId: String, mldsa: String? = "dd") = MemberPublicKeyResponse(
        userId = userId, sharingPublicKey = "aa".repeat(32), signingPublicKey = "bb".repeat(32),
        kemPublicKey = "cc", mldsaPublicKey = mldsa, pqKeysSignature = "ee", pqKeysMldsaSignature = "ff",
    )

    private var clock = 1_000_000L
    private val api = mockk<TrackApi>()
    private val crypto = mockk<CryptoManager>()

    private fun pass(): MlDsaPinPass {
        coEvery { api.getMemberPublicKeysWithMldsa(circle, any()) } returns
            Response.success(ApiResponse(success = true, data = listOf(listed(bob), listed(carol), listed(dan, mldsa = null)), error = null))
        every { crypto.pinnedMldsaKey(circle, any()) } returns null
        every { crypto.pinMemberMldsaKey(circle, any(), any(), any(), any(), any(), any(), any()) } returns MlDsaPinState.NEW_PINNING
        return MlDsaPinPass(api, crypto) { clock }
    }

    @Test
    fun `pins the members it was given, and only those listed with a whole statement`() = runTest {
        val pass = pass()
        every { crypto.pinMemberMldsaKey(circle, carol, any(), any(), any(), any(), any(), any()) } returns MlDsaPinState.MATCHED
        val outcome = pass.run(circle, listOf(bob, carol, dan))
        assertEquals(listOf(bob), outcome.pinned)
        assertEquals(listOf(carol), outcome.matched)
        verify { crypto.pinMemberMldsaKey(circle, bob, "aa".repeat(32), "bb".repeat(32), "cc", "dd", "ee", "ff") }
        verify(exactly = 0) { crypto.pinMemberMldsaKey(circle, dan, any(), any(), any(), any(), any(), any()) }
        coVerify { api.getMemberPublicKeysWithMldsa(circle, 1) }
    }

    @Test
    fun `asks nothing when everyone has a key pinned, and at most hourly per circle`() = runTest {
        val pass = pass()
        every { crypto.pinnedMldsaKey(circle, any()) } returns "pinned"
        assertFalse(pass.run(circle, listOf(bob, carol)).asked)
        coVerify(exactly = 0) { api.getMemberPublicKeysWithMldsa(any(), any()) }

        every { crypto.pinnedMldsaKey(circle, any()) } returns null
        assertTrue(pass.run(circle, listOf(bob)).asked)
        assertFalse(pass.run(circle, listOf(bob)).asked)
        clock += MlDsaPinPass.ASK_INTERVAL_MS
        assertTrue(pass.run(circle, listOf(bob)).asked)
        coVerify(exactly = 2) { api.getMemberPublicKeysWithMldsa(circle, any()) }
    }

    @Test
    fun `a changed key and a refusal are reported, and a list it cannot read waits`() = runTest {
        val pass = pass()
        every { crypto.pinMemberMldsaKey(circle, bob, any(), any(), any(), any(), any(), any()) } returns MlDsaPinState.CHANGED
        every { crypto.pinMemberMldsaKey(circle, carol, any(), any(), any(), any(), any(), any()) } throws
            MobileException.InvalidInput("the account statement does not verify for the pinned keys")
        val outcome = pass.run(circle, listOf(bob, carol))
        assertEquals(listOf(bob), outcome.changed)
        assertEquals(listOf(carol), outcome.refused)

        val offline = MlDsaPinPass(api, crypto) { clock }
        coEvery { api.getMemberPublicKeysWithMldsa(circle, any()) } throws java.io.IOException("offline")
        val o = offline.run(circle, listOf(bob))
        assertTrue(o.asked)
        assertTrue(o.pinned.isEmpty() && o.refused.isEmpty())
    }
}
