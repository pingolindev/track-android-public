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
import com.pingolin.track.data.remote.dto.EjectAndRotateRequest
import com.pingolin.track.data.remote.dto.EjectAndRotateResponse
import com.pingolin.track.data.remote.dto.InviteRequest
import com.pingolin.track.data.remote.dto.InviteResponse
import com.pingolin.track.data.remote.dto.MemberPublicKeyResponse
import com.pingolin.track.data.remote.dto.MemberResponse
import com.pingolin.track.data.remote.dto.RefreshRecordsResponse
import com.pingolin.track.data.remote.dto.RotateKeysRequest
import com.pingolin.track.data.remote.dto.RotateKeysResponse
import com.pingolin.track.data.remote.dto.UserPublicKeyResponse
import com.pingolin.track.domain.repository.TrustHarness.Companion.sharing
import com.pingolin.track.domain.repository.TrustHarness.Companion.signing
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * Post-quantum writers: beside each classical wrap a delivery, a rotation or an eject sends,
 * the same key sealed to the member's X-Wing key (`pq_wrap`, `pq_wrap_signature`), asked of
 * the SDK with the keys the classical wrap went to (a rotation's: this device's pins) and the
 * X-Wing key and statement member-public-keys lists.
 * The harness's SDK stand-in seals as the SDK does: this account's own copy always, anyone
 * else's only with all four keys given.
 */
class PqSealWriterTest {

    @After
    fun tearDown() = clearAllMocks()

    private val memberWrap = "pingolin.sig.v1.circle_member_wrap"
    private val rotationWrap = "pingolin.sig.v1.rotation_member_wrap"

    /** member-public-keys as auth lists them once [kemOf] members have published an X-Wing key. */
    private fun listed(
        roster: List<MemberResponse>,
        kemOf: (String) -> Boolean = { true },
        readsAlone: (String) -> Boolean = { false },
    ) = roster.map {
        MemberPublicKeyResponse(
            it.userId, it.sharingPublicKey!!, it.signingPublicKey, it.keyVersion,
            kemPublicKey = if (kemOf(it.userId)) "kem-${it.userId}" else null,
            kemKeySignature = if (kemOf(it.userId)) "kem-sig-${it.userId}" else null,
            // Track readiness: 13 = 1 | 4 | 8 for a member every session of whom reads a seal alone.
            pqReads = if (readsAlone(it.userId)) 13 else 5,
        )
    }

    // ---- delivery: a plain member's app hands a newcomer the circle ------------------

    private fun TestScope.member(writers: Boolean): TrustHarness = TrustHarness(selfRole = "member").also {
        it.repository.deliveryScope = this
        it.repository.pqSealWritersEnabled = { writers }
        it.earlierSeed("me", "owner")
    }

    private fun TrustHarness.newcomer(): List<MemberResponse> =
        listOf(rosterMember("me"), rosterMember("owner", role = "owner"), rosterMember("dan", invitation("dan", by = "owner"), keyVersion = null))

    @Test
    fun `a delivery carries a seal beside the wrap, to the X-Wing key the newcomer's statement lists, under the keys the wrap went to`() = runTest {
        val h = member(writers = true)
        val roster = h.newcomer()
        h.serverLists(roster, listed(roster))
        val delivered = h.deliveriesAccepted()

        assertEquals(1, h.repository.deliverOwedAccess("c-1"))

        val dan = delivered.getValue("dan")
        assertEquals("sig-dan", dan.wrapSignature)
        assertEquals("seal-dan", dan.pqWrap)
        assertEquals("seal-sig-dan", dan.pqWrapSignature)
        // The seal signature's ML-DSA half goes beside it.
        assertEquals("seal-mldsa-dan", dan.pqWrapSignatureMldsa)
        verify { h.cryptoManager.sealCircleKeyForMember("c-1", 3, "me", "dan", memberWrap, sharing("dan"), signing("dan"), "kem-dan", "kem-sig-dan") }
    }

    @Test
    fun `no seal for a newcomer with no X-Wing key listed - the classical wrap goes alone`() = runTest {
        val h = member(writers = true)
        val roster = h.newcomer()
        h.serverLists(roster, listed(roster, kemOf = { it != "dan" }))
        val delivered = h.deliveriesAccepted()

        assertEquals(1, h.repository.deliverOwedAccess("c-1"))

        assertEquals("sig-dan", delivered.getValue("dan").wrapSignature)
        assertNull(delivered.getValue("dan").pqWrap)
        assertNull(delivered.getValue("dan").pqWrapSignature)
    }

    @Test
    fun `with writers off nothing is sealed, whatever is listed`() = runTest {
        val h = member(writers = false)
        val roster = h.newcomer()
        h.serverLists(roster, listed(roster))
        val delivered = h.deliveriesAccepted()

        assertEquals(1, h.repository.deliverOwedAccess("c-1"))

        assertNull(delivered.getValue("dan").pqWrap)
        verify(exactly = 0) { h.cryptoManager.sealCircleKeyForMember(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    // ---- rotation and eject: an owner's app moves the circle to a new key -------------

    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val ann = "a0000000-0000-4000-8000-0000000000a1"
    private val eve = "e0e00000-0000-4000-8000-0000000000ee"
    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"

    private fun TestScope.owner(): TrustHarness {
        val h = TrustHarness(self = me, selfRole = "owner", canonicalIds = true, circleId = fam)
        h.repository.deliveryScope = this
        h.repository.pqSealWritersEnabled = { true }
        h.earlierSeed(me, ann, eve)
        h.approvalPrefs.edit().putStringSet("$me|$fam", setOf(me, ann, eve)).putBoolean("$me|$fam#seeded", true).apply()
        coEvery { h.tracksApi.refreshRecords(any()) } returns
            Response.success(ApiResponse(success = true, data = RefreshRecordsResponse(emptyList(), more = false), error = null))
        return h
    }

    @Test
    fun `a rotation seals every copy under the rotation's domain, to the keys pinned here - this account's own too`() = runTest {
        val h = owner()
        val roster = listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann))
        h.serverLists(roster, listed(roster))
        val sent = slot<RotateKeysRequest>()
        coEvery { h.tracksApi.rotateCircleKeys(fam, capture(sent)) } returns
            Response.success(ApiResponse(success = true, data = RotateKeysResponse(newKeyVersion = 4), error = null))

        h.repository.autoRotateIfNeeded(fam)

        assertTrue(sent.isCaptured)
        val byMember = sent.captured.memberKeys.associateBy { it.userId }
        assertEquals("seal-$ann", byMember.getValue(ann).pqWrap)
        assertEquals("seal-sig-$ann", byMember.getValue(ann).pqWrapSignature)
        assertEquals("seal-$me", byMember.getValue(me).pqWrap)
        verify { h.cryptoManager.sealCircleKeyForMember(fam, any(), me, ann, rotationWrap, sharing(ann), signing(ann), "kem-$ann", "kem-sig-$ann") }
    }

    @Test
    fun `an eject seals the copies of those who stay, and none for the member it removes`() = runTest {
        val h = owner()
        val roster = listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann), h.rosterMember(eve))
        h.serverLists(roster, listed(roster))
        val sent = slot<EjectAndRotateRequest>()
        coEvery { h.tracksApi.ejectAndRotate(fam, capture(sent)) } returns
            Response.success(ApiResponse(success = true, data = EjectAndRotateResponse(4, eve), error = null))

        assertTrue(h.repository.ejectMember(fam, eve).isSuccess)

        val byMember = sent.captured.memberWraps.associateBy { it.userId }
        assertEquals(null, byMember[eve])
        assertEquals("seal-$ann", byMember.getValue(ann).pqWrap)
        assertEquals("seal-sig-$ann", byMember.getValue(ann).pqWrapSignature)
        verify { h.cryptoManager.sealCircleKeyForMember(fam, any(), me, ann, rotationWrap, sharing(ann), signing(ann), "kem-$ann", "kem-sig-$ann") }
        verify(exactly = 0) { h.cryptoManager.sealCircleKeyForMember(fam, any(), any(), eve, any(), any(), any(), any(), any()) }
    }

    // ---- invitations: the wrap an invitation carries gets its seal -------------------------

    /** Accounts the invite lookup names are UUIDs (AccountIds.strict). */
    private val invitee = "da400000-0000-4000-8000-0000000000d4"

    private fun TestScope.inviter(writers: Boolean, kemListed: Boolean = true): TrustHarness = TrustHarness(selfRole = "owner").also { h ->
        h.repository.deliveryScope = this
        h.repository.pqSealWritersEnabled = { writers }
        h.earlierSeed("me", "alice")
        // No records yet: the invitation carries the key, wrapped to the invitee.
        every { h.cryptoManager.circleHasRefreshRecords("c-1") } returns false
        every { h.cryptoManager.refreshHeadVersions() } returns mapOf("c-1" to 3)
        coEvery { h.tracksApi.lookupPublicKey("dan@x.test") } returns Response.success(
            ApiResponse(
                success = true,
                data = UserPublicKeyResponse(
                    "dan@x.test", sharing(invitee), invitee, signing(invitee),
                    kemPublicKey = "kem-$invitee".takeIf { kemListed }, kemKeySignature = "kem-sig-$invitee".takeIf { kemListed },
                ),
                error = null,
            )
        )
    }

    private fun TrustHarness.invitationsTaken(): io.mockk.CapturingSlot<InviteRequest> {
        val sent = slot<InviteRequest>()
        coEvery { tracksApi.inviteToCircle("c-1", capture(sent)) } returns Response.success(ApiResponse(true, InviteResponse(delivery = "notified"), null))
        return sent
    }

    @Test
    fun `an invitation carries a seal beside its wrap, to the X-Wing key the lookup lists, under the keys the wrap went to`() = runTest {
        val h = inviter(writers = true)
        val sent = h.invitationsTaken()

        assertTrue(h.repository.inviteToCircle("c-1", "dan@x.test").isSuccess)

        assertEquals("c-${sharing(invitee)}", sent.captured.encryptedCircleKey?.ciphertext)
        assertEquals("seal-$invitee", sent.captured.pqWrap)
        assertEquals("seal-sig-$invitee", sent.captured.pqWrapSignature)
        verify {
            h.cryptoManager.sealCircleKeyForMember(
                "c-1", h.heldKeyVersion, "me", invitee, memberWrap, sharing(invitee), signing(invitee), "kem-$invitee", "kem-sig-$invitee",
            )
        }
    }

    private suspend fun TestScope.invitationGoesAlone(writers: Boolean, kemListed: Boolean) {
        val h = inviter(writers, kemListed)
        val sent = h.invitationsTaken()

        assertTrue(h.repository.inviteToCircle("c-1", "dan@x.test").isSuccess)

        assertEquals("c-${sharing(invitee)}", sent.captured.encryptedCircleKey?.ciphertext)
        assertNull(sent.captured.pqWrap)
        assertNull(sent.captured.pqWrapSignature)
    }

    @Test
    fun `no seal for an invitee with no X-Wing key listed - the wrap goes alone`() = runTest {
        invitationGoesAlone(writers = true, kemListed = false)
    }

    @Test
    fun `with writers off an invitation carries no seal, whatever is listed`() = runTest {
        invitationGoesAlone(writers = false, kemListed = true)
    }

    // ---- seals alone: a member who reads one gets the seal and nothing else ---------------

    @Test
    fun `a delivery to a member who reads a seal alone carries only the seal`() = runTest {
        val h = member(writers = true)
        val roster = h.newcomer()
        h.serverLists(roster, listed(roster, readsAlone = { it == "dan" }))
        val delivered = h.deliveriesAccepted()

        assertEquals(1, h.repository.deliverOwedAccess("c-1"))

        val dan = delivered.getValue("dan")
        assertEquals("seal-dan", dan.pqWrap)
        assertEquals("the half goes with a seal alone too", "seal-mldsa-dan", dan.pqWrapSignatureMldsa)
        assertNull(dan.encryptedCircleKey)
        assertNull(dan.ephemeralPublicKey)
        assertNull(dan.wrapSignature)
    }

    @Test
    fun `with seals alone off a reader of them still gets both`() = runTest {
        val h = member(writers = true)
        h.repository.pqSealAloneWritersEnabled = { false }
        val roster = h.newcomer()
        h.serverLists(roster, listed(roster, readsAlone = { it == "dan" }))
        val delivered = h.deliveriesAccepted()

        assertEquals(1, h.repository.deliverOwedAccess("c-1"))

        assertEquals("sig-dan", delivered.getValue("dan").wrapSignature)
        assertEquals("seal-dan", delivered.getValue("dan").pqWrap)
    }

    @Test
    fun `a rotation gives a member who reads a seal alone only the seal, and everyone else both`() = runTest {
        val h = owner()
        val roster = listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann))
        h.serverLists(roster, listed(roster, readsAlone = { it == ann }))
        val sent = slot<RotateKeysRequest>()
        coEvery { h.tracksApi.rotateCircleKeys(fam, capture(sent)) } returns
            Response.success(ApiResponse(success = true, data = RotateKeysResponse(newKeyVersion = 4), error = null))

        h.repository.autoRotateIfNeeded(fam)

        val byMember = sent.captured.memberKeys.associateBy { it.userId }
        assertEquals("seal-$ann", byMember.getValue(ann).pqWrap)
        assertNull(byMember.getValue(ann).encryptedCircleKey)
        assertNull(byMember.getValue(ann).ephemeralPublicKey)
        assertEquals("seal-$me", byMember.getValue(me).pqWrap)
        assertTrue("our own copy keeps its wrap: we don't read alone here", byMember.getValue(me).encryptedCircleKey != null)
    }
}

