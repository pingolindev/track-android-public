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

package com.pingolin.track.domain.repository

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult

/**
 * A place search that finds nothing near the map reads the place files of the two rings of tiles beyond the
 * area: "walgreens" with the map on Sonora, CA is in ring 2, 48 km away. Ring 2 first, ring 3 only
 * when ring 2 found nothing, both on one budget by itself; once asked on a metered network, no part over
 * METERED_AREA_BYTES. Not for an address, nor after a miss in a town the query named. Before it, the whole city follows
 * the map view by itself, as on iOS; on a metered network over the city's tiles on the phone. And the well-known place a
 * query names is the nearer one the town search puts first ("ferry building" from Modesto). The web's
 * smartSearch.farther.test.ts, case for case.
 */
class FartherSearchTest {

    private fun row(text: String, lat: Double, lng: Double) = GeocodingResult(
        text = text, lat = lat, lng = lng, resultType = "poi", confidence = 1.0,
        name = text, city = null, state = null, postcode = null, country = "US", address = null,
    )

    private val sonora = 37.9841 to -120.3822
    private val walgreens = row("Walgreens", 37.68, -120.75)  // 9qdn, ring 2
    private val farStore = row("Far Store", 38.05, -119.35)   // 9qg0, ring 3
    private val rings = listOf(listOf("9qdq", "9qdn", "9q9y"), listOf("9qdm", "9qg0"))
    private val rowsIn = mapOf("9qdn" to listOf(walgreens), "9qg0" to listOf(farStore))
    private val asked = mutableListOf<Triple<List<String>, Long?, Long?>>()
    private val repo = mockk<GeocodingRepository>()

    @Before
    fun fake() {
        coEvery { repo.fartherRings(any(), any()) } returns rings
        coEvery { repo.ensureTileForCoordsLoaded(any(), any()) } returns true
        coEvery { repo.ensureTileForCoordsLoadedWithin(any(), any(), any()) } returns true
        coEvery { repo.ensurePlaceTilesLoadedWithin(any(), any(), any()) } answers {
            val ids = firstArg<List<String>>()
            asked += Triple(ids, secondArg(), thirdArg())
            ids to 1_500_000L
        }
        coEvery { repo.searchIn(any(), any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase().split(" ")
            arg<Set<String>>(4).flatMap { rowsIn[it].orEmpty() }.filter { r -> words.all { r.text.lowercase().contains(it) } }
        }
    }

    @Test
    fun `finds walgreens in ring 2 by itself within FARTHER_BYTES and never loads ring 3`() = runTest {
        val rows = repo.fartherSearch("walgreens", 8, sonora.first, sonora.second, asked = false)
        assertEquals(listOf("Walgreens"), rows.map { it.text })
        assertEquals(listOf(rings[0]), asked.map { it.first })
        assertEquals(null, asked[0].second)
        assertEquals(FARTHER_BYTES, asked[0].third)
        coVerify { repo.ensureTileForCoordsLoaded(sonora.first, sonora.second) }
    }

    @Test
    fun `reads ring 3 only when ring 2 found nothing, with what is left of the budget`() = runTest {
        val rows = repo.fartherSearch("far store", 8, sonora.first, sonora.second, asked = false)
        assertEquals(listOf("Far Store"), rows.map { it.text })
        assertEquals(rings, asked.map { it.first })
        assertEquals(FARTHER_BYTES - 1_500_000L, asked[1].third)
    }

    @Test
    fun `once asked on a metered network loads no part over the cap, and no total`() = runTest {
        val rows = repo.fartherSearch("walgreens", 8, sonora.first, sonora.second, asked = true)
        assertEquals(listOf("Walgreens"), rows.map { it.text })
        assertEquals(METERED_AREA_BYTES, asked[0].second)
        assertEquals(null, asked[0].third)
        coVerify { repo.ensureTileForCoordsLoadedWithin(sonora.first, sonora.second, METERED_AREA_BYTES) }
    }

    @Test
    fun `nothing in either ring is nothing`() = runTest {
        assertTrue(repo.fartherSearch("nowhere shop", 8, sonora.first, sonora.second, asked = false).isEmpty())
        assertEquals(2, asked.size)
    }

    @Test
    fun `is not for an address, nor after a miss in a town the query named, nor without a map`() {
        val none = SmartSearchResult(emptyList(), emptyList(), null)
        assertTrue(looksFarther("walgreens", none, hasFocus = true))
        assertFalse(looksFarther("100 walgreens way", none, hasFocus = true))
        assertFalse(looksFarther("walgreens, modesto", none.copy(namedTownMissed = true), hasFocus = true))
        assertFalse(looksFarther("walgreens", none, hasFocus = false))
        assertFalse(looksFarther("walgreens", none.copy(addresses = listOf(walgreens)), hasFocus = true))
    }

    @Test
    fun `the whole city follows the map view unless the query named its town`() {
        val none = SmartSearchResult(emptyList(), emptyList(), null)
        assertTrue(widens(none, hasFocus = true))
        assertTrue(widens(none.copy(scopedTo = SmartSearchScope("this area", "", "", nearby = true)), hasFocus = true))
        assertFalse(widens(none.copy(scopedTo = SmartSearchScope("Modesto", "CA", "US")), hasFocus = true))
        assertFalse(widens(none, hasFocus = false))
        // The city's rows join the map view's once each; the city heads them only when it added some.
        val first = none.copy(addresses = listOf(walgreens), scopedTo = SmartSearchScope("this area", "", "", nearby = true))
        val wide = none.copy(addresses = listOf(walgreens, farStore), scopedTo = SmartSearchScope("Sonora", "CA", "US"), moreToDownload = true)
        val both = widened(first, wide, 8, sonora.first, sonora.second, "store")
        assertEquals(setOf("Walgreens", "Far Store"), both.addresses.map { it.text }.toSet())
        assertEquals("Sonora", both.scopedTo?.name)
        assertTrue(both.moreToDownload)
        assertEquals("this area", widened(first, first, 8, sonora.first, sonora.second, "walgreens").scopedTo?.name)
    }

    @Test
    fun `on a metered network the whole city reads only what is on the phone`() = runTest {
        coEvery { repo.tilesOnPhone() } returns setOf("9qdn")
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.search(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        // The cell under the map is not on the phone: nothing searched, nothing fetched, the rest offered.
        val r = repo.smartSearch("walgreens", focusLat = sonora.first, focusLng = sonora.second, allowMeteredTileLoad = false, cityWide = true)
        assertTrue(r.moreToDownload)
        assertTrue(r.addresses.isEmpty())
        coVerify(exactly = 0) { repo.ensureTileLoadedById(any()) }
        coVerify(exactly = 0) { repo.ensureTilesLoadedByIds(any()) }
        coVerify(exactly = 0) { repo.reverseGeocode(any(), any()) }
    }

    private fun place(name: String, lat: Double, lng: Double, town: String, called: Boolean, standing: Double, category: String = "") = CityResult(
        geonameId = name.hashCode().toLong(), name = name, asciiName = name, countryCode = "US", admin1 = "", population = 13_200,
        lat = lat, lng = lng, tileId = "", tileIds = emptyList(), hasShard = false,
    ).copy(admin1Name = town, called = called, matchRank = if (called) 0u else 3u, category = category, standing = standing)

    @Test
    fun `the well-known place named is the nearer one, its own town set aside, unless the query names the town`() {
        // Where each stands from Modesto and from Auckland (size against distance, and home), as the town search sets it.
        val sf = { standing: Double -> place("San Francisco Ferry Building", 37.7955, -122.3937, "San Francisco", false, standing, "transport,transport:sea,transport:station") }
        val auckland = { standing: Double -> place("Ferry Building", -36.843, 174.767, "Auckland Central", true, standing) }
        // The town search puts Auckland's first from Modesto: only it is called exactly that.
        assertEquals(listOf("San Francisco", "Auckland Central"), namedLandmarks("ferry building", listOf(auckland(-0.02), sf(3.04))).map { it.admin1Name })
        assertEquals(listOf("Auckland Central", "San Francisco"), namedLandmarks("ferry building", listOf(auckland(3.52), sf(1.1))).map { it.admin1Name })
        // A theatre or a station with more words than its town's and the query's stays out.
        val colosseum = place("Colosseum", 41.8902, 12.4922, "Rome", true, 2.1)
        val theater = place("Colosseum Theater", 51.4556, 7.0116, "Essen", false, 2.6)
        assertEquals(listOf("Colosseum"), namedLandmarks("colosseum", listOf(colosseum, theater)).map { it.name })
        val clemenceau = place("Champs-Élysées - Clemenceau", 48.8676, 2.3143, "Paris", false, 3.0, "transport:station")
        val avenue = place("Champs-Élysées", 48.8698, 2.3076, "Paris", true, 2.0)
        assertEquals(listOf("Champs-Élysées"), namedLandmarks("champs elysees", listOf(clemenceau, avenue)).map { it.name })
        // Places that stand alike keep the search's order.
        val ny = place("Statue of Liberty", 40.6892, -74.0445, "New York", true, 1.0)
        val paris = place("Statue of Liberty", 48.85, 2.27, "Paris", true, 1.0)
        assertEquals(listOf("New York", "Paris"), namedLandmarks("statue of liberty", listOf(ny, paris)).map { it.admin1Name })
        assertTrue(namedInItsTown("ferry building", sf(1.0)))
        assertFalse(namedInItsTown("ferry", sf(1.0)))
    }

    @Test
    fun `a well-known business answers no chain's name ahead of a nearer branch`() = runTest {
        val seattle = place("Walgreens", 47.61, -122.33, "Seattle", true, 1.97, "health,retail")
        assertTrue(isBusiness(seattle))
        assertFalse(isBusiness(place("Schloss Wurzen", 51.37, 12.74, "Wurzen", true, 1.0, "food,retail,nightlife,entertainment")))
        assertFalse(isBusiness(place("Ferry Building", 0.0, 0.0, "Auckland", true, 1.0)))
        coEvery { repo.search(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) } returns listOf(seattle)
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        coEvery { repo.nameIndexCells(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.ensureTileForCoordsLoaded(any(), any()) } returns true
        val r = repo.smartSearch("walgreens", focusLat = sonora.first, focusLng = sonora.second)
        assertTrue("Seattle's is not the answer: ${r.addresses.map { it.text }}", r.addresses.none { it.lat == 47.61 })
        assertTrue(looksFarther("walgreens", r, hasFocus = true))
    }

    @Test
    fun `the search answers the named places in their order, from Modesto San Francisco's first`() = runTest {
        val sf = place("San Francisco Ferry Building", 37.7955, -122.3937, "San Francisco", false, 3.04, "transport,transport:sea,transport:station")
        val auckland = place("Ferry Building", -36.843, 174.767, "Auckland Central", true, -0.02)
        coEvery { repo.search(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) } returns listOf(auckland, sf)
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        val r = repo.smartSearch("ferry building", focusLat = 37.6391, focusLng = -120.9969)
        assertEquals(listOf("San Francisco Ferry Building", "Ferry Building"), r.addresses.map { it.name })
        assertTrue("kept in its order on screen", r.ordered)
    }
}
