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

package com.pingolin.track.domain.placealerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as a move, and from when: the same answers on Android, iOS and the web. */
class PlaceMoveRuleTest {

    /** [meters] due north of 37, -122. */
    private fun north(meters: Double) = 37.0 + Math.toDegrees(meters / 6_371_000.0)

    private fun moves(meters: Double, radius: Int) =
        PlaceMoveRule.countsAsMove(37.0, -122.0, north(meters), -122.0, radius)

    @Test
    fun `a move is further than the exit margin of the new ring`() {
        // 20% of the radius, at least 20 m, at most 100 m.
        for ((radius, margin) in listOf(50 to 20.0, 150 to 30.0, 400 to 80.0, 5_000 to 100.0)) {
            assertFalse("$radius m: just inside", moves(margin - 0.5, radius))
            assertTrue("$radius m: just past", moves(margin + 0.5, radius))
        }
    }

    @Test
    fun `a new radius alone is no move`() {
        for (radius in listOf(100, 150, 25_000)) assertFalse(moves(0.0, radius))
    }

    @Test
    fun `a time ahead of the clock by more than a minute counts as none`() {
        val now = 1_800_000_000_000L
        assertEquals(now - 5_000, PlaceMoveRule.unlessAhead(now - 5_000, now))
        assertEquals("clocks differ a little", now + 60_000, PlaceMoveRule.unlessAhead(now + 60_000, now))
        assertEquals(null, PlaceMoveRule.unlessAhead(now + 60_001, now))
        assertEquals(null, PlaceMoveRule.unlessAhead(null, now))
    }

    @Test
    fun `movedAt is when it was sealed, never after the notice and never more than a day before`() {
        val noticed = 1_800_000_000_000L
        val day = 24 * 60 * 60 * 1000L
        assertEquals(noticed - 5_000, PlaceMoveRule.movedAt(noticed - 5_000, noticed))
        assertEquals("a clock ahead of this one", noticed, PlaceMoveRule.movedAt(noticed + 60_000, noticed))
        assertEquals("noticed days later", noticed - day, PlaceMoveRule.movedAt(noticed - 3 * day, noticed))
        assertEquals("no time", noticed, PlaceMoveRule.movedAt(null, noticed))
        assertEquals("no time", noticed, PlaceMoveRule.movedAt(0L, noticed))
    }
}
