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

package com.pingolin.track.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The location layer is built on the style that is on the map, or not at all.
 *
 * The map shows the style cached on the device and sets a newer one if the
 * server has one, about a second later. The location layer waits for a fix in
 * between. When the fix came after the second style, the app built the layer on
 * the first, MapLibre threw ("Style in LocationComponentActivationOptions isn't
 * fully loaded"), the handler built it on the first again, and the app crashed.
 *
 * It reads the source, because MapLibre's style and map are not reachable from
 * a JVM test here.
 */
class LocationLayerFollowsTheStyleTest {

    private val body: String by lazy {
        val text = File("src/main/java/com/pingolin/track/ui/map/MapFragment.kt").readText()
        val start = text.indexOf("fun enableLocationComponent(")
        assertTrue("expected to find fun enableLocationComponent", start >= 0)
        val next = Regex("\n    (override |private |internal |public )?fun ").find(text, start + 1)
        text.substring(start, next?.range?.first ?: text.length)
    }

    @Test
    fun `the style is checked after the wait for a fix and before the layer is built on it`() {
        val wait = body.lastIndexOf("locationProvider.currentLocation(")
        val check = body.indexOf("if (safeStyle !== style) return@launch")
        val build = body.indexOf("LocationComponentActivationOptions.builder(")
        assertTrue("the layer still waits for a fix", wait >= 0)
        assertTrue("the style is checked after the last wait", check > wait)
        assertTrue("and before the layer is built", build > check)
    }

    @Test
    fun `nothing waits between the check and the layer`() {
        val between = body.substring(
            body.indexOf("if (safeStyle !== style) return@launch"),
            body.indexOf("activateLocationComponent("),
        )
        for (wait in listOf("locationProvider.", "delay(", "withContext(", ".await(")) {
            assertTrue("\"$wait\" between the check and the layer", !between.contains(wait))
        }
    }

    @Test
    fun `the layer is built in one place, and a failure there is not a crash`() {
        assertEquals(1, Regex("LocationComponentActivationOptions\\.builder\\(").findAll(body).count())
        val attempt = body.lastIndexOf("try {", body.indexOf("LocationComponentActivationOptions.builder("))
        val handler = body.indexOf("catch (e: Exception)", body.indexOf("activateLocationComponent("))
        assertTrue(attempt >= 0 && handler > attempt)
        assertTrue("the handler must not build it again", !body.substring(handler).contains("LocationComponent.apply"))
    }

    @Test
    fun `a closed screen ends the wait`() {
        assertTrue(body.contains("catch (e: CancellationException)"))
    }
}
