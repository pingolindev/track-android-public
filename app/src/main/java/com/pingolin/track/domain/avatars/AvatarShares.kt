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

package com.pingolin.track.domain.avatars

/**
 * Which circles this account's picture has to be wrapped for, so the people there can open it. Pure;
 * AvatarRepository does the wrapping, behind the current-key gate.
 *
 * A circle wants a wrap when this phone seals under the key the circle uses now and the server holds no
 * wrap of the picture's key for it, or one under an older version. Never from a phone that is behind: a
 * wrap under an old version is one that people who joined since may not open.
 */
internal object AvatarShares {

    /** What one `PUT /avatar` takes; the share check brings the rest, one at a time. */
    const val MAX_IN_SAVE = 50

    /** A circle as this phone holds it. [version]: what it seals under there, null with none in use. */
    data class Held(val circleId: String, val version: Int?, val behind: Boolean)

    data class Due(val circleId: String, val version: Int)

    /** One try: this picture, for this circle, under this version. */
    fun attempt(avatarId: String, circleId: String, version: Int): String = "$avatarId|$circleId|$version"

    /** The circle of an [attempt]. */
    fun circleOf(attempt: String): String = attempt.substringAfter('|').substringBefore('|')

    /**
     * The circles [avatarId]'s key is to be wrapped for, by circle id, each under the version in use here.
     * [shared]: the versions the server holds wraps under, by circle. [tried]: the [attempt]s already answered.
     */
    fun due(avatarId: String, circles: List<Held>, shared: Map<String, Int>, tried: Set<String>): List<Due> =
        circles.sortedBy { it.circleId }.mapNotNull { circle ->
            val version = circle.version
            when {
                version == null || version < 1 || circle.behind -> null
                (shared[circle.circleId] ?: 0) >= version -> null
                attempt(avatarId, circle.circleId, version) in tried -> null
                else -> Due(circle.circleId, version)
            }
        }
}
