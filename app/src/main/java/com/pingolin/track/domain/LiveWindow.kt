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

/**
 * How recent a member's location must be for the map to draw them as live, in colour.
 *
 * 30 minutes, the same on every client (iOS `MemberPalette.staleThresholdMs`, web
 * `LIVE_WINDOW_MS`). A still phone checks in every 15 minutes at most, so a live one
 * never reads as gone between two check-ins.
 */
object LiveWindow {
    const val LIVE_WINDOW_MS = 30 * 60_000L

    /** Whether a location [ageMs] old is still live. */
    fun isLive(ageMs: Long): Boolean = ageMs <= LIVE_WINDOW_MS
}
