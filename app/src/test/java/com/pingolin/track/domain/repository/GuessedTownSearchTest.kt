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
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult

/**
 * A word the query only seems to name a town with: "pinks hot dogs" took Hot, in Albania, for a
 * town and searched there, and "home depot modesto" tried Home, WA before Modesto. The towns stand
 * where they stand from Modesto (CityResult.score).
 */
class GuessedTownSearchTest {

    private fun row(text: String, lat: Double, lng: Double) = GeocodingResult(
        text = text, lat = lat, lng = lng, resultType = "poi", confidence = 1.0,
        name = text, city = null, state = null, postcode = null, country = "US", address = null,
    )

    // At its own point, in its own cell.
    private fun town(name: String, cc: String, lat: Double, lng: Double, tileId: String, called: Boolean, standing: Double) = CityResult(
        geonameId = name.hashCode().toLong(), name = name, asciiName = name, countryCode = cc, admin1 = "",
        population = 1000, lat = lat, lng = lng, tileId = tileId, tileIds = listOf(tileId), hasShard = false,
        called = called, matchRank = if (called) 0u else 2u, standing = standing,
    )

    private val hot = town("Hot", "AL", 42.362, 19.444, "srtb", called = true, standing = -0.84)
    private val home = town("Home", "US", 47.275, -122.764, "c22s", called = true, standing = 1.1)
    private val depotHill = town("Depot Hill", "AU", -23.39, 150.52, "r7g4", called = false, standing = -0.9)
    private val modesto = town("Modesto", "US", 37.639, -120.997, "9q9y", called = true, standing = 6.34)
    private val salon = town("Salon", "IN", 26.03, 81.45, "tu9u", called = true, standing = 0.04)
    private val store = town("Štore", "SI", 46.22, 15.31, "u24y", called = true, standing = -0.63)
    // "nyc" is one of New York City's other names: a name that is the word.
    private val nyc = town("New York City", "US", 40.714, -74.006, "dr5r", called = false, standing = 4.34)

    // The same store's row in each town's tile: which tile was searched says which town was tried.
    private val rows = mapOf(
        "srtb" to row("Pinks Hot Dogs", 42.36, 19.44),
        "c22s" to row("Home Depot", 47.27, -122.76),
        "r7g4" to row("Home Depot", -23.39, 150.52),
        "9q9y" to row("Home Depot", 37.64, -120.99),
        "tu9u" to row("Pink", 26.03, 81.45),
        "u24y" to row("Corner", 46.22, 15.31),
        "dr5r" to row("Starbucks", 40.71, -74.0),
    )
    private val loaded = linkedSetOf<String>()
    private val repo = mockk<GeocodingRepository>()

    @Before
    fun fake() {
        coEvery { repo.search(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            when (firstArg<String>().trim().lowercase()) {
                "hot" -> listOf(hot)
                "home" -> listOf(home)
                "depot" -> listOf(depotHill)
                "modesto" -> listOf(modesto)
                "salon" -> listOf(salon)
                "store" -> listOf(store)
                "nyc" -> listOf(nyc)
                else -> emptyList()
            }
        }
        coEvery { repo.lookupCityShardTiles(any(), any()) } returns emptyList()
        coEvery { repo.ensureTileLoadedById(any()) } coAnswers {
            loaded += firstArg<String>()
            true
        }
        coEvery { repo.ensureTilesLoadedByIds(any()) } coAnswers {
            val ids = firstArg<List<String>>().distinct()
            loaded += ids
            ids.size
        }
        coEvery { repo.ensureTileAndNeighborsLoaded(any(), any()) } returns 0
        coEvery { repo.ensureTileForCoordsLoaded(any(), any()) } returns false
        coEvery { repo.ensureTileForCoordsLoadedWithin(any(), any(), any()) } returns false
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        coEvery { repo.search(any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase()
            loaded.mapNotNull { rows[it] }.filter { it.text.lowercase() in words }.take(secondArg<Int>())
        }
        // A town's search reads the loaded tiles of its cells only.
        coEvery { repo.searchIn(any(), any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase()
            val cells = arg<Set<String>>(4)
            loaded.filter { tile -> cells.any { tile.startsWith(it) || it.startsWith(tile) } }
                .mapNotNull { rows[it] }.filter { it.text.lowercase() in words }.take(secondArg<Int>())
        }
        coEvery { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) } returns emptyList()
    }

    @Test
    fun `pinks hot dogs is not searched in Hot, Albania`() = runTest {
        val result = repo.smartSearch("pinks hot dogs")
        assertTrue(result.addresses.isEmpty())
        assertNull(result.scopedTo)
        assertTrue("no town's tiles: $loaded", loaded.none { it == "srtb" })
    }

    @Test
    fun `home depot modesto is searched in Modesto first`() = runTest {
        val result = repo.smartSearch("home depot modesto")
        assertEquals("Modesto", result.scopedTo?.name)
        assertEquals(listOf("Home Depot"), result.addresses.map { it.text })
        assertTrue("Modesto's tiles first, and neither Home's nor Depot Hill's: $loaded", loaded.firstOrNull() == "9q9y" && "c22s" !in loaded && "r7g4" !in loaded)
    }

    @Test
    fun `pink salon and corner store are searched in no town, starbucks nyc in New York`() = runTest {
        for (query in listOf("pink salon", "corner store")) {
            val result = repo.smartSearch(query)
            assertNull(query, result.scopedTo)
        }
        assertTrue("no town's tiles: $loaded", loaded.none { it == "tu9u" || it == "u24y" })
        val result = repo.smartSearch("starbucks nyc")
        assertEquals("New York City", result.scopedTo?.name)
        assertEquals(listOf("Starbucks"), result.addresses.map { it.text })
    }
}
