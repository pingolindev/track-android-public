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

package com.pingolin.track.service

import com.pingolin.track.service.LocationTrackingService.Companion.askedCheckInMayForce
import com.pingolin.track.service.LocationTrackingService.Companion.checkInAllowed
import com.pingolin.track.service.LocationTrackingService.Companion.preciseFixSpacingMs
import com.pingolin.track.util.MonitoringManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A still phone's rules: one rule for re-sending a held position, GPS
 * retries that back off, one decision at a time, a battery step that checks in, and a wake that checks in.
 */
class StationaryRulesTest {

    private val minute = 60_000L

    // ===== one rule for re-sending a held position =====

    @Test
    fun `a held position is re-sent for 12 hours while no motion was recorded since it`() {
        val poll = 5 * minute
        assertTrue(StillResend.mayResend(fixAgeMs = 11 * 60 * minute, movedSinceFix = false, pollIntervalMs = poll))
        assertTrue(StillResend.mayResend(fixAgeMs = 12 * 60 * minute, movedSinceFix = false, pollIntervalMs = poll))
        assertFalse(StillResend.mayResend(fixAgeMs = 12 * 60 * minute + 1, movedSinceFix = false, pollIntervalMs = poll))
    }

    @Test
    fun `after motion, or with nobody watching, only within two polls or 10 minutes`() {
        val poll = 5 * minute
        for (moved in listOf(true, null)) {
            assertTrue("$moved", StillResend.mayResend(10 * minute, moved, poll))
            assertFalse("$moved", StillResend.mayResend(10 * minute + 1, moved, poll))
            // A slow Battery Saver poll widens it to two polls, as before.
            assertTrue("$moved", StillResend.mayResend(60 * minute, moved, 30 * minute))
            assertFalse("$moved", StillResend.mayResend(60 * minute + 1, moved, 30 * minute))
        }
        // No poll known (the heartbeat in a new process): the 10-minute floor.
        assertFalse(StillResend.mayResend(10 * minute + 1, null, 0L))
        assertFalse("a fix from the future", StillResend.mayResend(-1L, false, 5 * minute))
    }

    @Test
    fun `the service and the heartbeat both ask the one rule before a check-in`() {
        val service = source("service/LocationTrackingService.kt")
        val liveness = member(service, "private fun maybeSendLivenessCheckIn(")
        assertTrue(liveness.contains("motionDetectionManager.movedSince(evidenceElapsedMs)"))
        assertTrue(liveness.indexOf("StillResend.mayResend(cacheAgeMs, movedSince, currentPollIntervalMs)") in
            0 until liveness.indexOf("handleLocationUpdate(cached"))
        assertFalse("the old window alone is gone from here", liveness.contains("stillRefreshCacheTooOld("))

        val heartbeat = source("worker/LocationHeartbeatWorker.kt")
        val rule = heartbeat.indexOf("StillResend.mayResend(ageMs, movedSince, LocationTrackingService.publishedPollIntervalMs)")
        assertTrue(rule in 0 until heartbeat.indexOf("locationRepository.sendEnvelopeLivenessRefresh(targets, finalLocation, batteryLevel)"))
        assertTrue(heartbeat.contains("motionDetectionManager.movedSince(fixElapsedMs)"))
    }

    // ===== GPS retries back off while still =====

    @Test
    fun `fruitless precise fixes while still double the spacing up to an hour`() {
        val poll = 5 * minute
        val spacings = (0..6).map { preciseFixSpacingMs(poll, fruitless = it, still = true) / minute }
        assertEquals(listOf(5L, 10L, 20L, 40L, 60L, 60L, 60L), spacings)
        assertEquals("moving: every poll", poll, preciseFixSpacingMs(poll, fruitless = 4, still = false))
        assertEquals("a slower poll never shortens", 90 * minute, preciseFixSpacingMs(90 * minute, fruitless = 3, still = true))
        assertEquals(60 * minute, preciseFixSpacingMs(30 * minute, fruitless = 1, still = true))
    }

    @Test
    fun `a fruitless one-shot counts, and a fix or motion starts over`() {
        val service = source("service/LocationTrackingService.kt")
        val request = member(service, "private fun requestPreciseFix(")
        assertTrue(request.contains("preciseFixSpacingMs(currentPollIntervalMs, fruitlessPreciseFixes, motionState == MotionState.STILL)"))
        assertTrue(request.contains("fruitlessPreciseFixes++"))
        assertTrue(service.contains("maybeArmGeofence(location)\n            // A position: the GPS retries start over at one a poll (preciseFixSpacingMs).\n            fruitlessPreciseFixes = 0"))
        assertTrue(service.contains("if (newState == MotionState.MOVING) fruitlessPreciseFixes = 0"))
    }

    // ===== one decision at a time =====

    @Test
    fun `the send decision reads and moves the check-in clock under one lock`() {
        val handle = member(source("service/LocationTrackingService.kt"), "private fun handleLocationUpdate(")
        val lock = handle.indexOf("val decision = synchronized(sendDecisionLock) {")
        val after = handle.indexOf("if (decision == LocationSendDecision.NONE) return")
        assertTrue(lock in 0 until after)
        for (inside in listOf("tripStartSend = forceSendNextFix", "decideSendForFix(", "msSinceLastSend = now - lastSendTime", "lastSendTime = now", "livenessDue(now - lastSendTime")) {
            assertTrue(inside, handle.indexOf(inside) in lock until after)
        }
    }

    // ===== a battery step checks in, and the watchers wake after it lands =====

    @Test
    fun `the battery ladder`() {
        assertTrue("first report under 50", MonitoringManager.batteryStep(lastReported = null, level = 50, isCharging = false))
        assertFalse("above every threshold, nothing reported", MonitoringManager.batteryStep(null, 51, false))
        assertFalse("less than a step", MonitoringManager.batteryStep(50, 46, false))
        assertTrue("a whole step", MonitoringManager.batteryStep(50, 45, false))
        assertFalse("charging", MonitoringManager.batteryStep(50, 40, true))
        assertTrue("back above, after a report", MonitoringManager.batteryStep(20, 60, true))
    }

    @Test
    fun `the level is noted in the upload and the watchers are woken once it has landed`() {
        val service = source("service/LocationTrackingService.kt")
        assertTrue(service.contains("monitoringManager.noteBatteryLevel(batteryLevel, isCharging)"))
        assertFalse(service.contains("updateBatteryLevel("))
        assertTrue(member(service, "private fun onAnySendLanded(").contains("monitoringManager.wakeBatteryWatchersNow()"))
        // The receiver asks for one check-in at a step, once a level.
        assertTrue(service.contains("monitoringManager.batteryStepDue(percent, cachedIsCharging)"))
        assertTrue(service.contains("serviceScope.launch { maybeSendLivenessCheckIn(force = true) }"))
    }

    // ===== a wake checks in =====

    @Test
    fun `an asked-for check-in skips the cadence at most once a quarter hour`() {
        assertTrue(askedCheckInMayForce(nowElapsedMs = 1_000L, lastForcedElapsedMs = 0L))
        assertFalse(askedCheckInMayForce(nowElapsedMs = 15 * minute - 1, lastForcedElapsedMs = 1L))
        assertTrue(askedCheckInMayForce(nowElapsedMs = 15 * minute + 1, lastForcedElapsedMs = 1L))
    }

    // ===== a distance-only phone answers a wake with one check-in =====

    @Test
    fun `a distance-only phone checks in only to answer a wake`() {
        assertTrue(checkInAllowed(timeBasedEnabled = true, answersWake = false))
        assertTrue(checkInAllowed(timeBasedEnabled = true, answersWake = true))
        assertFalse("distance-only: no timed check-in", checkInAllowed(timeBasedEnabled = false, answersWake = false))
        assertTrue("distance-only: one in answer to a wake", checkInAllowed(timeBasedEnabled = false, answersWake = true))
    }

    @Test
    fun `only the wake's own check-in passes on a distance-only phone`() {
        val service = source("service/LocationTrackingService.kt")
        val liveness = member(service, "private fun maybeSendLivenessCheckIn(")
        assertTrue(liveness.contains("if (!checkInAllowed(sessionManager.isTimeBasedTrackingEnabled(), answersWake)) return"))
        // The wake is answered only when it may skip the cadence: at most one a quarter hour.
        assertTrue(service.contains("maybeSendLivenessCheckIn(force = force, answersWake = force)"))
        // The tick, a fix and the battery step keep the person's settings.
        assertEquals("only the wake answers", 1, Regex("answersWake = ").findAll(service).count())
    }

    private fun source(path: String) = File("src/main/java/com/pingolin/track/$path").readText()

    /** A class member, from its signature to its closing brace. */
    private fun member(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature is there", start >= 0)
        return source.substring(start).substringBefore("\n    }\n")
    }
}
