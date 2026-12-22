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

package com.pingolin.track.ui.privacyzones

import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * A privacy zone's center is only where something says: the zone itself, the point pressed on the map, this phone's
 * position, "Use current location", or the person moving the map. With no fix the editor's map rests on its first
 * view, 0, 0 (the basemap styles set no center), and a zone saved there would be in the sea, hiding nothing, while
 * its owner believed their home was hidden. Track for iPhone guards against it too (MapSpot).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PrivacyZoneNeedsACenterTest {

    private val fragment = File("src/main/java/com/pingolin/track/ui/privacyzones/PrivacyZoneEditorFragment.kt").readText()

    @Test
    fun `the center is nowhere until something says where`() {
        assertTrue(fragment.contains("private var centerChosen = false"))
        assertTrue(fragment.contains(
            "centerChosen = start != null || savedInstanceState?.getBoolean(STATE_CENTER_CHOSEN) == true"))
        assertTrue(fragment.contains(
            "if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) centerChosen = true"))
        assertTrue(fragment.contains("outState.putBoolean(STATE_CENTER_CHOSEN, centerChosen)"))
    }

    @Test
    fun `Save without a center says so and saves nothing`() {
        val save = fragment.substring(fragment.indexOf("binding.btnSave.setOnClickListener {"))
        val guard = save.indexOf("if (!centerChosen) {")
        val words = save.indexOf("R.string.privacy_zone_needs_a_center")
        val saved = save.indexOf("viewModel.save(")
        assertTrue(guard in 0 until words && words < saved)
        assertTrue(save.substring(words, saved).contains("return@setOnClickListener"))
    }

    @Test
    fun `a fix that comes late never moves a center someone chose`() {
        val late = fragment.substring(fragment.indexOf("if (start == null) {"))
        val check = late.indexOf("if (centerChosen) return@let")
        val move = late.indexOf("map.moveCamera(")
        assertTrue(check in 0 until move)
    }

    @Test
    fun `Use current location places the center only when it moved the map there`() {
        val use = fragment.substring(fragment.indexOf("binding.btnCurrentLocation.setOnClickListener {"))
        val chosen = use.indexOf("centerChosen = true")
        assertTrue(use.indexOf("if (here == null || shown == null) {") in 0 until chosen)
        assertTrue(chosen < use.indexOf("shown.animateCamera("))
    }

    @Test
    fun `the words`() {
        assertEquals(
            "Move the map to the zone's center first: Track doesn't have your location yet.",
            ApplicationProvider.getApplicationContext<android.content.Context>()
                .getString(R.string.privacy_zone_needs_a_center),
        )
    }
}
