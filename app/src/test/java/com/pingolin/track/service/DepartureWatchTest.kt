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

import com.pingolin.track.location.LocationAccuracy
import com.pingolin.track.service.LocationTrackingService.Companion.departureEvidence
import com.pingolin.track.service.LocationTrackingService.Companion.startsDepartureWatch
import com.pingolin.track.util.MotionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A move that starts from rest is first a departure watch: the phone polls BALANCED, with
 * the GPS off, until something shows it has left. Carrying a phone from room to room sets off
 * the significant-motion sensor as surely as leaving does; before the watch, each time cost at
 * least 45 s of GPS at the 20 s moving cadence: 86 times in one day on a phone that never left
 * one Wi-Fi network.
 */
class DepartureWatchTest {

    private val minute = 60_000L

    private fun profile(
        motion: MotionState,
        watching: Boolean,
        batteryLevel: Int? = 80,
        batterySaver: Boolean = false,
        userIntervalMs: Long = minute,
    ): PollProfile = LocationTrackingService.pollProfileFor(
        motion = motion,
        stationaryWhileMoving = false,
        batterySaver = batterySaver,
        saverIntervalMs = LocationTrackingService.saverIntervalMsFor(15),
        multiplier = LocationTrackingService.batteryMultiplierFor(batteryLevel, false, false),
        timeBasedEnabled = true,
        userIntervalMs = userIntervalMs,
        watchingForDeparture = watching,
    )

    // ---- what the watch polls -----------------------------------------------------

    @Test
    fun `a watched move polls BALANCED once a minute, and the trip it turns into polls HIGH every 20 s`() {
        assertEquals(PollProfile(minute, LocationAccuracy.BALANCED), profile(MotionState.MOVING, watching = true))
        assertEquals(PollProfile(20_000L, LocationAccuracy.HIGH), profile(MotionState.MOVING, watching = false))
    }

    @Test
    fun `the battery multiplier stretches the watch, and the user's interval does not shorten it`() {
        assertEquals(2 * minute, profile(MotionState.MOVING, watching = true, batteryLevel = 30).intervalMs)
        assertEquals(4 * minute, profile(MotionState.MOVING, watching = true, batteryLevel = 10).intervalMs)
        assertEquals(minute, profile(MotionState.MOVING, watching = true, userIntervalMs = 10_000L).intervalMs)
    }

    @Test
    fun `battery saver keeps its flat profile, and the flag means nothing outside MOVING`() {
        assertEquals(
            PollProfile(15 * minute, LocationAccuracy.BALANCED),
            profile(MotionState.MOVING, watching = true, batterySaver = true),
        )
        assertEquals(PollProfile(5 * minute, LocationAccuracy.BALANCED), profile(MotionState.STILL, watching = true))
        assertEquals(LocationAccuracy.HIGH, profile(MotionState.UNKNOWN, watching = true).accuracy)
    }

    // ---- when a watch starts ------------------------------------------------------

    @Test
    fun `only a move from rest is watched`() {
        assertTrue(startsDepartureWatch(MotionState.STILL, batterySaver = false))
        // From UNKNOWN the poll was HIGH already: a trip at once, as before.
        assertFalse(startsDepartureWatch(MotionState.UNKNOWN, batterySaver = false))
        assertFalse(startsDepartureWatch(MotionState.STILL, batterySaver = true))
    }

    // ---- what ends it as a departure ----------------------------------------------

    @Test
    fun `a walk around the house on its Wi-Fi is never a departure, however often it happens`() {
        // That phone's day: moves of about a minute, a few of four or five, all on one Wi-Fi.
        for (movingFor in listOf(50_000L, 60_000L, 5 * minute, 9 * minute)) {
            assertNull(departureEvidence(movingForMs = movingFor, wifiAtStart = true, onThatWifi = true))
        }
    }

    @Test
    fun `leaving the Wi-Fi is a departure at once`() {
        assertEquals(DepartureEvidence.LEFT_WIFI, departureEvidence(movingForMs = 0L, wifiAtStart = true, onThatWifi = false))
        assertEquals(DepartureEvidence.LEFT_WIFI, departureEvidence(movingForMs = 30_000L, wifiAtStart = true, onThatWifi = false))
    }

    @Test
    fun `with no Wi-Fi to judge by, two minutes of moving is a departure`() {
        assertNull(departureEvidence(movingForMs = 2 * minute - 1, wifiAtStart = false, onThatWifi = false))
        assertEquals(
            DepartureEvidence.MOVING_WITHOUT_WIFI,
            departureEvidence(movingForMs = 2 * minute, wifiAtStart = false, onThatWifi = false),
        )
    }

    @Test
    fun `ten minutes of moving is a departure even on the same Wi-Fi, which may be a train's`() {
        assertNull(departureEvidence(movingForMs = 10 * minute - 1, wifiAtStart = true, onThatWifi = true))
        assertEquals(
            DepartureEvidence.MOVING_LONG,
            departureEvidence(movingForMs = 10 * minute, wifiAtStart = true, onThatWifi = true),
        )
    }

    @Test
    fun `a fix far from where the phone rested is a departure by the precise-fix rule`() {
        // 450 m away with 30 m and 20 m fixes: past both 200 m and the combined error.
        assertTrue(LocationTrackingService.preciseFixConfirmsDeparture(450f, 30f, 20f))
        // Wi-Fi jitter at home: 120 m apart with 80 m and 60 m fixes stays put.
        assertFalse(LocationTrackingService.preciseFixConfirmsDeparture(120f, 80f, 60f))
    }

    // ---- how the service wires it -------------------------------------------------

    private val src = File("src/main/java/com/pingolin/track/service/LocationTrackingService.kt").readText()

    private fun body(signature: String): String {
        val start = src.indexOf(signature)
        assertTrue("$signature is in the service", start >= 0)
        return src.substring(start).substringBefore("\n    }\n") + "\n    }"
    }

    @Test
    fun `a move from rest starts a watch and arms no trip start, and any other move still does`() {
        val collector = src.substringAfter("motionDetectionManager.motionState.collect { newState ->")
            .substringBefore("        // Compute the initial polling profile.")
        val decide = collector.indexOf("if (fromRest && startsDepartureWatch(prev, isBatterySaverMode)) {")
        assertTrue(decide > 0)
        // Decided before the state flips, so no profile is computed for an undecided MOVING.
        assertTrue(decide < collector.indexOf("motionState = newState"))
        assertTrue(collector.contains("if (fromRest && !watchingForDeparture) {\n                        forceSendNextFix = true"))
        assertTrue(collector.indexOf("motionState = newState") < collector.indexOf("applyPollingProfile(\"motion \$prev -> \$newState\")"))
    }

    @Test
    fun `a departure arms the trip start and turns the GPS on`() {
        val check = body("private fun checkDepartureWatch(")
        assertTrue(check.contains("if (!watchingForDeparture || motionState != MotionState.MOVING) return"))
        assertTrue(check.contains("preciseFixConfirmsDeparture("))
        val end = check.indexOf("endDepartureWatch()")
        assertTrue(end > 0)
        assertTrue(end < check.indexOf("forceSendNextFix = true"))
        assertTrue(check.indexOf("forceSendNextFix = true") < check.indexOf("applyPollingProfile("))
        assertTrue(body("private fun computePollProfile(").contains("watchingForDeparture = watchingForDeparture"))
    }

    @Test
    fun `every fix, the minute tick and a lost Wi-Fi all check the watch`() {
        val handle = body("private fun handleLocationUpdate(")
        val block = handle.substring(handle.indexOf("if (!isLivenessCheckIn) {"), handle.indexOf("lastKnownFix = location"))
        assertTrue("in the fresh-fix block, after the guards", block.contains("checkDepartureWatch(location)"))
        assertTrue(src.contains("maybeSendLivenessCheckIn()\n                // The departure watch's clock rides it too (and every fix).\n                checkDepartureWatch(null)"))
        assertTrue(src.contains("joinedWifi = JoinedWifi(this) { serviceScope.launch { checkDepartureWatch(null) } }"))
    }

    @Test
    fun `the Wi-Fi callback is registered once per service and always let go`() {
        val create = body("override fun onCreate()")
        assertTrue(create.contains("joinedWifi.start()"))
        assertTrue(body("override fun onDestroy()").contains("if (::joinedWifi.isInitialized) joinedWifi.stop()"))
        val wifi = File("src/main/java/com/pingolin/track/location/JoinedWifi.kt").readText()
        assertTrue(wifi.contains(".addTransportType(NetworkCapabilities.TRANSPORT_WIFI)"))
        // A hotspot travels with the phone: only unmetered Wi-Fi counts as a place's.
        assertTrue(wifi.contains(".addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)"))
        assertTrue(wifi.contains("connectivity?.unregisterNetworkCallback(callback)"))
        // No network name is ever read.
        assertFalse(wifi.contains("SSID"))
        assertFalse(wifi.contains("WifiManager"))
    }

    @Test
    fun `during a watch a rough fix takes no GPS fix, and silence counts from the watch's start`() {
        val coarse = body("private fun handleCoarseStillFix(")
        val tooRough = coarse.substringAfter("CoarseStillVerdict.TOO_ROUGH -> {")
        assertTrue(tooRough.indexOf("if (watchingForDeparture) {") in 0 until tooRough.indexOf("requestPreciseFix("))
        val refresh = body("private fun maybeRefreshPreciseFix(")
        assertTrue(refresh.indexOf("if (watchingForDeparture && System.currentTimeMillis() - movingSinceMs < 2 * currentPollIntervalMs) return")
            in 0 until refresh.indexOf("requestPreciseFix("))
    }

    @Test
    fun `a restarted service takes a remembered MOVING as a trip`() {
        val restore = src.substringAfter("motionState = sessionManager.getLastMotionState() ?: MotionState.UNKNOWN")
            .substringBefore("motionDetectionManager.start()")
        assertTrue(restore.contains("endDepartureWatch()"))
    }
}
