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

import com.pingolin.track.domain.avatars.AvatarShares.Due
import com.pingolin.track.domain.avatars.AvatarShares.Held
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The share check's decision: given what this phone seals under in each circle, whether it is behind there, and
 * what the server holds, which circles this account's picture is wrapped for. Never from behind, and each circle
 * and version once.
 */
class AvatarSharesTest {

    private val picture = "e9f8d7c6-b5a4-4938-a271-605f4e3d2c1b"
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"
    private val c = "cccccccc-0000-4000-8000-000000000003"

    private fun due(
        vararg circles: Held,
        shared: Map<String, Int> = emptyMap(),
        tried: Set<String> = emptySet(),
        avatarId: String = picture,
    ) = AvatarShares.due(avatarId, circles.toList(), shared, tried)

    private fun held(circleId: String, version: Int?, behind: Boolean = false) = Held(circleId, version, behind)

    @Test
    fun `a circle the server holds no wrap for, under the version in use`() {
        assertEquals(listOf(Due(a, 3)), due(held(a, 3)))
    }

    @Test
    fun `one wrapped under an older version, after a rotation - not one under this version or a newer`() {
        assertEquals(
            listOf(Due(a, 4)),
            due(held(a, 4), held(b, 2), held(c, 5), shared = mapOf(a to 3, b to 2, c to 6)),
        )
    }

    @Test
    fun `behind, nothing - whatever the server holds, and with no key in use`() {
        assertEquals(emptyList<Due>(), due(held(a, 3, behind = true), held(b, null), held(c, null, behind = true)))
        assertEquals(emptyList<Due>(), due(held(a, 3, behind = true), shared = mapOf(a to 2)))
    }

    @Test
    fun `a version below 1 is no circle's`() {
        assertEquals(emptyList<Due>(), due(held(a, 0)))
    }

    @Test
    fun `each circle and version once - the next version again, and another picture too`() {
        val tried = setOf(AvatarShares.attempt(picture, a, 3))
        assertEquals(emptyList<Due>(), due(held(a, 3), tried = tried))
        assertEquals(listOf(Due(a, 4)), due(held(a, 4), tried = tried))
        assertEquals(listOf(Due(b, 3)), due(held(b, 3), tried = tried))
        assertEquals(listOf(Due(a, 3)), due(held(a, 3), tried = tried, avatarId = "another"))
        assertEquals(a, AvatarShares.circleOf(AvatarShares.attempt(picture, a, 3)))
    }

    @Test
    fun `by circle id, whatever order they are held in, and none of none`() {
        assertEquals(listOf(a, b, c), due(held(c, 1), held(a, 1), held(b, 1)).map { it.circleId })
        assertEquals(emptyList<Due>(), due())
    }

    @Test
    fun `an account in more than fifty circles - the save takes the first fifty by id, the rest are left due`() {
        fun id(i: Int) = "%08d-0000-4000-8000-000000000000".format(i)
        val circles = (1..120).shuffled(java.util.Random(3)).map { held(id(it), 2) }

        val first = AvatarShares.due(picture, circles, emptyMap(), emptySet())
        assertEquals(50, AvatarShares.MAX_IN_SAVE)
        val inSave = first.take(AvatarShares.MAX_IN_SAVE)
        assertEquals((1..50).map { id(it) }, inSave.map { it.circleId })

        val rest = AvatarShares.due(picture, circles, inSave.associate { it.circleId to it.version }, emptySet())
        assertEquals((51..120).map { id(it) }, rest.map { it.circleId })
    }
}
