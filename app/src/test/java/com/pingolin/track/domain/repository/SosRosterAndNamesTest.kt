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

import com.pingolin.track.data.remote.dto.EncryptedPayload
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * What an SOS's judge reads from the member list: who this device SHOWS in a circle, once this
 * process judged its complete list, and whether a member's name opened here or is the server's
 * plain fallback.
 */
class SosRosterAndNamesTest {

    @After
    fun tearDown() = clearAllMocks()

    @Test
    fun `the roster an SOS reads - no decision before this process judged the list, then only the members shown`() = runTest {
        val h = TrustHarness(selfRole = "member")
        assertNull("no member list judged in this process", h.repository.memberShownIn("c-1", "owner"))
        h.earlierSeed("me", "owner")

        h.serverLists(listOf(h.rosterMember("me"), h.rosterMember("owner", role = "owner"), h.rosterMember("old")))
        h.repository.refreshMembers("c-1")

        assertEquals(true, h.repository.memberShownIn("c-1", "owner"))
        assertEquals("this account itself", true, h.repository.memberShownIn("c-1", "me"))
        assertEquals("listed and hidden here", false, h.repository.memberShownIn("c-1", "old"))
        assertEquals("not listed", false, h.repository.memberShownIn("c-1", "stranger"))
        assertNull("another circle: no decision", h.repository.memberShownIn("c-2", "owner"))
    }

    @Test
    fun `a member's name opened here is marked so, and the list's plain fallback never is`() = runTest {
        val h = TrustHarness(selfRole = "member")
        h.earlierSeed("me", "owner")
        val sealed = EncryptedPayload(nonce = "n", ciphertext = "sealed-olivia")
        val broken = EncryptedPayload(nonce = "n", ciphertext = "doesn't open")
        every { h.cryptoManager.decryptDataV2("c-1", any(), "display_name") } answers {
            if (arg<uniffi.pingolin_mobile.EncryptedData>(1).ciphertext == "sealed-olivia") "Olivia" else throw IllegalStateException("no")
        }
        h.serverLists(listOf(h.rosterMember("me"), h.rosterMember("owner", role = "owner").copy(encryptedDisplayName = sealed)))
        h.repository.refreshMembers("c-1")
        var rows = h.storedRows.associateBy { it.userId }
        assertEquals("Olivia", rows.getValue("owner").displayName)
        assertTrue(rows.getValue("owner").nameOpened)
        assertEquals("Me", rows.getValue("me").displayName)
        assertFalse("a plain name is the server's", rows.getValue("me").nameOpened)

        h.serverLists(listOf(
            h.rosterMember("me"),
            h.rosterMember("owner", role = "owner").copy(displayName = "Owner (the server's)", encryptedDisplayName = broken),
        ))
        h.repository.refreshMembers("c-1")
        rows = h.storedRows.associateBy { it.userId }
        assertEquals("Owner (the server's)", rows.getValue("owner").displayName)
        assertFalse("a sealed name that doesn't open falls back, unmarked", rows.getValue("owner").nameOpened)
    }

    /** The server lists the owner's sealed name as [ciphertext], with no plain name beside it. */
    private fun TrustHarness.listsOwnerSealedAs(ciphertext: String?) = serverLists(listOf(
        rosterMember("me"),
        rosterMember("owner", role = "owner").copy(
            displayName = null,
            encryptedDisplayName = ciphertext?.let { EncryptedPayload(nonce = "n", ciphertext = it) },
        ),
    ))

    private fun TrustHarness.opens(vararg names: Pair<String, String>) {
        val openable = names.toMap()
        every { cryptoManager.decryptDataV2("c-1", any(), "display_name") } answers {
            openable[arg<uniffi.pingolin_mobile.EncryptedData>(1).ciphertext] ?: throw IllegalStateException("no")
        }
        coEvery { circleMemberDao.getByCircle("c-1") } answers { storedRows }
    }

    @Test
    fun `a name this phone opened before stays when it can't be opened now`() = runTest {
        val h = TrustHarness(selfRole = "member")
        h.earlierSeed("me", "owner")
        h.opens("sealed-olivia" to "Olivia", "sealed-alicia" to "Alicia")
        suspend fun ownerRow() = run { h.repository.refreshMembers("c-1"); h.storedRows.first { it.userId == "owner" } }

        h.listsOwnerSealedAs("sealed-olivia")
        assertEquals("Olivia", ownerRow().displayName)

        // Sealed under a key version this phone doesn't hold any more (a start that lost it).
        h.listsOwnerSealedAs("doesn't open")
        val kept = ownerRow()
        assertEquals("Olivia", kept.displayName)
        assertTrue("it is the name the member sealed, opened here", kept.nameOpened)
        // And the refresh after, with the same.
        assertEquals("Olivia", ownerRow().displayName)

        // One that opens is the name from then on.
        h.listsOwnerSealedAs("sealed-alicia")
        assertEquals("Alicia", ownerRow().displayName)
        h.listsOwnerSealedAs("doesn't open")
        assertEquals("Alicia", ownerRow().displayName)

        // No sealed name at all: nothing was sealed, nothing is kept.
        h.listsOwnerSealedAs(null)
        val none = ownerRow()
        assertEquals("Member", none.displayName)
        assertFalse(none.nameOpened)
    }

    @Test
    fun `a name never opened here is not kept, and the server's plain name never is`() = runTest {
        val h = TrustHarness(selfRole = "member")
        h.earlierSeed("me", "owner")
        h.opens()
        suspend fun ownerRow() = run { h.repository.refreshMembers("c-1"); h.storedRows.first { it.userId == "owner" } }

        h.listsOwnerSealedAs("doesn't open")
        val member = ownerRow()
        assertEquals("Member", member.displayName)
        assertFalse(member.nameOpened)

        // The server's plain name is shown, unmarked, and is no name opened here to keep.
        h.serverLists(listOf(
            h.rosterMember("me"),
            h.rosterMember("owner", role = "owner").copy(displayName = "Owner (the server's)", encryptedDisplayName = EncryptedPayload("n", "doesn't open")),
        ))
        assertEquals("Owner (the server's)", ownerRow().displayName)
        h.listsOwnerSealedAs("doesn't open")
        assertEquals("Member", ownerRow().displayName)
    }

    @Test
    fun `a key import that moves a circle's version takes this account's own open SOS there along, and one that moves none doesn't`() = runTest {
        val h = TrustHarness(selfRole = "member")
        coEvery { h.tracksApi.getCircleKeys() } returns Response.success(ApiResponse(success = true, error = null, data = listOf(
            CircleKeyBundleResponse("c-1", EncryptedPayload("n", "c"), "e", 4, senderUserId = "owner"),
        )))
        every { h.cryptoManager.storeCircleKey(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            h.heldKeyVersion = 4
            Unit
        }

        h.repository.importCircleKeys()
        // The import is the key read the re-seal needs: none again.
        coVerify(exactly = 1) { h.sosRepository.resealOwn(setOf("c-1"), keysRead = true) }

        h.repository.importCircleKeys()
        coVerify(exactly = 1) { h.sosRepository.resealOwn(any(), any()) }
    }

    @Test
    fun `a key import that moves a circle's version has an SOS waiting there judged again, and one that moves none doesn't`() = runTest {
        val h = TrustHarness(selfRole = "member")
        coEvery { h.tracksApi.getCircleKeys() } returns Response.success(ApiResponse(success = true, error = null, data = listOf(
            CircleKeyBundleResponse("c-1", EncryptedPayload("n", "c"), "e", 4, senderUserId = "owner"),
        )))
        every { h.cryptoManager.storeCircleKey(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            h.heldKeyVersion = 4
            Unit
        }

        h.repository.importCircleKeys()
        verify(exactly = 1) { h.sosRepository.keysMoved(setOf("c-1")) }

        h.repository.importCircleKeys()
        verify(exactly = 1) { h.sosRepository.keysMoved(any()) }
    }
}
