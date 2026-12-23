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

import com.pingolin.track.data.local.entity.PlaceEntity

/**
 * When a saved place counts as moved, and from when its new centre is judged. One rule for Android, iOS and the
 * web. The server sends no word of a move: each device compares the centre it last knew with the one it reads.
 */
object PlaceMoveRule {

    /** The furthest back a move noticed now may be dated. */
    const val MAX_NOTICED_LATE_MS: Long = 24 * 60 * 60 * 1000L

    /** How old this phone's places list may be when it reports a crossing without reading it again. */
    const val LIST_FRESH_MS: Long = 10 * 60 * 1000L

    /** How far past this phone's clock a move may be dated and still count. */
    const val CLOCK_TOLERANCE_MS: Long = 60 * 1000L

    /**
     * [at], or null when it lies ahead of [now]: the clock ran ahead when the move was noticed and has been set back.
     * Kept, it would hold every fix at the place back until that date. The old standing went when the move was
     * noticed, so without it the next fix says where someone stands.
     */
    fun unlessAhead(at: Long?, now: Long): Long? = at?.takeIf { it <= now + CLOCK_TOLERANCE_MS }

    /** The radius alerts use: the alert ring where one is set, else the place's own. */
    fun ringRadius(place: PlaceEntity): Int = place.boundaryRadius ?: place.radius

    /**
     * Further than the new ring's exit margin. Up to there, unless the ring shrank too, someone inside the old one is
     * still within the new one's exit threshold, so nobody is judged to have left by it. A new radius alone is no move.
     */
    fun countsAsMove(oldLat: Double, oldLng: Double, newLat: Double, newLng: Double, newRadiusM: Int): Boolean =
        PlaceAlertRules.distanceMeters(oldLat, oldLng, newLat, newLng) > PlaceAlertRules.exitMarginMeters(newRadiusM.toDouble())

    /** [now]'s centre against the one this phone held in [before]. */
    fun moved(before: PlaceEntity, now: PlaceEntity): Boolean =
        countsAsMove(before.latitude, before.longitude, now.latitude, now.longitude, ringRadius(now))

    /**
     * The time after which fixes are judged against the new centre: when the version carrying it was sealed
     * ([writtenAt], in its location), never after this phone noticed and never more than a day before. No readable
     * time gives [noticedAt].
     */
    fun movedAt(writtenAt: Long?, noticedAt: Long): Long =
        (writtenAt?.takeIf { it > 0 } ?: noticedAt).coerceIn(noticedAt - MAX_NOTICED_LATE_MS, noticedAt)
}
