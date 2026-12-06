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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** This account's own sealed name: which name, and when a circle is owed it. As iOS's ownName / ownNameOwed. */
class OwnNameTest {

    @Test
    fun `the display name, else the address, never a blank one`() {
        assertEquals("Sam", OwnName.of("  Sam ", "sam@x.test"))
        assertEquals("sam@x.test", OwnName.of("   ", " sam@x.test "))
        assertEquals("sam@x.test", OwnName.of(null, "sam@x.test"))
        assertNull(OwnName.of(" ", null))
        assertNull(OwnName.of(null, null))
    }

    @Test
    fun `none sealed - sealed at once, and the same name under an older key - sealed again`() {
        assertEquals(OwnName.Step.SEAL, OwnName.step("Sam", null, sealedPresent = false, holdsCurrentKey = true))
        assertEquals(OwnName.Step.SEAL, OwnName.step("Sam", OwnName.Opened("Sam", current = false), sealedPresent = true, holdsCurrentKey = true))
    }

    @Test
    fun `another name, or one that doesn't open - the account's name is asked for first`() {
        assertEquals("renamed somewhere", OwnName.Step.ASK_FIRST, OwnName.step("Sam", OwnName.Opened("Samuel", current = true), sealedPresent = true, holdsCurrentKey = true))
        assertEquals(OwnName.Step.ASK_FIRST, OwnName.step("Sam", OwnName.Opened("Samuel", current = false), sealedPresent = true, holdsCurrentKey = true))
        assertEquals("doesn't open", OwnName.Step.ASK_FIRST, OwnName.step("Sam", null, sealedPresent = true, holdsCurrentKey = true))
    }

    @Test
    fun `nothing when it opens as this name under the current key`() {
        assertEquals(OwnName.Step.NOTHING, OwnName.step("Sam", OwnName.Opened("Sam", current = true), sealedPresent = true, holdsCurrentKey = true))
        assertEquals("the name compared as sealed", OwnName.Step.NOTHING, OwnName.step(" Sam ", OwnName.Opened("Sam", current = true), sealedPresent = true, holdsCurrentKey = true))
    }

    @Test
    fun `nothing without the current key or without a name`() {
        assertEquals(OwnName.Step.NOTHING, OwnName.step("Sam", null, sealedPresent = false, holdsCurrentKey = false))
        assertEquals(OwnName.Step.NOTHING, OwnName.step("Sam", OwnName.Opened("Samuel", current = true), sealedPresent = true, holdsCurrentKey = false))
        assertEquals(OwnName.Step.NOTHING, OwnName.step(null, null, sealedPresent = false, holdsCurrentKey = true))
        assertEquals(OwnName.Step.NOTHING, OwnName.step("  ", null, sealedPresent = false, holdsCurrentKey = true))
    }

    @Test
    fun `a profile counts only as the account's own name`() {
        assertEquals(OwnName.Account("Sam"), OwnName.account(com.pingolin.track.data.remote.dto.ProfileResponse("Sam", nameSource = "account")))
        assertEquals("no name: the address stands in", OwnName.Account(null), OwnName.account(com.pingolin.track.data.remote.dto.ProfileResponse(null, nameSource = "account")))
        assertEquals(OwnName.Account(null), OwnName.account(com.pingolin.track.data.remote.dto.ProfileResponse("  ", nameSource = "account")))
        for (source in listOf("track", "unknown", null)) {
            assertNull(source.toString(), OwnName.account(com.pingolin.track.data.remote.dto.ProfileResponse("Sam", nameSource = source)))
        }
    }
}
