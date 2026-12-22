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

package com.pingolin.track.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** The phone's region (for the helpline and the default distance unit): its languages' first country, never a UN M.49 area. */
class DeviceRegionTest {

    @Test
    fun `the phone's own languages come before the app's`() {
        // Track set to French alone on a US phone: the region stays US.
        assertEquals("US", DeviceRegion.from(listOf(Locale.forLanguageTag("en-US")), Locale.forLanguageTag("fr")))
        assertEquals("CA", DeviceRegion.from(listOf(Locale.forLanguageTag("fr-CA"), Locale.forLanguageTag("en-US")), Locale.ENGLISH))
    }

    @Test
    fun `an area that is not a country is skipped, and no country gives none`() {
        assertEquals("MX", DeviceRegion.from(listOf(Locale.forLanguageTag("es-419"), Locale.forLanguageTag("es-MX")), Locale.ENGLISH))
        assertNull(DeviceRegion.from(listOf(Locale.forLanguageTag("es-419")), Locale.forLanguageTag("fr")))
        assertNull(DeviceRegion.from(emptyList(), Locale.ROOT))
    }
}
