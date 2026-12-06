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

package com.pingolin.track.ui.places

import com.pingolin.track.domain.repository.SmartSearchScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale
import uniffi.pingolin_mobile.CityResult
import java.io.File

/**
 * A town's region as people read it: GeoNames' admin1 code is a number outside a
 * few countries ("04" for Hamburg), and "Hamburg, 04, DE" says nothing. The web
 * (readableRegion) and iOS (namedRegion) leave such a code out too.
 */
class TownLabelTest {

    private fun town(name: String, admin1: String, cc: String, admin1Name: String = "") = CityResult(
        geonameId = 1, name = name, asciiName = name, countryCode = cc, admin1 = admin1, population = 1,
        lat = 0.0, lng = 0.0, tileId = "", tileIds = emptyList(), hasShard = false, admin1Name = admin1Name,
    )

    /** The owner, 11-26: "London / ENG, United Kingdom" and "Dublin / L, Ireland" should say England and Leinster. */
    @Test
    fun `a region by its name, a US state by its letters`() {
        assertEquals("England", regionLabel("London", "ENG", "England", "GB"))
        assertEquals("Leinster", regionLabel("Dublin", "L", "Leinster", "IE"))
        assertEquals("Bavaria", regionLabel("Munich", "02", "Bavaria", "DE"))
        assertEquals("TX", regionLabel("Austin", "TX", "Texas", "US"))
        assertEquals("TX", regionLabel("Austin", "TX", "Texas", "us"))
        // Not where it is called what the town is.
        assertNull(regionLabel("Berlin", "16", "Berlin", "DE"))
        assertNull(regionLabel("Zürich", "ZH", "Zurich", "CH"))
        assertNull(regionLabel("Mexico City", "09", "Mexico City ", "MX"))
        // The code where the list names none, unless it is only digits.
        assertEquals("ENG", regionLabel("London", "ENG", "", "GB"))
        assertNull(regionLabel("Hamburg", "04", "", "DE"))
        assertNull(regionLabel("Singapore", "", "", "SG"))
    }

    @Test
    fun `a region of digits is left out, a lettered one stays`() {
        assertNull(namedRegion("04"))
        assertNull(namedRegion(" 16 "))
        assertNull(namedRegion(""))
        assertEquals("NY", namedRegion("NY"))
        assertEquals("ENG", namedRegion("ENG"))
        assertEquals("2A", namedRegion("2A"))
    }

    private val before = Locale.getDefault()

    @Before
    fun inTheUs() = Locale.setDefault(Locale.US)

    @After
    fun back() = Locale.setDefault(before)

    /** "Hot, AL" read as Alabama: it is Hot, in Albania. A country is named, never coded, and the person's own left out. */
    @Test
    fun `a town, and the town a search looks in`() {
        assertEquals("Hamburg, Germany", town("Hamburg", "04", "DE").label())
        assertEquals("Hot, Albania", town("Hot", "49", "AL").label())
        assertEquals("Austin, TX", town("Austin", "TX", "US").label())
        assertEquals("Münchenstein, BL, Switzerland", town("Münchenstein", "BL", "CH").label())
        assertEquals("Singapore", town("Singapore", "", "SG").label())
        assertEquals("Hamburg, Germany", SmartSearchScope("Hamburg", "04", "DE").label())
        assertEquals("Austin, TX", SmartSearchScope("Austin", "TX", "US").label())
        assertEquals("this area", SmartSearchScope("this area", "", "").label())
        assertEquals("London, England, United Kingdom", town("London", "ENG", "GB", "England").label())
        assertEquals("Dublin, Leinster, Ireland", town("Dublin", "L", "IE", "Leinster").label())
        assertEquals("Austin, TX", town("Austin", "TX", "US", "Texas").label())
        assertEquals("Berlin, Germany", town("Berlin", "16", "DE", "Berlin").label())
        assertEquals("Luxembourg", town("Luxembourg", "LU", "LU", "Luxembourg").label())
        assertEquals("London, England, United Kingdom", SmartSearchScope("London", "ENG", "GB", "England").label())
        Locale.setDefault(Locale.GERMANY)
        assertEquals("Hamburg", town("Hamburg", "04", "DE").label())
        assertEquals("Austin, TX, Vereinigte Staaten", town("Austin", "TX", "US").label())
    }

    @Test
    fun `a country is its name in the person's language, nothing for their own, the code where there is no name`() {
        assertNull(countryName("US"))
        assertNull(countryName("usa"))
        assertNull(countryName(""))
        assertEquals("Albania", countryName("AL"))
        assertEquals("Germany", countryName("de"))
        assertEquals("Deutschland", countryName("DE", Locale.GERMAN))
        assertEquals("Q1", countryName("Q1"))
    }

    /** Every place a town is named goes through them: no screen reads admin1 itself. */
    @Test
    fun `no screen writes a town's admin1 itself`() {
        val screens = File("src/main/java/com/pingolin/track/ui").walk().filter { it.extension == "kt" && it.name != "AddressFormat.kt" }.toList()
        assertTrue(screens.size > 50)
        for (file in screens) {
            val text = file.readText()
            assertTrue("${file.name} reads admin1", !Regex("""\badmin1\b""").containsMatchIn(text) || file.name == "AddressSearchAdapter.kt")
        }
        val adapter = File("src/main/java/com/pingolin/track/ui/places/AddressSearchAdapter.kt").readText()
        // The region by its name, a US state by its letters (regionLabel).
        assertTrue(adapter.contains("regionLabel(r.name, r.admin1, r.admin1Name, r.countryCode),"))
        assertTrue(!adapter.contains("namedRegion("))
        // The rows named what was typed lead every list of places and towns (searchRows), not the map's alone.
        assertTrue(adapter.contains("val rows = query?.let { searchRows(cached, cities, it) }"))
        for (screen in listOf("map/MapAddressSearchSheet.kt", "places/PlacesFragment.kt", "destinations/DestinationsFragment.kt")) {
            assertTrue(screen, File("src/main/java/com/pingolin/track/ui/$screen").readText().contains("cachedSectionTitle = scopeLabel, query = q)"))
        }
        assertEquals(1, Regex("""\badmin1\b""").findAll(adapter.substringAfter("fun bindCity(")).count())
        // Nor a town's country code: it is named by countryName.
        for (file in screens) {
            val codes = Regex("""\bcountryCode\b""").findAll(file.readText()).count()
            assertTrue("${file.name} shows countryCode", codes == 0 || file.name == "AddressSearchAdapter.kt")
        }
        assertTrue(adapter.contains("countryName(r.countryCode)?.takeUnless { it.equals(r.name.trim(), ignoreCase = true) },"))
        // Once for the region (a US state keeps its letters), once for the country.
        assertEquals(2, Regex("""\bcountryCode\b""").findAll(adapter).count())
    }
}
