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
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pingolin.track.domain.repository.GeocodingRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Both lists of well-known places (6 and 20 MB), downloaded after a search that found nothing: the place may be one of
 * them, and the next search then finds it. On an unmetered network only: now when the phone is on one, else when it
 * next is, whether the app is open or not.
 */
@HiltWorker
class LandmarkListsWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val geocodingRepository: GeocodingRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Public files: nothing of the session is read, so a store that can't be opened doesn't hold this back.
        return if (geocodingRepository.downloadLandmarkLists()) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK_NAME = "landmark_lists"

        /** Both lists, on an unmetered network. KEEP: lists already asked for, or downloading, are the ones. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<LandmarkListsWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** At a sign-out: no download waits for the next account on the previous one's miss. */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
