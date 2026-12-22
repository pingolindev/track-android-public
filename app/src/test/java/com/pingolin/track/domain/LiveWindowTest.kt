/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Live" is 30 minutes on every client, and the map has no other window. */
class LiveWindowTest {

    @Test
    fun `live is thirty minutes`() {
        assertEquals(30 * 60_000L, LiveWindow.LIVE_WINDOW_MS)
        assertTrue(LiveWindow.isLive(0))
        assertTrue(LiveWindow.isLive(30 * 60_000L))
        assertFalse(LiveWindow.isLive(30 * 60_000L + 1))
    }

    @Test
    fun `the map judges every marker by it`() {
        val map = File("src/main/java/com/pingolin/track/ui/map/MapFragment.kt").readText()
        assertFalse("a 15-minute window is left on the map", map.contains("15 * 60_000L"))
        assertEquals(3, Regex("""LiveWindow\.isLive\(""").findAll(map).count())
    }
}
