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

package com.pingolin.track.worker

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.domain.repository.BoundaryRepository
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.storeRefusal
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * The silent `places_check` wake: a place this account can see was edited. Read the places again at once, the same
 * reload the tracking service makes every 15 minutes, which finds a place that moved and watches it at its new spot.
 * The wake carries no ids, and nothing is shown for it.
 */
@HiltWorker
class PlacesCheckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val sessionManager: SessionManager,
    private val boundaryRepository: BoundaryRepository,
    private val circleDao: CircleDao,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A session store that can't be opened now: look again with WorkManager's
        // backoff, never a failure that loses what was asked.
        if (sessionManager.storeRefusal() != null) return Result.retry()
        if (!sessionManager.isLoggedIn()) return Result.success()
        val circles = runCatching { circleDao.getAll().map { it.id } }.getOrDefault(emptyList())
        boundaryRepository.loadBoundariesForAllCircles(circles)
            // The next wake or the next reload looks again; a quiet read is never retried on its own.
            .onFailure { Log.w(TAG, "places_check: reload failed: ${it.javaClass.simpleName}") }
        return Result.success()
    }

    companion object {
        private const val TAG = "PlacesCheckWorker"
        private const val WORK_NAME = "places_check"

        /** Look now; a wake that arrives while one runs is taken by a fresh run after it. */
        fun runNow(context: Context) {
            val builder = OneTimeWorkRequestBuilder<PlacesCheckWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build())
        }
    }
}
