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

package com.pingolin.track.ui.circles

import com.pingolin.track.data.local.entity.CircleMemberEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The sheet after a minor's own join: asked as soon as the members
 * can be named, about the named ones who don't see the minor yet, once; never about someone unnamed.
 */
class JoinChoiceAsksTest {

    private val circle = "c0ffee00-0000-4000-8000-0000000000c1"
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val mum = "bbbbbbbb-0000-4000-8000-000000000002"
    private val dad = "cccccccc-0000-4000-8000-000000000003"
    private val roster = MutableStateFlow<List<CircleMemberEntity>>(emptyList())
    private val chosen = mutableListOf<Triple<String, String, Boolean>>()

    private fun member(userId: String, named: Boolean, hidden: Boolean) = CircleMemberEntity(
        circleId = circle, userId = userId, displayName = if (named) userId.take(3) else "Member", role = "member",
        joinedAt = 0, nameOpened = named, yourLocationHidden = hidden,
    )

    private fun TestScope.asks() = JoinChoiceAsks(
        members = { roster },
        choice = { c, u, s -> chosen += Triple(c, u, s); Result.success(s) },
        scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        circleName = { "Opened name" },
    )

    @Test
    fun `a join whose invitation didn't name the circle takes the name the phone opened`() = runTest {
        val asks = asks()
        roster.value = listOf(member(dad, named = true, hidden = true))
        asks.joined(circle, null, me)
        runCurrent()
        assertEquals("Opened name", asks.ask.value!!.circleName)
    }

    @Test
    fun `asked once the members can be named, about the named ones who don't see the minor yet`() = runTest {
        val asks = asks()
        asks.joined(circle, "Family", me)
        runCurrent()
        assertNull("nothing read yet", asks.ask.value)

        // The circle's key isn't here yet: nobody can be named, nobody is asked about.
        roster.value = listOf(member(me, named = true, hidden = false), member(mum, named = false, hidden = true))
        runCurrent()
        assertNull(asks.ask.value)

        // Named now: the inviter (shared) isn't asked about, nor the one still unnamed.
        roster.value = listOf(
            member(me, named = true, hidden = false),
            member(mum, named = true, hidden = false),
            member(dad, named = true, hidden = true),
            member("dddddddd-0000-4000-8000-000000000004", named = false, hidden = true),
        )
        runCurrent()
        val ask = asks.ask.value!!
        assertEquals(me, ask.accountId)
        assertEquals("Family", ask.circleName)
        assertEquals(listOf(dad), ask.members.map { it.userId })

        // Shown: it doesn't come back, whatever the roster does next.
        asks.shown(ask)
        roster.value = roster.value + member("eeeeeeee-0000-4000-8000-000000000005", named = true, hidden = true)
        runCurrent()
        assertNull(asks.ask.value)
    }

    @Test
    fun `each tap goes to the server as the minor's choice`() = runTest {
        val asks = asks()
        asks.choose(circle, dad, true)
        asks.choose(circle, mum, false)
        assertEquals(listOf(Triple(circle, dad, true), Triple(circle, mum, false)), chosen)
    }

    @Test
    fun `a rejoin after leaving asks again`() = runTest {
        val asks = asks()
        roster.value = listOf(member(dad, named = true, hidden = true))
        asks.joined(circle, "Family", me)
        runCurrent()
        asks.shown(asks.ask.value!!)
        asks.joined(circle, "Family", me)
        runCurrent()
        assertEquals(listOf(dad), asks.ask.value!!.members.map { it.userId })
    }
}
