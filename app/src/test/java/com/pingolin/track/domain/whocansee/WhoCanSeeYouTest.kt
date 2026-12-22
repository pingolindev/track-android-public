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

package com.pingolin.track.domain.whocansee

import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.data.local.entity.PrivacySettingEntity
import com.pingolin.track.domain.privacyzones.PrivacyZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sign's rule: who counts, and the five states. */
class WhoCanSeeYouTest {

    private val now = 1_800_000_000_000L
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val mum = "bbbbbbbb-0000-4000-8000-000000000002"
    private val dad = "cccccccc-0000-4000-8000-000000000003"
    private val alex = "dddddddd-0000-4000-8000-000000000004"

    private fun circle(id: String, name: String = id) = CircleEntity(id = id, name = name, encryptedKey = null, createdAt = 0, updatedAt = 0)

    private fun member(circleId: String, userId: String, name: String, realtime: Boolean = true, history: Boolean = true) =
        CircleMemberEntity(circleId = circleId, userId = userId, displayName = name, role = "member",
            canSeeRealtime = realtime, canSeeHistory = history, joinedAt = 0)

    private fun setting(circleId: String, mode: String = PrivacySettingEntity.MODE_EXACT, pausedUntil: Long? = null,
                        realtime: Boolean = true, history: Boolean = true, alerts: Boolean? = null, miles: Int? = null,
                        modeBeforePause: String? = null) =
        PrivacySettingEntity(circleId = circleId, shareRealtime = realtime, shareHistory = history, allowAlertsOnMe = alerts,
            sharingMode = mode, approximateRadiusMiles = miles, pausedUntil = pausedUntil, modeBeforePause = modeBeforePause, updatedAt = 0)

    private val family = circle("family", "Family")
    private val club = circle("club", "Climbing club")

    private fun circles(members: List<CircleMemberEntity>, settings: List<PrivacySettingEntity> = emptyList(), list: List<CircleEntity> = listOf(family, club)) =
        WhoCanSeeYou.circles(me, list, members, settings, now)

    @Test
    fun `this account is never a viewer, in any spelling`() {
        val out = circles(listOf(member("family", me, "Me"), member("family", me.uppercase(), "Me"), member("family", "{$me}", "Me"),
            member("family", mum, "Mum")))
        assertEquals(listOf("family"), out.map { it.circleId })
        assertEquals(listOf(mum), out.single().viewerIds)
        assertEquals(listOf("Mum"), out.single().viewerNames)
    }

    @Test
    fun `someone in two circles counts once, and a circle with only this account isn't listed`() {
        val out = circles(listOf(member("family", mum, "Mum"), member("family", dad, "Dad"), member("club", mum, "Mum"), member("club", me, "Me")))
        assertEquals(SignState.Sharing(count = 2, zoneName = null), WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = null))
        val alone = circles(listOf(member("family", me, "Me")))
        assertTrue(alone.isEmpty())
        assertEquals(SignState.OnlyYou, WhoCanSeeYou.state(alone, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `a member this minor hasn't shared their location with doesn't count`() {
        // `your_location_hidden` keeps that member off the sign.
        val out = circles(listOf(member("family", mum, "Mum").copy(yourLocationHidden = true), member("family", dad, "Dad")))
        assertEquals(listOf(dad), out.single().viewerIds)
        assertEquals(listOf("Dad"), out.single().viewerNames)
        assertEquals(SignState.Sharing(count = 1, zoneName = null), WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `a circle where every other member is hidden from reads as nobody`() {
        val out = circles(listOf(
            member("family", mum, "Mum").copy(yourLocationHidden = true),
            member("family", dad, "Dad").copy(yourLocationHidden = true),
            member("family", me, "Me"),
        ))
        assertTrue(out.isEmpty())
        assertEquals(SignState.OnlyYou, WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `a member hidden from this account still sees it unless this account hides from them`() {
        // `location_hidden_from_you` is about their location: it says nothing of who sees this account's.
        val out = circles(listOf(member("family", mum, "Mum").copy(locationHiddenFromYou = true)))
        assertEquals(listOf(mum), out.single().viewerIds)
    }

    @Test
    fun `a member the server keeps from realtime doesn't count`() {
        val out = circles(listOf(member("family", mum, "Mum", realtime = false), member("family", dad, "Dad")))
        assertEquals(listOf(dad), out.single().viewerIds)
        val none = circles(listOf(member("family", mum, "Mum", realtime = false)))
        assertEquals(SignState.OnlyYou, WhoCanSeeYou.state(none, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `a pause and real-time off both pause a circle, a passed deadline doesn't`() {
        val members = listOf(member("family", mum, "Mum"), member("club", alex, "Alex"))
        val paused = circles(members, listOf(setting("family", mode = PrivacySettingEntity.MODE_PAUSED), setting("club", realtime = false)))
        assertTrue(paused.all { it.paused })
        assertEquals(SignState.Paused, WhoCanSeeYou.state(paused, canSend = true, canRestart = true, liveZone = null))

        val timed = circles(members, listOf(setting("family", mode = PrivacySettingEntity.MODE_PAUSED, pausedUntil = now + 60_000)))
        assertTrue(timed.first { it.circleId == "family" }.paused)
        assertEquals(SignState.Sharing(1, null), WhoCanSeeYou.state(timed, canSend = true, canRestart = true, liveZone = null))

        val ended = circles(members, listOf(setting("family", mode = PrivacySettingEntity.MODE_PAUSED, pausedUntil = now - 1)))
        assertFalse(ended.first { it.circleId == "family" }.paused)
        assertEquals(SignState.Sharing(2, null), WhoCanSeeYou.state(ended, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `nobody beats a phone that can't send, which beats a pause`() {
        assertEquals(SignState.OnlyYou, WhoCanSeeYou.state(emptyList(), canSend = false, canRestart = true, liveZone = null))
        val paused = circles(listOf(member("family", mum, "Mum")), listOf(setting("family", mode = PrivacySettingEntity.MODE_PAUSED)))
        assertEquals(SignState.NotSending, WhoCanSeeYou.state(paused, canSend = false, canRestart = true, liveZone = null))
    }

    @Test
    fun `a privacy zone gives the zone state with its name, unnamed as empty`() {
        val out = circles(listOf(member("family", mum, "Mum")))
        val home = PrivacyZone(id = "0f1e2d3c-0000-4000-8000-000000000001", name = "Home", lat = 52.5, lng = 13.4, radiusM = 500)
        assertEquals(SignState.Sharing(1, "Home"), WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = home))
        assertEquals(SignState.Sharing(1, ""), WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = home.copy(name = "")))
    }

    @Test
    fun `the bubble's miles are the send path's, 1 by default and held to 1-25`() {
        val members = listOf(member("family", mum, "Mum"), member("club", alex, "Alex"))
        val out = circles(members, listOf(setting("family", mode = PrivacySettingEntity.MODE_APPROXIMATE), setting("club", mode = PrivacySettingEntity.MODE_APPROXIMATE, miles = 99)))
        assertEquals(1, out.first { it.circleId == "family" }.approximateMiles)
        assertEquals(25, out.first { it.circleId == "club" }.approximateMiles)
        val exact = circles(members, listOf(setting("family"), setting("club", mode = PrivacySettingEntity.MODE_APPROXIMATE, miles = 0)))
        assertNull(exact.first { it.circleId == "family" }.approximateMiles)
        assertEquals(1, exact.first { it.circleId == "club" }.approximateMiles)
    }

    @Test
    fun `history shows only when shared and someone may see history, alerts follow the switch`() {
        val noHistoryViewers = circles(listOf(member("family", mum, "Mum", history = false)))
        assertFalse(noHistoryViewers.single().historyVisible)
        val off = circles(listOf(member("family", mum, "Mum")), listOf(setting("family", history = false, alerts = false)))
        assertFalse(off.single().historyVisible)
        assertFalse(off.single().alertsAllowed)
        val defaults = circles(listOf(member("family", mum, "Mum")))
        assertFalse("no setting row: the server's defaults, history off", defaults.single().historyVisible)
        val on = circles(listOf(member("family", mum, "Mum")), listOf(setting("family", history = true)))
        assertTrue(on.single().historyVisible)
        assertTrue(defaults.single().alertsAllowed)
        assertFalse(defaults.single().paused)
        assertNull(defaults.single().approximateMiles)
    }

    @Test
    fun `circles keep the app's order`() {
        val out = circles(listOf(member("club", alex, "Alex"), member("family", mum, "Mum")), list = listOf(club, family))
        assertEquals(listOf("club", "family"), out.map { it.circleId })
    }

    // ===== "only while Track runs" =====

    @Test
    fun `precise location without all the time gives the limited state, with the same count`() {
        val members = listOf(member("family", mum, "Mum"), member("club", alex, "Alex"))
        val out = circles(members)
        assertEquals(SignState.Limited(count = 2, zoneName = null), WhoCanSeeYou.state(out, canSend = true, canRestart = false, liveZone = null))
        assertEquals(SignState.Sharing(count = 2, zoneName = null), WhoCanSeeYou.state(out, canSend = true, canRestart = true, liveZone = null))
    }

    @Test
    fun `nobody, not sending and a pause all beat the limited state`() {
        assertEquals(SignState.OnlyYou, WhoCanSeeYou.state(emptyList(), canSend = true, canRestart = false, liveZone = null))
        val members = listOf(member("family", mum, "Mum"))
        assertEquals(SignState.NotSending, WhoCanSeeYou.state(circles(members), canSend = false, canRestart = false, liveZone = null))
        val paused = circles(members, listOf(setting("family", mode = PrivacySettingEntity.MODE_PAUSED)))
        assertEquals(SignState.Paused, WhoCanSeeYou.state(paused, canSend = true, canRestart = false, liveZone = null))
    }

    @Test
    fun `a privacy zone keeps its name in the limited state`() {
        val out = circles(listOf(member("family", mum, "Mum")))
        val home = PrivacyZone(id = "0f1e2d3c-0000-4000-8000-000000000001", name = "Home", lat = 52.5, lng = 13.4, radiusM = 500)
        assertEquals(SignState.Limited(1, "Home"), WhoCanSeeYou.state(out, canSend = true, canRestart = false, liveZone = home))
        assertEquals(SignState.Limited(1, ""), WhoCanSeeYou.state(out, canSend = true, canRestart = false, liveZone = home.copy(name = "")))
    }
}
