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

package com.pingolin.track.domain.privacyzones

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where the privacy zones are applied that a unit test can't run: the tracking service holds boundary crossings
 * in a zone, the app reads the zones on every foreground, sign-out forgets them, Hilt hands the send paths the
 * real lock, and the screens are reachable.
 */
class PrivacyZoneWiringTest {

    private fun source(path: String) = File("src/main/$path").readText()

    @Test
    fun `the tracking service reports no crossing in a zone, and sets where it stands once out`() {
        val service = source("java/com/pingolin/track/service/LocationTrackingService.kt")
        assertTrue(service.contains("val inZone = !privacyZones.known() || privacyZones.lockedLive(location) !== location"))
        val held = service.indexOf("inZone -> boundariesHeldForZone = true")
        val rebaseline = service.indexOf("boundariesHeldForZone -> {")
        val normal = service.indexOf("else -> checkOwnLocationAgainstBoundaries(")
        assertTrue(held in 0 until rebaseline && rebaseline < normal)
        // The re-baseline asks the checker and reports nothing.
        val between = service.substring(rebaseline, normal)
        assertTrue(between.contains("boundaryRepository.checkLocation("))
        assertTrue(!between.contains("reportCrossing"))
    }

    @Test
    fun `the zones are read on every foreground and forgotten at sign-out`() {
        assertTrue(source("java/com/pingolin/track/ui/main/MainActivity.kt").contains("runCatching { privacyZones.get().syncIfDue() }"))
        assertTrue(source("java/com/pingolin/track/domain/repository/AuthRepository.kt").contains("runCatching { privacyZones?.get()?.wipe() }"))
    }

    @Test
    fun `the send paths, check-ins and arrivals get the real lock`() {
        val module = source("java/com/pingolin/track/di/AppModule.kt")
        assertTrue(module.contains("): com.pingolin.track.domain.privacyzones.PrivacyZoneLock = zones"))
        assertTrue(module.contains("): com.pingolin.track.domain.privacyzones.PrivacyZonePoint = zones"))
        assertTrue(source("java/com/pingolin/track/domain/repository/CheckInRepository.kt")
            .contains("zonePoint.forCircle(latitude, longitude) ?: return null"))
        assertTrue(source("java/com/pingolin/track/domain/repository/DestinationRepository.kt")
            .contains("zonePoint.forCircle(latitude, longitude) ?: return null"))
        assertTrue(source("java/com/pingolin/track/domain/repository/CircleRepository.kt")
            .contains("mayResealAt = { lat, lng -> locationRepository.get().mayResealAt(lat, lng) }"))
    }

    @Test
    fun `the screens are reachable from settings and from the map`() {
        val graph = source("res/navigation/nav_graph.xml")
        assertTrue(graph.contains("android:id=\"@+id/action_settings_to_privacy_zones\""))
        assertTrue(graph.contains("android:id=\"@+id/action_privacy_zones_to_editor\""))
        assertTrue(source("java/com/pingolin/track/ui/settings/SettingsFragment.kt").contains("R.id.action_settings_to_privacy_zones"))
        assertTrue(source("java/com/pingolin/track/ui/map/MapFragment.kt").contains(".setNeutralButton(getString(R.string.map_make_privacy_zone))"))
    }
}
