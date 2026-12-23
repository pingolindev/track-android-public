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

import com.pingolin.track.data.local.entity.NotificationEntity
import com.pingolin.track.util.AccountIds
import kotlin.math.abs

/** One arrival or departure, as a notification row knows it: where, who, which way, when. */
data class CrossingKey(val placeId: String, val userId: String, val enter: Boolean, val at: Long) {

    /** The same place and member, the other way or not. */
    fun sameVisitor(other: CrossingKey): Boolean = placeId == other.placeId && userId == other.userId

    companion object {
        /** Null unless everything about it is known: a row that pairs on a guess could hide another crossing. */
        fun of(placeId: String?, userId: String?, enter: Boolean?, at: Long?): CrossingKey? {
            val place = AccountIds.canonical(placeId) ?: return null
            val user = AccountIds.canonical(userId) ?: return null
            return CrossingKey(place, user, enter ?: return null, at ?: return null)
        }

        fun of(crossing: PlaceAlertRules.Crossing): CrossingKey? = of(
            crossing.placeId, crossing.userId, crossing.transition == PlaceAlertRules.Transition.ENTER, crossing.crossedAt,
        )

        /** As a row keeps them ([NotificationEntity.crossings]); null for none. */
        fun write(keys: List<CrossingKey>): String? = keys
            .joinToString(";") { "${it.placeId},${it.userId},${if (it.enter) "enter" else "exit"},${it.at}" }
            .ifEmpty { null }

        fun read(text: String?): List<CrossingKey> = text?.split(';').orEmpty().mapNotNull { one ->
            val parts = one.split(',')
            if (parts.size != 4) return@mapNotNull null
            of(parts[0], parts[1], when (parts[2]) { "enter" -> true; "exit" -> false; else -> null }, parts[3].toLongOrNull())
        }
    }
}

/**
 * The notification list's reading of place alerts: one crossing is one row. This phone writes a row for a crossing it
 * judged, and the server writes one for each alert that matched its member's report, so the same arrival can be in the
 * table several times. Every row stays in the table; this says which one shows and which it stands for.
 */
object CrossingRows {

    /** A row that shows, and the rows of the same crossing it hides. */
    data class Shown(val row: NotificationEntity, val hides: List<NotificationEntity>) {
        val all: List<NotificationEntity> get() = listOf(row) + hides
    }

    /** Rows of one crossing, or one row that pairs with nothing. [own] is this phone's, when it has one. */
    internal class Group(val own: NotificationEntity?, val server: List<NotificationEntity>) {
        val all: List<NotificationEntity> get() = listOfNotNull(own) + server
        /** Dismissing any of them dismissed the crossing, whichever row came later. */
        val dismissed: Boolean get() = all.any { it.dismissed }
    }

    fun isOwn(row: NotificationEntity): Boolean = row.id.startsWith(OWN_PREFIX)

    /**
     * Whether [a] and [b] are one crossing: the same place, member and direction, close in time, and nothing known the
     * other way between them ([known]), since then someone left and came back.
     */
    fun same(a: CrossingKey, b: CrossingKey, known: Collection<CrossingKey>): Boolean {
        if (!a.sameVisitor(b) || a.enter != b.enter) return false
        if (abs(a.at - b.at) > PlaceAlertRules.CROSSING_EVENT_MATCH_MS) return false
        val from = minOf(a.at, b.at)
        val to = maxOf(a.at, b.at)
        return known.none { it.sameVisitor(a) && it.enter != a.enter && it.at > from && it.at < to }
    }

    internal fun group(rows: List<NotificationEntity>): List<Group> {
        val keys = rows.associate { it.id to CrossingKey.read(it.crossings) }
        val byVisitor = keys.values.flatten().groupBy { it.placeId to it.userId }
        fun same(a: CrossingKey, b: CrossingKey) = same(a, b, byVisitor[a.placeId to a.userId].orEmpty())

        val own = rows.filter { isOwn(it) && keys.getValue(it.id).isNotEmpty() }
        val server = rows.filter { !isOwn(it) && keys.getValue(it.id).size == 1 }
        val ownByVisitor = own.flatMap { row -> keys.getValue(row.id).map { it to row } }.groupBy { it.first.placeId to it.first.userId }

        val hiddenBy = HashMap<String, MutableList<NotificationEntity>>()
        val left = mutableListOf<NotificationEntity>()
        for (row in server) {
            val key = keys.getValue(row.id).single()
            val nearest = ownByVisitor[key.placeId to key.userId].orEmpty()
                .filter { (mine, _) -> same(mine, key) }
                .minByOrNull { (mine, _) -> abs(mine.at - key.at) }
            if (nearest == null) left += row else hiddenBy.getOrPut(nearest.second.id) { mutableListOf() } += row
        }

        // Server rows of a crossing this phone has no row for: together with the first of them.
        val clusters = mutableListOf<MutableList<NotificationEntity>>()
        for (row in left.sortedBy { keys.getValue(it.id).single().at }) {
            val key = keys.getValue(row.id).single()
            val cluster = clusters.lastOrNull { same(keys.getValue(it.first().id).single(), key) }
            if (cluster == null) clusters += mutableListOf(row) else cluster += row
        }

        val grouped = (own.map { it.id } + server.map { it.id }).toSet()
        return own.map { Group(it, hiddenBy[it.id].orEmpty()) } +
            clusters.map { Group(null, it) } +
            rows.filter { it.id !in grouped }.map { Group(null, listOf(it)) }
    }

    /** What the list shows of [rows], in their order. */
    fun shown(rows: List<NotificationEntity>): List<Shown> {
        val order = rows.withIndex().associate { it.value.id to it.index }
        return group(rows).filterNot { it.dismissed }.map { group ->
            val row = group.own
                // Unread while any of them is: with no row of this phone's, theirs are all there is to go by.
                ?: group.server.minBy { order.getValue(it.id) }.let { it.copy(isRead = group.server.all { one -> one.isRead }) }
            Shown(row, group.all.filter { it.id != row.id })
        }.sortedBy { order.getValue(it.row.id) }
    }

    /**
     * When what [row] tells happened, as far as this phone knows. A row the server wrote says when the server was told,
     * which after an outage is later than the crossing: then the crossing's own time, if it can be true. Nobody crosses
     * after the server was told, and no phone reports a crossing older than [TOLD_WITHIN_MS].
     */
    fun happenedAt(row: NotificationEntity): Long? {
        val told = row.createdAt ?: return null
        if (isOwn(row)) return told
        val crossed = CrossingKey.read(row.crossings).singleOrNull()?.at ?: return told
        return if (crossed in told - TOLD_WITHIN_MS..told) crossed else told
    }

    /** Longer than a phone keeps a waiting report. */
    private const val TOLD_WITHIN_MS = 3 * 60 * 60 * 1000L

    /** This phone's own place-alert rows; its other rows ("local-…") are about no crossing. */
    const val OWN_PREFIX = "local-place:"
}
