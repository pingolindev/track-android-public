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

package com.pingolin.track.service

/**
 * The one rule for re-sending a held position as current: what a check-in claims ("here now").
 *
 * The service's check-in and the heartbeat job both ask it. With a rule each they would
 * disagree: the service lets the timestamp go stale once its fix is older than max(2 polls, 10
 * minutes), while a heartbeat re-sending the last known position however old it is would let a
 * phone that can't get a fix go silent for up to an hour, then claim an old position anyway.
 *
 * The rule:
 *  - While the motion sensors have watched since the fix and recorded no movement, the phone is still
 *    where the fix put it: the fix may be re-sent for up to [MOTIONLESS_MAX_AGE_MS].
 *  - Otherwise (it moved, or nothing was watching): only within max(2 polls, 10 minutes).
 */
object StillResend {
    /** How long a held position is re-sent while no motion has been recorded since it: 12 hours. */
    const val MOTIONLESS_MAX_AGE_MS = 12 * 60 * 60_000L

    /**
     * Whether a position [fixAgeMs] old may go out as current. [movedSinceFix]: the motion sensors'
     * answer for the time of the fix ([com.pingolin.track.util.MotionDetectionManager.movedSince]),
     * null when they couldn't say.
     */
    fun mayResend(fixAgeMs: Long, movedSinceFix: Boolean?, pollIntervalMs: Long): Boolean = when {
        fixAgeMs < 0 -> false
        movedSinceFix == false -> fixAgeMs <= MOTIONLESS_MAX_AGE_MS
        // The service's own window, max(2 polls, 10 minutes).
        else -> !LocationTrackingService.stillRefreshCacheTooOld(fixAgeMs, pollIntervalMs)
    }
}
