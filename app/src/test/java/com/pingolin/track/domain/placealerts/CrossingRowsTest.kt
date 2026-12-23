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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One crossing is one row in the list, and nothing is hidden on a guess. */
class CrossingRowsTest {

    private companion object {
        const val HOME = "a0e0aaaa-0000-4000-8000-0000000000aa"
        const val GYM = "b0b0bbbb-0000-4000-8000-0000000000bb"
        const val ALICE = "a11ce000-0000-4000-8000-00000000a11c"
        const val BOB = "b0b00000-0000-4000-8000-000000000b0b"
        const val T = 1_800_000_000_000L
        const val MINUTE = 60_000L
    }

    private fun key(at: Long, enter: Boolean = true, place: String = HOME, who: String = ALICE) = CrossingKey(place, who, enter, at)

    private fun row(id: String, vararg keys: CrossingKey, read: Boolean = false, dismissed: Boolean = false) = NotificationEntity(
        id = id, circleId = null, notificationType = "place_alert", title = id, body = null, metadata = null, isRead = read,
        createdDayBucket = 0, crossings = CrossingKey.write(keys.toList()), dismissed = dismissed,
    )

    private fun own(vararg keys: CrossingKey, read: Boolean = false, dismissed: Boolean = false) =
        row("local-place:${keys.first().at}", *keys, read = read, dismissed = dismissed)

    private fun shown(vararg rows: NotificationEntity) = CrossingRows.shown(rows.toList()).map { it.row.id }

    @Test
    fun `this phone's row stands for every server row of its crossing, in any order`() {
        val mine = own(key(T + 15_000))
        val rows = arrayOf(row("n-1", key(T)), row("n-2", key(T)), mine, row("n-3", key(T + 20_000)))
        assertEquals(listOf(mine.id), shown(*rows))
        assertEquals(listOf(mine.id), shown(*rows.reversedArray()))
        assertEquals(setOf("n-1", "n-2", "n-3"), CrossingRows.shown(rows.toList()).single().hides.map { it.id }.toSet())
    }

    @Test
    fun `server rows alone show as one, the newest`() {
        assertEquals(listOf("newest"), shown(row("newest", key(T)), row("n-1", key(T)), row("n-2", key(T + 1_000))))
    }

    @Test
    fun `another place, member, direction or time is another crossing`() {
        val mine = own(key(T))
        for (other in listOf(
            key(T, place = GYM), key(T, who = BOB), key(T, enter = false),
            key(T + PlaceAlertRules.CROSSING_EVENT_MATCH_MS + 1), key(T - PlaceAlertRules.CROSSING_EVENT_MATCH_MS - 1),
        )) assertEquals("$other", 2, shown(mine, row("n-1", other)).size)
        assertEquals("at the window's edge", 1, shown(mine, row("n-1", key(T + PlaceAlertRules.CROSSING_EVENT_MATCH_MS))).size)
    }

    @Test
    fun `someone who left and came back within the window arrived twice`() {
        assertEquals(3, shown(row("n-3", key(T + 2 * MINUTE)), row("n-2", key(T + MINUTE, enter = false)), row("n-1", key(T))).size)
        assertEquals(
            "each goes with its own", 2,
            shown(own(key(T + 2 * MINUTE)), own(key(T)), row("n-2", key(T + 2 * MINUTE - 5_000)), row("n-1", key(T - 5_000))).size,
        )
    }

    @Test
    fun `a row that doesn't say everything pairs with nothing`() {
        assertEquals(3, shown(own(key(T)), row("n-1"), row("n-2")).size)
        assertNull(CrossingKey.of(HOME, ALICE, null, T))
        assertNull(CrossingKey.of(HOME, ALICE, true, null))
        assertNull(CrossingKey.of("home", ALICE, true, T))
        assertEquals(key(T), CrossingKey.of(HOME.uppercase(), "{$ALICE}", true, T))
    }

    @Test
    fun `a visit's one row stands for the arrival and the departure`() {
        val visit = own(key(T), key(T + 20 * MINUTE, enter = false))
        assertEquals(listOf(visit.id), shown(row("n-2", key(T + 20 * MINUTE, enter = false)), visit, row("n-1", key(T))))
    }

    @Test
    fun `a pair is unread by this phone's row, and server rows alone while any is`() {
        assertFalse(CrossingRows.shown(listOf(own(key(T)), row("n-1", key(T), read = true))).single().row.isRead)
        assertTrue(CrossingRows.shown(listOf(own(key(T), read = true), row("n-1", key(T)))).single().row.isRead)
        assertFalse(CrossingRows.shown(listOf(row("n-2", key(T), read = true), row("n-1", key(T)))).single().row.isRead)
    }

    @Test
    fun `a dismissed crossing stays away whichever row was dismissed`() {
        assertEquals(emptyList<String>(), shown(own(key(T), dismissed = true), row("n-1", key(T))))
        assertEquals(emptyList<String>(), shown(own(key(T)), row("n-1", key(T), dismissed = true)))
        assertEquals("another one doesn't", 1, shown(own(key(T), dismissed = true), row("n-1", key(T + 60 * MINUTE))).size)
    }

    @Test
    fun `what a row keeps reads back`() {
        val keys = listOf(key(T), key(T + 1, enter = false))
        assertEquals(keys, CrossingKey.read(CrossingKey.write(keys)))
        assertNull(CrossingKey.write(emptyList()))
        assertEquals(emptyList<CrossingKey>(), CrossingKey.read("nonsense"))
    }
}
