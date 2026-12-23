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

package com.pingolin.track.ui.places

import com.pingolin.track.data.local.entity.PlaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edit dialog saves only what the person changed: the rest is the server's, changed elsewhere or not. */
class PlaceEditTest {

    private val opened = PlaceEntity(
        id = "p-1", circleId = "self", name = "Home ", notes = "Gate code", address = null, latitude = 1.0, longitude = 2.0,
        radius = 150, icon = "work", color = "#F44336", createdAt = 0, updatedAt = 0,
    )

    @Test
    fun `each field goes only when it was changed`() {
        fun edit(name: String = "Home", notes: String = "Gate code", icon: String = "work", color: String = "#F44336") =
            PlaceEdit.of(opened, name, notes, icon, color)
        assertTrue(edit().isEmpty)
        assertEquals(PlaceEdit("House", null, null, null), edit(name = "House"))
        assertEquals("cleared, not left alone", PlaceEdit(null, "", null, null), edit(notes = ""))
        assertEquals(PlaceEdit(null, null, "home", null), edit(icon = "home"))
        assertEquals(PlaceEdit(null, null, null, "#2196F3"), edit(color = "#2196F3"))
    }

    @Test
    fun `what the dialog shows for a place without an icon, a colour or notes is no change`() {
        val bare = opened.copy(notes = null, icon = null, color = null)
        assertTrue(PlaceEdit.of(bare, "Home", "", PlaceEdit.DEFAULT_ICON, PlaceEdit.DEFAULT_COLOR).isEmpty)
    }

    @Test
    fun `a row is drawn again for a new spot, icon or notes, and not for a new order or another sync`() {
        assertTrue(sameRow(opened, opened.copy(sortOrder = 3, createdAt = 9, updatedAt = 9)))
        for (changed in listOf(
            opened.copy(latitude = 1.5), opened.copy(icon = "home"), opened.copy(color = null), opened.copy(notes = null),
            opened.copy(alertsEnabled = true), opened.copy(sharedCircles = "c-1"), opened.copy(isOwner = false),
        )) assertTrue("$changed", !sameRow(opened, changed))
    }
}
