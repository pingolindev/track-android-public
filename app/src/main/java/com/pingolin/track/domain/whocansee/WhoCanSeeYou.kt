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
import com.pingolin.track.data.local.entity.isSharingPausedAt
import com.pingolin.track.data.local.entity.sendsBubble
import com.pingolin.track.domain.privacyzones.PrivacyZone
import com.pingolin.track.domain.repository.bubbleMiles
import com.pingolin.track.util.AccountIds

/**
 * One circle as the sign shows it: who in it can see this account's location, and what they see.
 * iOS applies the same rule.
 */
data class SignCircle(
    val circleId: String,
    val name: String,
    /** Canonical ids of the members other than this account whom the server lets see realtime locations here. */
    val viewerIds: List<String>,
    /** Their names, as kept for the members, in the same order. */
    val viewerNames: List<String>,
    /** Paused right now, or real-time switched off: nothing new goes to this circle. */
    val paused: Boolean,
    /** The bubble's radius in miles while positions go as a bubble; null when they go exact. */
    val approximateMiles: Int?,
    /** History is shared here and at least one viewer may see history. */
    val historyVisible: Boolean,
    /** "Allow alerts on me" is on. Who set alerts, and for which places, isn't known here: those stay private. */
    val alertsAllowed: Boolean,
)

/** What the sign says, in the order [WhoCanSeeYou.state] decides it. */
sealed interface SignState {
    /** No circle has anyone else who can see this account's location. */
    data object OnlyYou : SignState

    /** The phone can't send now: no usable location, or no way for the server to take one. */
    data object NotSending : SignState

    /** Every circle with someone who can see this account is paused, or has real-time off. */
    data object Paused : SignState

    /** [count] people get this account's location now. [zoneName] is set while it goes as a privacy zone's center ("" for an unnamed zone). */
    data class Sharing(val count: Int, val zoneName: String?) : SignState

    /**
     * As [Sharing], but only while Track runs: precise location without "Allow all the time", so once Android
     * stops Track nothing starts it again until it is opened.
     */
    data class Limited(val count: Int, val zoneName: String?) : SignState
}

object WhoCanSeeYou {

    /**
     * The circles that have someone else who can see this account, in [circles]' order. A member counts when it
     * isn't [selfUserId] in any spelling, the server lets it see realtime locations (`canSeeRealtime`), and this
     * account, a minor, hasn't kept its location from them (`your_location_hidden`). With
     * no privacy row for a circle, the server's defaults hold: exact, sharing, history off,
     * alerts allowed.
     */
    fun circles(
        selfUserId: String?,
        circles: List<CircleEntity>,
        members: List<CircleMemberEntity>,
        settings: List<PrivacySettingEntity>,
        now: Long,
    ): List<SignCircle> {
        val self = AccountIds.canonical(selfUserId)
        val settingFor = settings.associateBy { it.circleId }
        val membersOf = members.groupBy { it.circleId }
        return circles.mapNotNull { circle ->
            val viewers = membersOf[circle.id].orEmpty().mapNotNull { member ->
                val id = AccountIds.canonical(member.userId)
                if (id == null || id == self || !member.canSeeRealtime || member.yourLocationHidden) null else id to member
            }.distinctBy { it.first }
            if (viewers.isEmpty()) return@mapNotNull null
            val setting = settingFor[circle.id]
            SignCircle(
                circleId = circle.id,
                name = circle.name,
                viewerIds = viewers.map { it.first },
                viewerNames = viewers.map { it.second.displayName },
                paused = setting != null && (setting.isSharingPausedAt(now) || !setting.shareRealtime),
                approximateMiles = setting?.takeIf { it.sendsBubble() }?.bubbleMiles(),
                historyVisible = setting?.shareHistory == true && viewers.any { it.second.canSeeHistory },
                alertsAllowed = setting?.allowAlertsOnMe != false,
            )
        }
    }

    /**
     * The sign's state: nobody else ([SignState.OnlyYou]) first, then a phone that can't send, then a pause in
     * every circle, else how many distinct people get this account's location, and the zone it goes as:
     * [SignState.Limited] when Track can't start again by itself ([canRestart] false: no "Allow all the time").
     */
    fun state(circles: List<SignCircle>, canSend: Boolean, canRestart: Boolean, liveZone: PrivacyZone?): SignState {
        if (circles.isEmpty()) return SignState.OnlyYou
        if (!canSend) return SignState.NotSending
        if (circles.all { it.paused }) return SignState.Paused
        val count = circles.filterNot { it.paused }.flatMap { it.viewerIds }.toSet().size
        return if (canRestart) SignState.Sharing(count, liveZone?.name) else SignState.Limited(count, liveZone?.name)
    }
}
