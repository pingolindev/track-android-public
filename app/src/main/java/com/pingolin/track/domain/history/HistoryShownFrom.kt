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

package com.pingolin.track.domain.history

/**
 * A minor's location history from the moment they turn it on.
 *
 * The server holds back every row of theirs received before the moment, or from an earlier day. What it can't
 * tell is a point taken before the moment and received after it, the same day: the time a point was taken is
 * sealed. So the members list carries the moment (`history_shown_from`), and the history drops a point sealed
 * before it, after decrypting it. Every Track client follows the same rule: its answers
 * (history-shown-from-vectors.json) are pinned in HistoryShownFromVectorsTest, as Track web and iOS pin them.
 */
object HistoryShownFrom {

    /** YYYY-MM-DDTHH:MM:SS, at most three fraction digits, then Z or an offset. */
    private val VALUE =
        Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,3}))?(?:Z|([+-])(\d{2}):(\d{2}))$""")

    /**
     * Whether a point sealed at [tMs] shows, for a member whose `history_shown_from` is [value]. [value] null: no
     * moment, every point shows. A value that is not an instant by the rule hides every point of that member, and
     * a point with no readable sealed time ([tMs] null) doesn't show while there is a moment.
     */
    fun shown(value: String?, tMs: Long?): Boolean {
        if (value == null) return true
        val moment = momentMs(value) ?: return false
        return tMs != null && tMs >= moment
    }

    /** [value] in milliseconds since the epoch, or null when it is not an instant by the rule. */
    fun momentMs(value: String): Long? {
        val g = VALUE.matchEntire(value)?.groupValues ?: return null
        val year = g[1].toInt()
        val month = g[2].toInt()
        val day = g[3].toInt()
        val hour = g[4].toInt()
        val minute = g[5].toInt()
        val second = g[6].toInt()
        val millis = if (g[7].isEmpty()) 0 else (g[7] + "00").substring(0, 3).toInt()
        if (month !in 1..12 || day < 1 || day > java.time.YearMonth.of(year, month).lengthOfMonth()) return null
        if (hour > 23 || minute > 59 || second > 59) return null
        var offsetMinutes = 0
        if (g[8].isNotEmpty()) {
            val offsetHours = g[9].toInt()
            val offsetMins = g[10].toInt()
            if (offsetHours > 23 || offsetMins > 59) return null
            offsetMinutes = (offsetHours * 60 + offsetMins) * (if (g[8] == "+") 1 else -1)
        }
        val epochSecond = java.time.LocalDateTime.of(year, month, day, hour, minute, second)
            .toEpochSecond(java.time.ZoneOffset.UTC) - offsetMinutes * 60L
        return epochSecond * 1000 + millis
    }
}
