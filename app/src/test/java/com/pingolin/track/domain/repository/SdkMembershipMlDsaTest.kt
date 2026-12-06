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

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MembershipStatement
import uniffi.pingolin_mobile.MembershipStatementKind
import uniffi.pingolin_mobile.SignedMembershipStatement

/**
 * A membership statement's signature as a pair. The SDK's half of every statement this device
 * signs travels with it ([MembershipStatements.Signed]), and a served half goes to the SDK's
 * check, which looks it up under the signer's pinned key.
 */
class SdkMembershipMlDsaTest {
    private val crypto = mockk<CryptoManager>()
    private val membership = SdkMembership(crypto)
    private val circle = "c1c1e0ab-0000-4000-8000-000000000001"

    @Test
    fun `a signed statement carries the SDK's ML-DSA half`() {
        val statement = MembershipStatement(
            MembershipStatementKind.INVITATION_TO_EMAIL, circle, "33333333-3333-4333-8333-333333333333",
            "11111111-1111-4111-8111-111111111111", 1L, 2L, 1, null, null, null, "zoe@example.test",
        )
        every { crypto.signInvitationToEmail(circle, any(), any()) } returns
            SignedMembershipStatement("aa", "bb", statement, "cc".repeat(3309))

        val signed = membership.signInvitationToEmail(circle, "11111111-1111-4111-8111-111111111111", "zoe@example.test")

        assertEquals("cc".repeat(3309), signed.signatureMldsaHex)
    }

    @Test
    fun `a served half goes to the SDK's check, and none when there is none`() {
        every { crypto.verifyMembershipStatement(any(), any(), any(), any()) } returns true

        assertTrue(membership.verify("aa", "bb", "dd", "cc"))
        assertTrue(membership.verify("aa", "bb", "dd"))

        verify { crypto.verifyMembershipStatement("aa", "bb", "dd", "cc") }
        verify { crypto.verifyMembershipStatement("aa", "bb", "dd", null) }
    }
}
