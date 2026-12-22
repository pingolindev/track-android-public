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
import io.mockk.verifyOrder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MlDsaPinState
import uniffi.pingolin_mobile.MobileException
import uniffi.pingolin_mobile.PqOnlyKeep
import uniffi.pingolin_mobile.PqOnlyKept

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

    // The same pass keeps members' post-quantum-only
    // statements. The roster's word is the reason to ask; the statement is kept only through the
    // SDK's keepMemberPqOnly, after the member's ML-DSA key is pinned; a member with a statement
    // kept, or about whom the device cannot say, is not asked about.

    private fun said(userId: String, signature: String? = "51", mldsa: String? = "52") =
        listed(userId).copy(pqOnly = true, pqOnlySignature = signature, pqOnlyMldsaSignature = mldsa)

    private fun lists(vararg members: MemberPublicKeyResponse) {
        coEvery { api.getMemberPublicKeysWithMldsa(circle, any()) } returns
            Response.success(ApiResponse(success = true, data = members.toList(), error = null))
    }

    @Test
    fun `asks when the roster names a member with nothing kept, even with every key pinned, and keeps what verifies`() = runTest {
        val pass = pass()
        lists(said(bob), listed(carol), said(dan))
        every { crypto.pinnedMldsaKey(circle, any()) } returns "pinned"
        every { crypto.memberPqOnly(circle, any()) } returns PqOnlyKept.NONE
        every { crypto.keepMemberPqOnly(circle, any(), any(), any()) } returns PqOnlyKeep.KEPT
        val outcome = pass.run(circle, listOf(bob, carol, dan), setOf(bob))
        assertTrue(outcome.asked)
        // Bob was named; Dan is listed with a statement too and has none kept: both are kept.
        assertEquals(listOf(bob, dan), outcome.keptOnly)
        assertTrue(outcome.notKept.isEmpty())
        verify { crypto.keepMemberPqOnly(circle, bob, "51", "52") }
        verify(exactly = 0) { crypto.keepMemberPqOnly(circle, carol, any(), any()) }
        verify(exactly = 0) { crypto.pinMemberMldsaKey(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `does not ask for a member whose statement is kept, about whom it cannot say, or whom the roster did not name`() = runTest {
        val pass = pass()
        every { crypto.pinnedMldsaKey(circle, any()) } returns "pinned"
        for (state in listOf(PqOnlyKept.KEPT, PqOnlyKept.UNREADABLE)) {
            every { crypto.memberPqOnly(circle, bob) } returns state
            assertFalse("$state", pass.run(circle, listOf(bob, carol), setOf(bob)).asked)
        }
        // A read that fails is "cannot say", never "nothing kept".
        every { crypto.memberPqOnly(circle, bob) } throws MobileException.StorageException("the key store can't be read")
        assertFalse(pass.run(circle, listOf(bob, carol), setOf(bob)).asked)
        every { crypto.memberPqOnly(circle, bob) } returns PqOnlyKept.NONE
        assertFalse("not named", pass.run(circle, listOf(bob, carol), emptySet()).asked)
        assertFalse("named, but not a member this pass was given", pass.run(circle, listOf(carol), setOf(bob)).asked)
        coVerify(exactly = 0) { api.getMemberPublicKeysWithMldsa(any(), any()) }
        verify(exactly = 0) { crypto.keepMemberPqOnly(any(), any(), any(), any()) }
    }

    @Test
    fun `keeps only after the pin, so a member whose ML-DSA key is pinned on this pass is kept on the same pass`() = runTest {
        val pass = pass()
        lists(said(bob))
        every { crypto.memberPqOnly(circle, bob) } returns PqOnlyKept.NONE
        every { crypto.keepMemberPqOnly(circle, bob, any(), any()) } returns PqOnlyKeep.KEPT
        val outcome = pass.run(circle, listOf(bob), setOf(bob))
        assertEquals(listOf(bob), outcome.pinned)
        assertEquals(listOf(bob), outcome.keptOnly)
        verifyOrder {
            crypto.pinMemberMldsaKey(circle, bob, any(), any(), any(), any(), any(), any())
            crypto.keepMemberPqOnly(circle, bob, "51", "52")
        }
    }

    @Test
    fun `keeps nothing for someone it was not given, a statement with one signature, or a member already kept`() = runTest {
        val pass = pass()
        val stranger = "e0000000-0000-4000-8000-00000000000e"
        lists(said(bob, mldsa = null), said(carol), said(dan), said(stranger))
        every { crypto.pinnedMldsaKey(circle, any()) } returns "pinned"
        every { crypto.memberPqOnly(circle, any()) } returns PqOnlyKept.NONE
        every { crypto.memberPqOnly(circle, dan) } returns PqOnlyKept.UNREADABLE
        every { crypto.keepMemberPqOnly(circle, any(), any(), any()) } returns PqOnlyKeep.KEPT
        val outcome = pass.run(circle, listOf(bob, carol, dan), setOf(carol))
        assertEquals(listOf(carol), outcome.keptOnly)
        verify(exactly = 1) { crypto.keepMemberPqOnly(any(), any(), any(), any()) }
    }

    @Test
    fun `a statement that was not kept is reported and never fails the pass, under the same hourly limit`() = runTest {
        val pass = pass()
        lists(said(bob), said(dan))
        every { crypto.pinnedMldsaKey(circle, any()) } returns "pinned"
        every { crypto.memberPqOnly(circle, any()) } returns PqOnlyKept.NONE
        every { crypto.keepMemberPqOnly(circle, bob, any(), any()) } returns PqOnlyKeep.NOT_VERIFIED
        every { crypto.keepMemberPqOnly(circle, dan, any(), any()) } throws MobileException.InvalidInput("not hex")
        val outcome = pass.run(circle, listOf(bob, dan), setOf(bob, dan))
        assertTrue(outcome.keptOnly.isEmpty())
        assertEquals(listOf(bob to "NOT_VERIFIED", dan to "error"), outcome.notKept)
        // Still nothing kept, but asked a moment ago: not again within the hour.
        assertFalse(pass.run(circle, listOf(bob, dan), setOf(bob, dan)).asked)
        clock += MlDsaPinPass.ASK_INTERVAL_MS
        assertTrue(pass.run(circle, listOf(bob, dan), setOf(bob, dan)).asked)
    }
}
