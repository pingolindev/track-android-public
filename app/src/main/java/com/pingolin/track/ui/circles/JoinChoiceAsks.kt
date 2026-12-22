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
import com.pingolin.track.domain.repository.CircleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The once-only "Choose who sees your location" after a minor's own join: asked as soon as the circle's
 * members can be named, in the same app session as the join, about the named members who don't see the
 * minor yet. Never about someone unnamed, and never again: dismissed or answered, the switch on each
 * member's row is the way from then on. A join whose names never open in this session asks nothing.
 */
@Singleton
class JoinChoiceAsks internal constructor(
    /** A circle's stored members, as they change. */
    private val members: (String) -> Flow<List<CircleMemberEntity>>,
    /** The minor's choice about one member: true shares. */
    private val choice: suspend (circleId: String, userId: String, shared: Boolean) -> Result<Boolean>,
    private val scope: CoroutineScope,
    /** The circle's name as this phone opened it, or null: for a join whose invitation didn't name it. */
    private val circleName: suspend (String) -> String? = { null },
) {
    @Inject
    constructor(circleRepository: CircleRepository) : this(
        { circleRepository.observeMembers(it) },
        { circleId, userId, shared -> circleRepository.setLocationChoice(circleId, userId, shared) },
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        { circleId ->
            circleRepository.getCircle(circleId)?.name
                ?.takeUnless { com.pingolin.track.domain.repository.LockedCircle.isPlaceholder(it) || it.isBlank() }
        },
    )

    /** One sheet's worth: whose join, the circle, its name as the join knew it, and whom it asks about. */
    data class Ask(val accountId: String?, val circleId: String, val circleName: String?, val members: List<CircleMemberEntity>)

    private val _ask = MutableStateFlow<Ask?>(null)

    /** The sheet owed now, for the screen in front to show once ([shown]). */
    val ask: StateFlow<Ask?> = _ask.asStateFlow()

    /** The joins still waiting for names, by circle. */
    private val waiting = mutableMapOf<String, Job>()

    /**
     * A minor's own accept of [circleId] went through, [selfUserId] signed in: the sheet is asked once its members
     * who don't see the minor can be named. A join already waiting for names isn't asked twice.
     */
    fun joined(circleId: String, circleName: String?, selfUserId: String?) {
        synchronized(waiting) {
            if (circleId in waiting) return
            val job = scope.launch {
                val named = members(circleId).first { roster -> askAbout(roster, selfUserId).isNotEmpty() }
                // Named by now as its members are: the circle opened here.
                val name = circleName ?: runCatching { circleName(circleId) }.getOrNull()
                _ask.value = Ask(selfUserId, circleId, name, askAbout(named, selfUserId))
            }
            waiting[circleId] = job
            // Asked, or let go: a later join of the same circle (after leaving it) asks again.
            job.invokeOnCompletion { synchronized(waiting) { if (waiting[circleId] === job) waiting.remove(circleId) } }
        }
    }

    /** The sheet for [ask] showed: it doesn't come back. */
    fun shown(ask: Ask) {
        _ask.compareAndSet(ask, null)
    }

    /** The minor's choice about [userId] in [circleId]. */
    suspend fun choose(circleId: String, userId: String, shared: Boolean): Result<Boolean> = choice(circleId, userId, shared)

    companion object {
        /** Whom the sheet asks about: [roster]'s members [selfUserId] hides from, named with the circle's key. */
        fun askAbout(roster: List<CircleMemberEntity>, selfUserId: String?): List<CircleMemberEntity> =
            ChooseWhoSeesSheet.askAbout(roster, selfUserId).filter { it.nameOpened }
    }
}
