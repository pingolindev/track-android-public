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

import com.pingolin.track.domain.repository.CopyRule.Form
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The writers' rule for key copies: the same table as Track web's
 * lib/sealAlone `ruledCopyFields` and iOS's `CopyRule`.
 */
class CopyRuleTest {
    private fun form(whole: Boolean, half: Boolean, alone: Boolean = false, recipientHeld: Boolean = false, senderHeld: Boolean = false) =
        CopyRule.form(sealWhole = whole, sealHalf = half, alone = alone, recipientHeld = recipientHeld, senderHeld = senderHeld)

    @Test
    fun `is rule 5 as before when neither end is held`() {
        assertEquals(Form.BOTH, form(whole = true, half = false))
        assertEquals(Form.BOTH, form(whole = true, half = true))
        assertEquals(Form.SEAL_ALONE, form(whole = true, half = false, alone = true))
        assertEquals(Form.CLASSICAL, form(whole = false, half = false, alone = true))
        assertEquals(Form.CLASSICAL, form(whole = false, half = false))
    }

    @Test
    fun `to a recipient held to seals - the seal alone, and no copy at all without a whole seal`() {
        assertEquals(Form.SEAL_ALONE, form(whole = true, half = false, recipientHeld = true))
        assertEquals(Form.SEAL_ALONE, form(whole = true, half = true, recipientHeld = true))
        // Never the classical wrap in its place, whatever readiness said.
        assertEquals(Form.NONE, form(whole = false, half = false, recipientHeld = true))
        assertEquals(Form.NONE, form(whole = false, half = false, alone = true, recipientHeld = true))
    }

    @Test
    fun `from a sender held to pairs - a seal only when both halves sign it`() {
        // For a member who is not held to seals the classical wrap still goes, with the paired seal beside it.
        assertEquals(Form.BOTH, form(whole = true, half = true, senderHeld = true))
        assertEquals(Form.SEAL_ALONE, form(whole = true, half = true, alone = true, senderHeld = true))
        // A seal with its Ed25519 half alone is left out.
        assertEquals(Form.CLASSICAL, form(whole = true, half = false, senderHeld = true))
        assertEquals(Form.CLASSICAL, form(whole = true, half = false, alone = true, senderHeld = true))
        assertEquals(Form.CLASSICAL, form(whole = false, half = false, senderHeld = true))
        // To an account held to seals (its own copy too): the paired seal alone, or nothing.
        assertEquals(Form.SEAL_ALONE, form(whole = true, half = true, recipientHeld = true, senderHeld = true))
        assertEquals(Form.NONE, form(whole = true, half = false, recipientHeld = true, senderHeld = true))
        assertEquals(Form.NONE, form(whole = false, half = false, recipientHeld = true, senderHeld = true))
    }

    /** Read from the source: every copy the two repositories write goes through the rule. */
    @Test
    fun `no writer composes a copy past the rule`() {
        val main = File("src/main/java/com/pingolin/track/domain/repository")
        val circles = File(main, "CircleRepository.kt").readText()
        assertFalse("sealAloneIf decided by readiness alone", circles.contains("sealAloneIf"))
        // Delivery, rotation, eject, the invitation, its renewal: each asks the rule once (five uses,
        // beside the five request types' own `ruled`).
        assertEquals(5, Regex("""\)\.ruled\(|\n\s+\.ruled\(""").findAll(circles).count())
        assertEquals(5, Regex("""private fun [\w.]+\.ruled\(form: CopyRule\.Form\)""").findAll(circles).count())
        // The creator's own copy asks it too.
        assertEquals(1, Regex("""copyForm\(emptyMap\(\), recorded\.circleId, selfUserId, selfUserId, ownSeal, alone = false\)""").findAll(circles).count())
        // The personal copy: an account held to pairs publishes it as a paired seal alone, or not at all.
        val locations = File(main, "LocationRepository.kt").readText()
        assertEquals(2, Regex("""if \(held && !\w+\.goesFromHeldAccount\(\)\)""").findAll(locations).count())
        assertEquals(2, Regex("""val held = ownHeldToPairs\(selfUserId\)""").findAll(locations).count())
    }
}
