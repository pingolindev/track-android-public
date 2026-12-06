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
 * A search that names no town and finds nothing on the map asks the worldwide name index which cells hold its words,
 * loads them, and searches them: "zuni cafe" with the map on Modesto is in San Francisco's 9q8yy. A town the query
 * names is searched instead, and a miss there is the answer. A well-known place the words start comes first, and the
 * places nearly called it only after the index found nothing.
 *
 * A fake geocoder: the index's answers by query, loads that record what was loaded and under which limit, and a
 * search over the loaded cells' rows.
 */
class NameIndexSearchTest {

    private fun row(text: String, lat: Double, lng: Double, type: String = "poi") = GeocodingResult(
        text = text, lat = lat, lng = lng, resultType = type, confidence = 1.0,
        name = text, city = null, state = null, postcode = null, country = "US", address = null,
    )

    private fun city(name: String, lat: Double, lng: Double, tileId: String) = CityResult(
        geonameId = name.hashCode().toLong(), name = name, asciiName = name, countryCode = "US", admin1 = "CA",
        population = 60_000, lat = lat, lng = lng, tileId = tileId, tileIds = listOf(tileId), hasShard = false,
    )

    private val modesto = 37.6391 to -120.9969
    private val zuniSf = row("Zuni Café", 37.7735, -122.4216)        // 9q8yy
    private val zuniPortland = row("Zuni Cafe", 45.5230, -122.6810)  // c20f
    private val infiniteLoop = row("1 Infinite Loop", 37.33168, -122.03037, type = "address") // 9q9hr
    private val mickeGrove = row("Micke Grove Regional Park", 38.081933, -121.272857)         // 9qcb, by Lodi
    private val postcode94133 = row("94133", 37.8002, -122.4100, type = "postcode")
    private val cupertino = city("Cupertino", 37.323, -122.0322, tileId = "9q9hr")
    private val goldenGate = city("Golden Gate Bridge", 37.8199, -122.4786, tileId = "9q8z").copy(admin1Name = "San Francisco")
    private val eiffelTower = city("Eiffel Tower", 48.8584, 2.2945, tileId = "u09t").copy(admin1Name = "Paris")

    private val index = mapOf(
        "zuni cafe" to listOf("9q8yy", "c20f"),
        "zuni cafe, cupertino" to listOf("9q8yy", "c20f"),
        "1 infinite loop" to listOf("9q9hr"),
        "94133" to listOf("9q8zn"),
        "micke grove" to listOf("9qcb"),
        "unter den linden 77 berlin" to listOf("u33d"),
    )
    private val rows = listOf(zuniSf, zuniPortland, infiniteLoop, mickeGrove)
    private val loaded = linkedSetOf<String>()
    private val caps = mutableListOf<Long?>()
    private val repo = mockk<GeocodingRepository>()

    @Before
    fun fake() {
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            listOf(cupertino).filter { it.name.equals(firstArg<String>().trim(), ignoreCase = true) }
        }
        coEvery { repo.search(any(), any(), any(), any()) } returns emptyList()
        coEvery { repo.lookupCityShardTiles(any(), any()) } returns emptyList()
        coEvery { repo.ensureTileLoadedById(any()) } coAnswers { loaded += firstArg<String>(); true }
        coEvery { repo.ensureTileAndNeighborsLoaded(any(), any()) } returns 0
        // The area on the map loads, and holds none of it.
        coEvery { repo.ensureTileForCoordsLoaded(any(), any()) } returns true
        coEvery { repo.ensureTileForCoordsLoadedWithin(any(), any(), any()) } returns true
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        coEvery { repo.nameIndexCells(any(), any(), any(), any()) } answers {
            index[firstArg<String>().lowercase()].orEmpty().take(arg<Int>(3))
        }
        coEvery { repo.ensureTilesLoadedByIds(any()) } coAnswers {
            caps += null
            loaded += firstArg<List<String>>()
            firstArg<List<String>>().size
        }
        coEvery { repo.ensureTilesLoadedByIdsWithin(any(), any()) } coAnswers {
            caps += secondArg<Long>()
            loaded += firstArg<List<String>>()
            firstArg<List<String>>().size
        }
        coEvery { repo.postcodeArea(any(), any()) } answers {
            postcode94133.takeIf { firstArg<String>() == "94133" && "9q8zn" in secondArg<List<String>>() && "9q8zn" in loaded }
        }
        coEvery { repo.searchIn(any(), any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            val cells = arg<Set<String>>(4)
            rows.filter { r ->
                val text = r.text.lowercase().replace("é", "e")
                words.all { it in text } && cells.any { c -> c in loaded && geohash(r.lat, r.lng, c.length) == c }
            }.take(secondArg<Int>())
        }
        coEvery { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) } answers {
            val typed = firstArg<String>().trim().lowercase()
            val nearly = arg<Boolean>(4)
            when {
                typed.length >= 3 && "golden gate bridge".startsWith(typed) -> listOf(goldenGate.copy(matchRank = 2u))
                typed == "eifel tower" && nearly -> listOf(eiffelTower)
                else -> emptyList()
            }
        }
    }

    @Test
    fun `a place no town names, far from the map, is found in the cells the index names`() = runTest {
        val result = repo.smartSearch("zuni cafe", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals("the nearer first", listOf(zuniSf, zuniPortland), result.addresses)
        assertEquals(null, result.scopedTo)
        assertTrue(loaded.containsAll(listOf("9q8yy", "c20f")))
        assertEquals("Wi-Fi: no limit a part", listOf<Long?>(null), caps)
        coVerify { repo.nameIndexCells("zuni cafe", modesto.first, modesto.second, NAMED_CELLS) }
    }

    @Test
    fun `on a metered network the named cells load within the limit of the area on the map`() = runTest {
        repo.smartSearch("1 infinite loop", focusLat = modesto.first, focusLng = modesto.second, allowMeteredTileLoad = false)
        assertEquals(listOf<Long?>(METERED_AREA_BYTES), caps)
        coVerify(exactly = 0) { repo.ensureTilesLoadedByIds(any()) }
    }

    @Test
    fun `an address no town names is found too`() = runTest {
        val result = repo.smartSearch("1 infinite loop", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(listOf(infiniteLoop), result.addresses)
    }

    @Test
    fun `a postcode alone is its area`() = runTest {
        val result = repo.smartSearch("94133", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(listOf(postcode94133), result.addresses)
        coVerify(exactly = 0) { repo.searchIn(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `without a map the index is asked all the same`() = runTest {
        val result = repo.smartSearch("zuni cafe")
        assertEquals(setOf(zuniSf, zuniPortland), result.addresses.toSet())
    }

    @Test
    fun `a town the query names is searched, and a miss there is the answer`() = runTest {
        val result = repo.smartSearch("zuni cafe, Cupertino", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
        assertEquals("Cupertino", result.scopedTo?.name)
        coVerify(exactly = 0) { repo.nameIndexCells(any(), any(), any(), any()) }
    }

    @Test
    fun `a town the words only led to or guessed at leaves the index its turn`() = runTest {
        // "1 infinite loop": house 1 in a town like "infinite loop" (Infinity, not called that), then Loop, a guess.
        val infinity = city("Infinity", 35.0, -80.0, "dnm0").copy(matchRank = 2u, standing = 6.0)
        val loop = city("Loop", 32.9, -101.9, "9vfm").copy(called = true, standing = 2.0)
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            when (firstArg<String>().trim().lowercase()) {
                "infinite loop" -> listOf(infinity)
                "loop" -> listOf(loop)
                else -> emptyList()
            }
        }
        val result = repo.smartSearch("1 infinite loop", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(listOf(infiniteLoop), result.addresses)
        assertTrue("both towns were searched first", loaded.containsAll(listOf("dnm0", "9vfm")))
    }

    @Test
    fun `a town read from where a word stands leaves the index its turn`() = runTest {
        // "micke grove": "micke" in Grove, OK, which is called "grove" and stands from Modesto (log10 of 6,751 people less
        // log10 of 2,321 km, and 1 at home), then the index: Lodi's 9qcb.
        val grove = city("Grove", 36.59369, -94.76912, "9ys8").copy(admin1 = "OK", called = true, matchRank = 0u, standing = 1.46)
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("grove", ignoreCase = true)) listOf(grove) else emptyList()
        }
        val result = repo.smartSearch("micke grove", focusLat = modesto.first, focusLng = modesto.second)
        assertTrue("Grove searched first", "9ys8" in loaded)
        assertEquals(listOf(mickeGrove), result.addresses)
    }

    @Test
    fun `a miss in a town after a house number is the answer`() = runTest {
        val berlin = city("Berlin", 52.52437, 13.41053, "u33d").copy(countryCode = "DE", admin1 = "16", called = true, standing = 2.6)
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("berlin", ignoreCase = true)) listOf(berlin) else emptyList()
        }
        val result = repo.smartSearch("unter den linden 77 berlin", focusLat = modesto.first, focusLng = modesto.second)
        assertTrue("Berlin searched", "u33d" in loaded)
        assertEquals("Berlin", result.scopedTo?.name)
        coVerify(exactly = 0) { repo.nameIndexCells(any(), any(), any(), any()) }
    }

    @Test
    fun `a last word without a comma is a guessed town, and the index is asked after it misses`() = runTest {
        // A guess is searched only in a town called the word that stands (cityCorroborates).
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("cupertino", ignoreCase = true)) listOf(cupertino.copy(called = true, standing = 6.0)) else emptyList()
        }
        val result = repo.smartSearch("zuni cafe cupertino", focusLat = modesto.first, focusLng = modesto.second)
        assertTrue("Cupertino searched first", "9q9hr" in loaded)
        coVerify { repo.nameIndexCells("zuni cafe cupertino", any(), any(), any()) }
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
    }

    @Test
    fun `a well-known place the words start comes before the index`() = runTest {
        val result = repo.smartSearch("golden gate", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(listOf("Golden Gate Bridge"), result.addresses.map { it.name })
        coVerify(exactly = 0) { repo.nameIndexCells(any(), any(), any(), any()) }
    }

    @Test
    fun `the places nearly called it come when the index found nothing`() = runTest {
        val result = repo.smartSearch("eifel tower", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(listOf("Eiffel Tower"), result.addresses.map { it.name })
        coVerify { repo.nameIndexCells("eifel tower", any(), any(), any()) }
        assertTrue("nothing named, nothing loaded", caps.isEmpty())
    }

    @Test
    fun `an index that cannot be read leaves the search as it was`() = runTest {
        coEvery { repo.nameIndexCells(any(), any(), any(), any()) } throws IllegalStateException("closed")
        val result = repo.smartSearch("zuni cafe", focusLat = modesto.first, focusLng = modesto.second)
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
        assertTrue(caps.isEmpty())
    }

    @Test
    fun `what could be a postcode alone`() {
        for (q in listOf("94133", "SW1A 2AA", "1010 AB", "75008", "10117", "M5V-2T6", "k1a0b1")) {
            assertTrue(q, looksLikePostcode(q))
        }
        for (q in listOf("1 infinite loop", "zuni cafe", "12", "starbucks", "12345678901", "94133 san francisco", "9413é")) {
            assertFalse(q, looksLikePostcode(q))
        }
    }
}
