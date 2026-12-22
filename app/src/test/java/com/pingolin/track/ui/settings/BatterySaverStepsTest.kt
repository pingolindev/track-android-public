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

package com.pingolin.track.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Battery Saver offers 5, 15 and 30 minutes: the screen
 * shows those three chips and maps them both ways, and nothing names an hour.
 */
class BatterySaverStepsTest {

    private val layout = File("src/main/res/layout/fragment_settings.xml").readText()
    private val fragment = File("src/main/java/com/pingolin/track/ui/settings/SettingsFragment.kt").readText()

    @Test
    fun `the chips are five, fifteen and thirty minutes`() {
        for (chip in listOf("chipInterval5", "chipInterval15", "chipInterval30")) {
            assertTrue(chip, layout.contains("android:id=\"@+id/$chip\""))
        }
        assertFalse(layout.contains("chipInterval60"))
        assertFalse(layout.contains("@string/duration_1_hour"))
    }

    @Test
    fun `each chip maps to its minutes and back`() {
        for ((minutes, chip) in listOf(5 to "chipInterval5", 15 to "chipInterval15", 30 to "chipInterval30")) {
            assertTrue("$minutes shows $chip", fragment.contains("$minutes -> binding.$chip.isChecked = true"))
            assertTrue("$chip saves $minutes", fragment.contains("checkedIds.contains(R.id.$chip) -> $minutes"))
        }
        assertFalse(fragment.contains("chipInterval60"))
        assertEquals(
            "an unknown saved step shows the default chip",
            1,
            Regex("""else -> binding\.chipInterval15\.isChecked = true""").findAll(fragment).count(),
        )
    }
}
