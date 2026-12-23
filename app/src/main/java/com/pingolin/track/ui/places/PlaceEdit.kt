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

/**
 * What the person changed in the edit dialog, against the place as it opened; null for what they left alone. Only
 * these are saved, so an editor left open doesn't undo what another device changed meanwhile.
 */
internal data class PlaceEdit(val name: String?, val notes: String?, val icon: String?, val color: String?) {

    val isEmpty: Boolean get() = name == null && notes == null && icon == null && color == null

    companion object {
        /** What the dialog shows for a place that has none. */
        const val DEFAULT_ICON = "home"
        const val DEFAULT_COLOR = "#2196F3"

        fun of(opened: PlaceEntity, name: String, notes: String, icon: String, color: String) = PlaceEdit(
            name = name.trim().takeIf { it != opened.name.trim() },
            // "" clears the notes.
            notes = notes.trim().takeIf { it != opened.notes.orEmpty().trim() },
            icon = icon.takeIf { it != (opened.icon ?: DEFAULT_ICON) },
            color = color.takeIf { it != (opened.color ?: DEFAULT_COLOR) },
        )
    }
}
