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

import android.util.Log
import com.pingolin.track.R
import com.pingolin.track.data.local.dao.NotificationDao
import com.pingolin.track.data.local.dao.PendingCrossingDao
import com.pingolin.track.data.local.dao.PlaceAlertDao
import com.pingolin.track.data.local.entity.NotificationEntity
import com.pingolin.track.data.local.entity.PlaceEntity
import com.pingolin.track.util.AlertHandler
import com.pingolin.track.util.Words
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import uniffi.pingolin_mobile.BoundaryChecker
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What this phone does when it finds that a place moved, whoever moved it: forget who was inside it, forget its own
 * standing there and the crossings of the old ring still waiting to be reported, and tell the person when their own
 * alert follows a place somebody else moved.
 */
@Singleton
class PlaceMoves @Inject constructor(
    // Lazy: AlertHandler and the evaluator reach LocationRepository, which PlaceRepository (our caller) already holds.
    private val evaluator: dagger.Lazy<PlaceAlertEvaluator>,
    private val alertHandler: dagger.Lazy<AlertHandler>,
    private val boundaryChecker: BoundaryChecker,
    private val pendingCrossingDao: PendingCrossingDao,
    private val placeAlertDao: PlaceAlertDao,
    private val notificationDao: NotificationDao,
    private val words: Words,
) {
    /** When this process noticed each place's last move: until then the old ring was still being watched. */
    private val noticedAt = ConcurrentHashMap<String, Long>()

    /**
     * Run [write], which stores [moved] with their new centres, so that no evaluation sees a new centre with an old
     * standing or the other way round. [moved] carry their new [PlaceEntity.movedAt].
     */
    suspend fun store(moved: List<PlaceEntity>, now: Long, write: suspend () -> Unit) {
        if (moved.isEmpty()) return write()
        // Whole, once begun: the next read sees the new centre and would find nothing left to do.
        withContext(NonCancellable) { storeMoved(moved, now, write) }
    }

    private suspend fun storeMoved(moved: List<PlaceEntity>, now: Long, write: suspend () -> Unit) {
        evaluator.get().forgetting(moved.map { it.id }, write)
        for (place in moved) {
            noticedAt[place.id] = now
            // The place stops being watched here, and the next load watches it afresh: its first fix is no crossing.
            runCatching { boundaryChecker.removeBoundary(place.id) }
                .onFailure { Log.w(TAG, "Moved place's boundary not removed: ${it.javaClass.simpleName}") }
            runCatching { pendingCrossingDao.deleteByPlace(place.id) }
                .onFailure { Log.w(TAG, "Moved place's waiting crossings not dropped: ${it.javaClass.simpleName}") }
            runCatching { tellWatcher(place, now) }
                .onFailure { Log.w(TAG, "Moved place's notice not shown: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Run [delete] for places no longer listed, with everyone's standing there and what waited to be reported: one
     * that comes back may be elsewhere. (A place listed but not readable just now keeps its row, and is compared.)
     */
    suspend fun <T> drop(placeIds: List<String>, delete: suspend () -> T): T {
        val now = System.currentTimeMillis()
        for (id in placeIds) {
            noticedAt[id] = now
            runCatching { pendingCrossingDao.deleteByPlace(id) }
                .onFailure { Log.w(TAG, "Gone place's waiting crossings not dropped: ${it.javaClass.simpleName}") }
        }
        return evaluator.get().forgetting(placeIds, delete)
    }

    /** Whether a crossing of [place] at [occurredAt] was one of a ring it has moved away from. */
    fun wasOfOldRing(place: PlaceEntity, occurredAt: Long, now: Long = System.currentTimeMillis()): Boolean =
        listOfNotNull(noticedAt[place.id], place.movedAt).any { at -> PlaceMoveRule.unlessAhead(at, now)?.let { occurredAt <= it } == true }

    /** Once per move: whoever moved it knows, and with no alert of this account's own there is nothing to say. */
    private suspend fun tellWatcher(place: PlaceEntity, now: Long) {
        if (place.isOwner || placeAlertDao.getActiveByPlace(place.id).none { PlaceAlertRules.isAlertLiveAt(it, now) }) return
        val title = words.get(R.string.notif_place_moved_title)
        val body = words.get(R.string.notif_place_moved_body, place.name)
        // "local-": the server has no row for it (NotificationRepository.LOCAL_ID_PREFIX).
        val id = "local-place-moved:${place.id}:${place.movedAt}"
        notificationDao.insert(
            NotificationEntity(
                id = id,
                circleId = null,
                notificationType = AlertHandler.TYPE_PLACE_MOVED,
                title = title,
                body = body,
                metadata = null,
                isRead = false,
                createdDayBucket = (now / 86_400_000L).toInt(),
                createdAt = now,
            )
        )
        alertHandler.get().handleAlert(
            AlertHandler.TYPE_PLACE_MOVED,
            mapOf(
                "alert_id" to id,
                "place_name" to place.name,
                "circle_id" to place.wrapViaCircle.orEmpty(),
            ),
        )
    }

    private companion object {
        const val TAG = "PlaceMoves"
    }
}
