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

package com.pingolin.track.domain.sounds

import android.util.Log

/**
 * Drops the sound choices for circles and people the account no longer sees, after
 * a whole circle list (CircleRepository: only a list the server gave whole says a circle is gone). Nothing is dropped
 * after a failed or partial refresh, and never throws into the refresh.
 */
object SoundSettingsPrune {

    private const val TAG = "SoundSettingsPrune"

    /**
     * [circleIds]: every circle of the whole list. People are dropped only when each of those circles has its members
     * on this phone ([membersOf]): a circle whose members aren't here yet says nothing about who is gone.
     */
    suspend fun afterWholeList(store: SoundSettingsStore, circleIds: Set<String>, membersOf: suspend (String) -> List<String>) {
        try {
            // Nothing picked: nothing to drop, and no roster read.
            store.read() ?: return
            val people = HashSet<String>()
            var everyRoster = true
            for (circle in circleIds) {
                val members = membersOf(circle)
                if (members.isEmpty()) everyRoster = false
                people += members
            }
            store.keepOnly(circleIds, if (everyRoster) people else null)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Not pruned: ${e.javaClass.simpleName}")
        }
    }
}
