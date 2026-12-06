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
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult

/**
 * A town named after a comma is searched in its tiles: its address shard's for the term, else the cities
 * index's tile_ids, and that index leaves out a SPLIT cell. Cupertino's tile_ids are "9q95,9q9m", while
 * the town and 1 Infinite Loop are in 9q9hr, a child of the split 9q9h; San Francisco's leave out 9q8y's
 * children. So the town's own cell, resolved from its point through the manifest, is always searched
 * too; on a miss, the eight around it, started within a window, on any network; and a row is in scope by
 * a prefix.
 *
 * A fake geocoder: a manifest of tile ids (a precision the manifest doesn't hold is a soft miss, as in
 * ensureTileLoadedById, and costs no time), a load that takes [loadMs] (a batch four at a time, as the
 * SDK's ensure_tiles_loaded_by_ids), and a global search() over every
 * loaded tile and the rows cached from before (a namesake in Seattle), cut by confidence to the limit
 * asked, as the SDK's forward_near is.
 */
class TownCellsSearchTest {

    private fun row(text: String, lat: Double, lng: Double) = GeocodingResult(
        text = text, lat = lat, lng = lng, resultType = "address", confidence = 1.0,
        name = null, city = null, state = null, postcode = null, country = "US", address = null,
    )

    private fun city(name: String, lat: Double, lng: Double, tileId: String, tileIds: List<String>) = CityResult(
        geonameId = name.hashCode().toLong(), name = name, asciiName = name, countryCode = "US", admin1 = "CA",
        population = 60_000, lat = lat, lng = lng, tileId = tileId, tileIds = tileIds, hasShard = false,
    )

    // The four with a source are at their points in the real tiles (checked against the real manifest and
    // tiles): the first two in Cupertino's own 9q9hr, found by the first search; the next in 9q9hq beside
    // it, found on the miss; then SF's in 9q8zn beside its 9q8yy. The rest are fixtures, at points chosen
    // for their cell, not addresses.
    private val infiniteLoop = row("1 Infinite Loop", 37.33168, -122.03037)              // 9q9hr, the town's own
    private val torreAve = row("10800 Torre Avenue", 37.31772, -122.02850)               // 9q9hr, the town's own
    private val stevensCreek = row("21810 Stevens Creek Boulevard", 37.32270, -122.05605) // 9q9hq, beside it
    private val oneMarket = row("1 Market Street", 37.79362, -122.39413)                 // 9q8zn, beside SF's 9q8yy
    private val inSfOwnCell = row("Fixture Street", 37.7650, -122.4219)                  // a fixture in 9q8yy
    private val modesto = row("1010 10th St", 37.6391, -120.9969)                        // a fixture in 9q9y, unsplit
    private val seattle = row("1010 10th St", 47.6062, -122.3321)                        // a fixture, cached, far away

    private val cupertino = city("Cupertino", 37.323, -122.0322, tileId = "9q9hr", tileIds = listOf("9q95", "9q9m"))
    private val sanFrancisco = city("San Francisco", 37.77493, -122.41942, tileId = "9q8yy", tileIds = listOf("9q8v", "9qbb", "9qc0"))
    private val modestoCity = city("Modesto", 37.6391, -120.9969, tileId = "9q9y", tileIds = listOf("9q9y", "9q9v"))

    // 9q9hr's eight, in the grid order geohashNeighbours gives them (9q9hq, Stevens Creek's, is the fourth), and
    // by distance from the town's point, the order they're started in (9q9hq first, 2.5 km; 9q9k8 last, 8 km;
    // checked with an independent haversine).
    private val aroundCupertino = listOf("9q9hn", "9q9hp", "9q9k0", "9q9hq", "9q9k2", "9q9hw", "9q9hx", "9q9k8")
    private val nearestFirst = listOf("9q9hq", "9q9hp", "9q9hn", "9q9k2", "9q9hx", "9q9hw", "9q9k0", "9q9k8")

    // 9q9h, 9q8y and 9q8z are split: only their children are in the manifest.
    private var manifest = setOf("9q9hr", "9q95", "9q9m", "9q8yy", "9q8yt", "9q8yw", "9q8yx", "9q8yv", "9q8yz",
        "9q8zj", "9q8zn", "9q8zp", "9q8v", "9qbb", "9qc0", "9q9y", "9q9v") + aroundCupertino
    private val searchedIn = mutableListOf<Set<String>>()
    private val goldenGate = city("Golden Gate Bridge", 37.8199, -122.4786, tileId = "9q8z", tileIds = emptyList())
        .copy(admin1Name = "San Francisco")
    private val eiffelTower = city("Eiffel Tower", 48.8584, 2.2945, tileId = "u09t", tileIds = emptyList()).copy(admin1Name = "Paris")
    private fun placeRow(text: String, place: CityResult) = GeocodingResult(
        text = text, lat = place.lat, lng = place.lng, resultType = "poi", confidence = 1.0,
        name = place.name, city = place.admin1Name, state = null, postcode = null, country = "US", address = null,
    )
    private var loadMs = 0L
    private val loaded = linkedSetOf<String>()
    private val rows = mutableListOf(infiniteLoop, torreAve, stevensCreek, oneMarket, inSfOwnCell, modesto, seattle)
    private val cached = mutableSetOf<GeocodingResult>(seattle)
    private val repo = mockk<GeocodingRepository>()

    @Before
    fun fake() {
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            listOf(cupertino, sanFrancisco, modestoCity).filter { it.name.equals(firstArg<String>().trim(), ignoreCase = true) }
        }
        coEvery { repo.lookupCityShardTiles(any(), any()) } returns emptyList()
        coEvery { repo.ensureTileLoadedById(any()) } coAnswers {
            val id = firstArg<String>()
            if (id in manifest) {
                delay(loadMs)
                loaded += id
                true
            } else {
                false
            }
        }
        coEvery { repo.ensureTilesLoadedByIds(any()) } coAnswers {
            val ids = firstArg<List<String>>().distinct().filter { it in manifest }
            for (four in ids.chunked(4)) {
                delay(loadMs)
                loaded += four
            }
            ids.size
        }
        coEvery { repo.ensureTileAndNeighborsLoaded(any(), any()) } returns 0
        coEvery { repo.ensureTileForCoordsLoaded(any(), any()) } returns false
        coEvery { repo.ensureTileForCoordsLoadedWithin(any(), any(), any()) } returns false
        coEvery { repo.fetchLandmarksAfterMiss() } returns Unit
        // As the SDK reads a query: every word of it in the row. The whole query, town and all ("Safeway, Cupertino"),
        // finds none of these rows, which carry no town; the words before the town do.
        coEvery { repo.search(any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            rows.filter { r ->
                val text = r.text.lowercase()
                words.all { it in text } && (r in cached || loaded.any { geohash(r.lat, r.lng, it.length) == it })
            }.sortedByDescending { it.confidence }.take(secondArg<Int>())
        }
        // A town's search reads the loaded tiles of its cells only: never the cached rows of elsewhere.
        coEvery { repo.searchIn(any(), any(), any(), any(), any()) } answers {
            val words = firstArg<String>().lowercase()
            val cells = arg<Set<String>>(4)
            searchedIn += cells
            rows.filter { r ->
                r.text.lowercase() in words &&
                    loaded.any { geohash(r.lat, r.lng, it.length) == it && cells.any { c -> it.startsWith(c) || c.startsWith(it) } }
            }.sortedByDescending { it.confidence }.take(secondArg<Int>())
        }
        // The landmark list as the SDK answers it: the town search's rule on the places' names, misspellings only
        // when asked.
        coEvery { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) } answers {
            val typed = firstArg<String>().trim().lowercase()
            val nearly = arg<Boolean>(4)
            when {
                typed == "golden gate bridge" -> listOf(goldenGate.copy(called = true, matchRank = 0u))
                typed.length >= 3 && "golden gate bridge".startsWith(typed) -> listOf(goldenGate.copy(matchRank = 2u))
                typed == "eifel tower" && nearly -> listOf(eiffelTower)
                else -> emptyList()
            }
        }
    }

    private fun inCupertinoAsTheCityWide() {
        // "Search all of Cupertino" from a map centred there: the city its centre reverse-geocodes to.
        coEvery { repo.reverseGeocode(any(), any()) } returns row("Stevens Creek Blvd", 37.323, -122.0322).copy(city = "Cupertino")
    }

    @Test
    fun `1 Infinite Loop, Cupertino is found in the town's own cell, which the index leaves out`() = runTest {
        val result = repo.smartSearch("1 Infinite Loop, Cupertino")
        assertEquals(listOf(infiniteLoop), result.addresses)
        assertEquals("Cupertino", result.scopedTo?.name)
        // Found in the town's own cell, so nothing more is spent: none of the eight around it.
        assertEquals(setOf("9q9hr", "9q95", "9q9m"), loaded.toSet())
    }

    @Test
    fun `a town out of an address is whole, and what is typed may not be`() = runTest {
        repo.smartSearch("1 Infinite Loop, Cupertino", focusLat = 37.3, focusLng = -122.0)
        coVerify { repo.searchCities("1 Infinite Loop, Cupertino", 6, 37.3, -122.0, true) }
        coVerify { repo.searchCities("Cupertino", 3, 37.3, -122.0, false) }
    }

    @Test
    fun `the whole city is the nearest town called that, whatever its size`() = runTest {
        inCupertinoAsTheCityWide()
        val bigger = city("Cupertino", 47.6, -122.3, tileId = "c23n", tileIds = listOf("c23n")).copy(population = 900_000, called = true)
        val nearer = city("Cupertino Hills", 37.3231, -122.0321, tileId = "9q9v", tileIds = listOf("9q9v"))
        coEvery { repo.searchCities("Cupertino", any(), any(), any(), false) } returns listOf(bigger, cupertino.copy(called = true), nearer)
        // Right on the Hills, which are only named after it.
        val result = repo.smartSearch("infinite loop", focusLat = 37.3231, focusLng = -122.0321, cityWide = true)
        assertEquals("Cupertino", result.scopedTo?.name)
        assertTrue("Cupertino's own tiles, not the bigger one's or the hills'", "9q9hr" in loaded && "c23n" !in loaded && "9q9v" !in loaded)
        // None is called that: the nearest.
        loaded.clear()
        coEvery { repo.searchCities("Cupertino", any(), any(), any(), false) } returns listOf(bigger.copy(called = false), nearer)
        repo.smartSearch("infinite loop", focusLat = 37.323, focusLng = -122.0322, cityWide = true)
        assertTrue("9q9v" in loaded && "c23n" !in loaded)
    }

    @Test
    fun `control, without the town's own cell in the manifest, nothing is found`() = runTest {
        manifest = manifest - "9q9hr"
        val result = repo.smartSearch("1 Infinite Loop, Cupertino")
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
        assertEquals("Cupertino", result.scopedTo?.name)
    }

    @Test
    fun `10800 Torre Avenue is in the town's own cell, found by the first search with nothing widened`() = runTest {
        val result = repo.smartSearch("10800 Torre Avenue, Cupertino", allowMeteredTileLoad = false)
        assertEquals(listOf(torreAve), result.addresses)
        assertEquals(setOf("9q9hr", "9q95", "9q9m"), loaded.toSet())
    }

    @Test
    fun `21810 Stevens Creek Boulevard on a metered network, a miss in the town's own cell widens to the one beside it, within the window`() = runTest {
        loadMs = 1_000
        val start = currentTime
        val result = repo.smartSearch("21810 Stevens Creek Boulevard, Cupertino", allowMeteredTileLoad = false)
        assertEquals(listOf(stevensCreek), result.addresses)
        // The eight, nearest the town's point first: Stevens Creek's 9q9hq, 2.5 km away, before 9q9k8, 8 km.
        assertEquals(nearestFirst, loaded.filter { it in aroundCupertino })
        // The town's own and its two index tiles at once (1 s), then the eight around it, four at a time (2 s).
        assertEquals(3_000L, currentTime - start)
    }

    @Test
    fun `on a slow network the window holds, the nearest cells first, none starting after it`() = runTest {
        loadMs = 11_000
        val start = currentTime
        val result = repo.smartSearch("21810 Stevens Creek Boulevard, Cupertino", allowMeteredTileLoad = false)
        // The four nearest start at once and run to their end at 11 s, past the 10 s window; the other four,
        // whose turn comes only then, never start.
        assertEquals(nearestFirst.take(4).toSet(), loaded.intersect(aroundCupertino.toSet()))
        assertEquals("Stevens Creek's cell is the nearest, so found even here", listOf(stevensCreek), result.addresses)
        assertEquals("the town's tiles (11 s), then one round of the eight", 22_000L, currentTime - start)
    }

    @Test
    fun `the town's own cell and its index tiles load at once`() = runTest {
        loadMs = 1_000
        val start = currentTime
        assertEquals(listOf(infiniteLoop), repo.smartSearch("1 Infinite Loop, Cupertino").addresses)
        assertEquals(setOf("9q9hr", "9q95", "9q9m"), loaded.toSet())
        assertEquals("one load's time for the three, not three", 1_000L, currentTime - start)
    }

    @Test
    fun `an SF street in the town's own split cell, and 1 Market Street in the cell beside it`() = runTest {
        assertEquals(listOf(inSfOwnCell), repo.smartSearch("Fixture Street, San Francisco").addresses)
        assertTrue("found in SF's own child: none of the eight", "9q8zn" !in loaded)
        assertEquals(listOf(oneMarket), repo.smartSearch("1 Market Street, San Francisco").addresses)
        assertTrue("9q8zn" in loaded)
    }

    @Test
    fun `a town whose own cell isn't split is searched in its base cell, and a far namesake stays out`() = runTest {
        val result = repo.smartSearch("1010 10th St, Modesto")
        assertEquals("the Modesto row, not the cached Seattle one", listOf(modesto), result.addresses)
        assertTrue("its own cell at precision 4, the base", "9q9y" in loaded)
    }

    @Test
    fun `the town's cell comes from its point through the manifest, else its stored id`() = runTest {
        // The point resolves at precision 5 (9q9h is split): no precision-4 tile was asked for at all.
        repo.smartSearch("1 Infinite Loop, Cupertino")
        assertTrue("9q9h" !in loaded && "9q9hr" in loaded)
        // A point the manifest holds nothing at: the cities index's stored id is loaded instead.
        loaded.clear()
        val elsewhere = city("Cupertino", 10.0, 10.0, tileId = "9q9hr", tileIds = listOf("9q95", "9q9m"))
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("cupertino", true)) listOf(elsewhere) else emptyList()
        }
        assertEquals(listOf(infiniteLoop), repo.smartSearch("1 Infinite Loop, Cupertino").addresses)
        assertTrue("9q9hr" in loaded)
    }

    @Test
    fun `a stale stored id is followed, the manifest's tile at the town's point is the one loaded`() = runTest {
        // The index was made before 9q9h was split, so its stored id is the parent, which the
        // manifest doesn't have.
        val beforeTheSplit = city("Cupertino", 37.323, -122.0322, tileId = "9q9h", tileIds = listOf("9q95", "9q9m"))
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("cupertino", true)) listOf(beforeTheSplit) else emptyList()
        }
        assertEquals(listOf(infiniteLoop), repo.smartSearch("1 Infinite Loop, Cupertino").addresses)
        assertTrue("9q9hr" in loaded)
    }

    @Test
    fun `a chain's stores cached elsewhere don't crowd the town's one out before the town's filter`() = runTest {
        // Thirty Safeways the device has cached from Seattle, each a surer match than Cupertino's own.
        val elsewhere = (1..30).map { row("Safeway", 47.6 + it * 0.001, -122.33).copy(confidence = 2.0) }
        val own = row("Safeway", 37.3319, -122.0301)                                  // in 9q9hr
        rows += elsewhere + own
        cached += elsewhere
        assertEquals(listOf(own), repo.smartSearch("Safeway, Cupertino").addresses)
    }

    @Test
    fun `the whole city searches the city's own cell too, by the same rule`() = runTest {
        inCupertinoAsTheCityWide()
        val result = repo.smartSearch("1 Infinite Loop", focusLat = 37.323, focusLng = -122.0322, cityWide = true)
        assertEquals("the Cupertino row, and not the cached Seattle one", listOf(infiniteLoop), result.addresses)
        assertEquals("Cupertino", result.scopedTo?.name)
        assertEquals(setOf("9q9hr", "9q95", "9q9m"), loaded.toSet())
    }

    @Test
    fun `the whole city widens to the cells beside its own on a miss, within the window`() = runTest {
        inCupertinoAsTheCityWide()
        loadMs = 1_000
        val start = currentTime
        val result = repo.smartSearch("21810 Stevens Creek Boulevard", focusLat = 37.323, focusLng = -122.0322, cityWide = true)
        assertEquals(listOf(stevensCreek), result.addresses)
        assertTrue("took ${currentTime - start} ms", currentTime - start <= 3_000 + 10_000)
    }

    @Test
    fun `control, the whole city without its own cell finds nothing`() = runTest {
        manifest = manifest - "9q9hr"
        inCupertinoAsTheCityWide()
        val result = repo.smartSearch("1 Infinite Loop", focusLat = 37.323, focusLng = -122.0322, cityWide = true)
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
        assertEquals("Cupertino", result.scopedTo?.name)
    }

    @Test
    fun `a well-known place is found before the words are read as an address in a town`() = runTest {
        val bridge = listOf(placeRow("Golden Gate Bridge, San Francisco", goldenGate))
        assertEquals(bridge, repo.smartSearch("golden gate bridge").addresses)
        assertEquals("while typing it", bridge, repo.smartSearch("golden gate bri").addresses)
        coVerify(exactly = 0) { repo.searchCities("golden", any(), any(), any(), any()) }
        coVerify(exactly = 0) { repo.searchIn(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a place nearly called it comes only when nothing else is found`() = runTest {
        assertEquals(listOf(placeRow("Eiffel Tower, Paris", eiffelTower)), repo.smartSearch("eifel tower").addresses)
        assertEquals(emptyList<GeocodingResult>(), repo.smartSearch("eifel tower, cupertino").addresses)
    }

    @Test
    fun `the landmark list is downloaded only where the town's tiles may be`() = runTest {
        repo.smartSearch("golden gate bridge", allowMeteredTileLoad = false)
        coVerify { repo.searchLandmarks("golden gate bridge", any(), any(), any(), false, download = false) }
        coVerify(exactly = 0) { repo.searchLandmarks(any(), any(), any(), any(), any(), download = true) }
    }

    @Test
    fun `an address is not taken for a well-known place`() = runTest {
        repo.smartSearch("1 Infinite Loop, Cupertino")
        coVerify(exactly = 0) { repo.searchLandmarks(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a query names a place outright only by its name or by typing into it`() {
        val bridge = goldenGate.copy(matchRank = 2u)
        val center = city("Home Depot Center", 33.864, -118.261, tileId = "9q5b", tileIds = emptyList()).copy(matchRank = 2u)
        val roastery = city("Starbucks Reserve Roastery", 47.614, -122.328, tileId = "c23n", tileIds = emptyList()).copy(matchRank = 2u)
        val champs = city("Avenue des Champs-Élysées", 48.8698, 2.3078, tileId = "u09w", tileIds = emptyList())
            .copy(name = "Champs-Élysées", asciiName = "Champs-Elysees", matchRank = 2u)
        assertTrue(namesLandmark("golden gate bridge", goldenGate.copy(called = true, matchRank = 0u)))
        assertTrue(namesLandmark("golden gate bridge san francisco", goldenGate.copy(matchRank = 1u)))
        assertTrue(namesLandmark("golden gate bri", bridge))
        assertTrue(namesLandmark("champs ely", champs))
        assertTrue(!namesLandmark("golden gate", bridge) && startsLandmark("golden gate", bridge))
        assertTrue(!namesLandmark("golden gate b", bridge))
        assertTrue(!namesLandmark("golden", bridge))
        assertTrue(!namesLandmark("home depot", center))
        assertTrue(!namesLandmark("starbucks modesto", roastery) && !startsLandmark("starbucks modesto", roastery))
    }

    @Test
    fun `a town's search reads its own cells`() = runTest {
        assertEquals(listOf(infiniteLoop), repo.smartSearch("1 Infinite Loop, Cupertino").addresses)
        assertEquals(listOf(setOf("9q9hr", "9q95", "9q9m")), searchedIn)
    }

    @Test
    fun `an address not in the first town of its name is looked for in the next`() = runTest {
        // Both called what was typed, Roma, TX first (searched from Texas), Rome standing as well; Roma in Lesotho
        // does not (the lists' answer from Modesto: 1.63, 2.37, -0.08).
        val romaTexas = city("Roma", 26.4053, -99.0159, tileId = "9u9w", tileIds = listOf("9u9w")).copy(called = true, standing = 3.0)
        val rome = city("Roma", 41.8919, 12.5113, tileId = "sr2y", tileIds = listOf("sr2y")).copy(called = true, standing = 1.8)
        val lesotho = city("Roma", -29.4467, 27.7181, tileId = "kdg8", tileIds = listOf("kdg8")).copy(called = true, standing = -0.08)
        val colosseum = row("1 Piazza del Colosseo", 41.8902, 12.4922)
        rows += colosseum
        manifest = manifest + setOf("9u9w", "sr2y")
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("roma", ignoreCase = true)) listOf(romaTexas, rome.copy(geonameId = 3169070)) else emptyList()
        }
        val result = repo.smartSearch("1 piazza del colosseo, roma")
        assertEquals(listOf(colosseum), result.addresses)
        assertTrue("both towns tried: $loaded", "9u9w" in loaded && "sr2y" in loaded)

        // A namesake that does not stand is never searched.
        loaded.clear()
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("roma", ignoreCase = true)) listOf(romaTexas, lesotho.copy(geonameId = 932505)) else emptyList()
        }
        assertEquals(emptyList<GeocodingResult>(), repo.smartSearch("1 piazza del colosseo, roma").addresses)
        assertTrue("Lesotho's not tried: $loaded", "kdg8" !in loaded)
    }

    /** Found in neither town of its name, the address is said not to be in the first: the town most likely meant. */
    @Test
    fun `an address in neither town of its name is not found in the first, not the namesake`() = runTest {
        val romaTexas = city("Roma", 26.4053, -99.0159, tileId = "9u9w", tileIds = listOf("9u9w"))
            .copy(called = true, standing = 3.0, admin1 = "TX")
        val rome = city("Roma", 41.8919, 12.5113, tileId = "sr2y", tileIds = listOf("sr2y"))
            .copy(called = true, standing = 1.8, countryCode = "IT", admin1 = "07", geonameId = 3169070)
        manifest = manifest + setOf("9u9w", "sr2y")
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            if (firstArg<String>().trim().equals("roma", ignoreCase = true)) listOf(romaTexas, rome) else emptyList()
        }
        val result = repo.smartSearch("1 piazza nowhere, roma")
        assertEquals(emptyList<GeocodingResult>(), result.addresses)
        assertTrue("both towns tried: $loaded", "9u9w" in loaded && "sr2y" in loaded)
        assertEquals(SmartSearchScope("Roma", "TX", "US"), result.scopedTo)
    }

    /** A search that finds nothing asks for the lists of well-known places in the background; one that finds something doesn't. */
    @Test
    fun `a search that finds nothing asks for the well-known places`() = runTest {
        assertTrue(repo.smartSearch("zzqx nowhere at all").addresses.isEmpty())
        coVerify(exactly = 1) { repo.fetchLandmarksAfterMiss() }
        assertTrue(repo.smartSearch("1 Infinite Loop, Cupertino").addresses.isNotEmpty())
        coVerify(exactly = 1) { repo.fetchLandmarksAfterMiss() }
    }

    /** On a metered network the area on the map is searched too, its files no larger than METERED_AREA_BYTES a part. */
    @Test
    fun `on a metered network the area on the map loads within the limit`() = runTest {
        val sacramento = SearchArea(south = 38.4, west = -121.7, north = 38.7, east = -121.3)
        repo.smartSearch("starbucks", focusLat = 38.58, focusLng = -121.49, area = sacramento, allowMeteredTileLoad = false)
        coVerify { repo.ensureTileForCoordsLoadedWithin(38.58, -121.49, METERED_AREA_BYTES) }
        coVerify(exactly = 0) { repo.ensureTileForCoordsLoaded(any(), any()) }
        repo.smartSearch("starbucks", focusLat = 38.58, focusLng = -121.49, area = sacramento)
        coVerify { repo.ensureTileForCoordsLoaded(38.58, -121.49) }
    }

    @Test
    fun `a postcode places the query as a town would`() = runTest {
        // The map on Sacramento; the SDK kept the Starbucks of 95354, in Modesto, for "starbucks 95354".
        val sacramento = SearchArea(south = 38.4, west = -121.7, north = 38.7, east = -121.3)
        val starbucks = row("Starbucks, Modesto", 37.6391, -120.9969).copy(resultType = "poi", postcode = "95354")
        coEvery { repo.search("starbucks 95354", any(), any(), any()) } returns listOf(starbucks)
        coEvery { repo.search("starbucks", any(), any(), any()) } returns listOf(starbucks)
        assertEquals(listOf(starbucks), repo.smartSearch("starbucks 95354", focusLat = 38.58, focusLng = -121.49, area = sacramento).addresses)
        assertTrue("without one, what is on the map", repo.smartSearch("starbucks", focusLat = 38.58, focusLng = -121.49, area = sacramento, allowMeteredTileLoad = false).addresses.isEmpty())
        assertTrue(namesPostcode("1315 10th street, sacramento, ca 95814"))
        assertTrue(!namesPostcode("95354 starbucks") && !namesPostcode("1315 10th st") && !namesPostcode("starbucks 953540"))
    }

    // A town written first, and one after a street and its house number (the web's smartSearch.towns.test.ts alike).
    private fun reading(name: String, lat: Double, lng: Double, cell: String, called: Boolean, rank: UInt, standing: Double, shard: Boolean) =
        city(name, lat, lng, tileId = cell, tileIds = listOf(cell)).copy(called = called, matchRank = rank, standing = standing, hasShard = shard)

    private val sacramentoCity = reading("Sacramento", 38.5816, -121.4944, "9qce", true, 0u, 4.66, true)
    private val capitolaCity = reading("Capitola", 36.9741, -121.9530, "9q96", false, 2u, 2.95, true)
    private val modestoShard = reading("Modesto", 37.6391, -120.9969, "9q9y", true, 0u, 6.3, true)
    private val homeCity = reading("Home", 47.27, -122.76, "c22s", true, 0u, 1.1, false)
    // "berln" is nearly Berlin: the town search's misspelling answer, not called that.
    private val berlinNearly = reading("Berlin", 52.52, 13.405, "u33d", false, 4u, 2.58, true)
    private val berlinCalled = reading("Berlin", 52.52, 13.405, "u33d", true, 0u, 2.58, false)
    private val barCity = reading("Bar", 42.0931, 19.1003, "srmx", true, 0u, 0.1, true)

    /** The towns the town search gives for a word, and the words each town's address index holds. */
    private fun readings(towns: Map<String, CityResult>, indexed: Map<String, List<String>>) {
        manifest = manifest + setOf("9qce", "9q96", "c22s", "u33d", "srmx")
        rows += listOf(
            row("Capitol", 38.5766, -121.4934), row("Sacramento", 36.9720, -121.9500), row("Starbucks", 37.6400, -120.9950),
            row("Unter den Linden 77", 52.5163, 13.3805),
        )
        coEvery { repo.searchCities(any(), any(), any(), any(), any()) } answers {
            listOfNotNull(towns[firstArg<String>().trim().lowercase()])
        }
        coEvery { repo.lookupCityShardTiles(any(), any()) } answers {
            val town = towns.values.firstOrNull { it.geonameId == firstArg<Long>() }
            val term = secondArg<String>().lowercase()
            if (town != null && indexed[town.name].orEmpty().any { it in term }) listOf(town.tileId) else emptyList()
        }
    }

    private val californiaMd = reading("California", 38.30, -76.51, "dqbv", true, 0u, 1.2, true)

    /** The last of three parts is a town only when one is called it, stands, and holds the street (the web's alike). */
    @Test
    fun `the last part is a town called it whose index holds the street`() = runTest {
        readings(mapOf("california" to californiaMd, "sacramento" to sacramentoCity), emptyMap())
        manifest = manifest + "dqbv"
        repo.smartSearch("1315 10th street, sacramento, california")
        assertTrue("California, MD untouched: $loaded", "dqbv" !in loaded)
        assertTrue("Sacramento searched: $loaded", "9qce" in loaded)
        loaded.clear()
        readings(mapOf("california" to californiaMd, "sacramento" to sacramentoCity), mapOf("California" to listOf("10th street")))
        repo.smartSearch("1315 10th street, sacramento, california")
        assertTrue("its index holds the street: $loaded", "dqbv" in loaded)
    }

    @Test
    fun `sacramento capitol is searched in Sacramento, whose index holds a capitol, before Capitola`() = runTest {
        readings(mapOf("capitol" to capitolaCity, "sacramento" to sacramentoCity), mapOf("Sacramento" to listOf("capitol"), "Capitola" to listOf("sacramento")))
        val result = repo.smartSearch("sacramento capitol")
        assertEquals("Sacramento", result.scopedTo?.name)
        assertTrue("Capitola untouched: $loaded", "9q96" !in loaded)
    }

    @Test
    fun `modesto starbucks is searched in Modesto, as no town is called starbucks`() = runTest {
        readings(mapOf("modesto" to modestoShard), mapOf("Modesto" to listOf("starbucks")))
        assertEquals("Modesto", repo.smartSearch("modesto starbucks").scopedTo?.name)
    }

    @Test
    fun `a town called the last word comes first, the one written first after it`() = runTest {
        readings(mapOf("sacramento" to sacramentoCity, "modesto" to modestoShard), mapOf("Modesto" to listOf("sacramento")))
        repo.smartSearch("modesto sacramento")
        assertEquals(listOf("9qce", "9q9y"), loaded.filter { it in setOf("9qce", "9q9y") })
    }

    @Test
    fun `home depot never searches Home, WA, whose index there is none of`() = runTest {
        readings(mapOf("home" to homeCity), emptyMap())
        repo.smartSearch("home depot")
        assertTrue("$loaded", "c22s" !in loaded)
    }

    @Test
    fun `a town written first whose index lacks the rest is not searched`() = runTest {
        readings(mapOf("modesto" to modestoShard), mapOf("Modesto" to listOf("walmart")))
        repo.smartSearch("modesto starbucks")
        assertTrue("$loaded", "9q9y" !in loaded)
    }

    @Test
    fun `a misspelt town after the house number is searched when its index holds the street`() = runTest {
        readings(mapOf("berln" to berlinNearly), mapOf("Berlin" to listOf("unter den linden")))
        assertEquals("Berlin", repo.smartSearch("unter den linden 77 berln").scopedTo?.name)
        loaded.clear()
        readings(mapOf("berln" to berlinNearly), emptyMap())
        repo.smartSearch("unter den linden 77 berln")
        assertTrue("$loaded", "u33d" !in loaded)
    }

    @Test
    fun `a town called the word after the house number, and standing, is searched without asking its index`() = runTest {
        readings(mapOf("berlin" to berlinCalled), emptyMap())
        repo.smartSearch("Kurfurstendamm 231 Berlin")
        assertTrue("$loaded", "u33d" in loaded)
    }

    @Test
    fun `studio 54 bar never searches Bar, Montenegro, which stands too low and holds no studio`() = runTest {
        readings(mapOf("bar" to barCity), emptyMap())
        repo.smartSearch("studio 54 bar")
        assertTrue("$loaded", "srmx" !in loaded)
        readings(mapOf("bar" to barCity), mapOf("Bar" to listOf("studio")))
        repo.smartSearch("studio 54 bar")
        assertTrue("$loaded", "srmx" in loaded)
    }

    @Test
    fun `sacramento capitol puts the California State Capitol first, a well-known place in the town`() = runTest {
        readings(mapOf("capitol" to capitolaCity, "sacramento" to sacramentoCity), mapOf("Sacramento" to listOf("capitol")))
        rows += row("Capitol", 38.5797, -121.4985)
        // The landmark search answers by the town search's rule, from anywhere: in the town and called that, in
        // Washington, and in the town but called something else.
        coEvery { repo.landmarksIn(any(), any(), any(), any()) } answers {
            listOf(
                city("California State Capitol", 38.5767, -121.4936, tileId = "", tileIds = emptyList()).copy(population = 13200, admin1Name = "Sacramento"),
                city("United States Capitol", 38.8899, -77.0091, tileId = "", tileIds = emptyList()).copy(population = 90000, admin1Name = "Washington"),
                city("Golden 1 Center", 38.5802, -121.4997, tileId = "", tileIds = emptyList()).copy(population = 20000, admin1Name = "Sacramento"),
            )
        }
        val result = repo.smartSearch("sacramento capitol")
        assertEquals("Sacramento", result.scopedTo?.name)
        // The town's row at the Capitol (readings' "Capitol", 38.5766) is the well-known place, before the one nearer
        // the town's point (38.5797).
        assertEquals(listOf(38.5766, 38.5797), result.addresses.take(2).map { it.lat })
        assertTrue("${result.addresses}", result.addresses.none { it.text.startsWith("United States Capitol") || it.text.startsWith("Golden 1") })
        coVerify { repo.landmarksIn("capitol", sacramentoCity.lat, sacramentoCity.lng, any()) }
    }

    @Test
    fun `an address asks for no well-known place`() = runTest {
        repo.smartSearch("1 Infinite Loop, Cupertino")
        coVerify(exactly = 0) { repo.landmarksIn(any(), any(), any(), any()) }
    }
}
