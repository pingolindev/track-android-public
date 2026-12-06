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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the two behaviours the map search sheet depends on:
 *
 *  1. Cancellation is NOT swallowed. `smartSearch` uses a
 *     cancellation-transparent helper: `runCatching` catches
 *     `Throwable`, so a dismissed sheet's coroutine would run on and
 *     fire `onProgress` against a torn-down binding (an NPE that crashes
 *     the app).
 *  2. The viewport clamp geometry: what "only what's on screen" means.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SmartSearchTest {

    // ---- 1. cancellation transparency -------------------------------------

    /**
     * Mirrors the exact shape of a `smartSearch` stage: a cancellable
     * repository call, then a UI callback.
     */
    @Test
    fun `cancellation-transparent catching stops the coroutine at the callback`() = runTest {
        val progress = mutableListOf<String>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        val job = scope.launch {
            catchingLikeSmartSearch { withContext(Dispatchers.IO) { delay(10_000); "hit" } }
            progress += "onProgress fired"
        }

        repeat(3) { yield() }
        job.cancel()
        job.join()

        assertTrue(
            "onProgress must NOT fire after the caller's scope was cancelled",
            progress.isEmpty(),
        )
    }

    /**
     * Positive control: the same shape with stdlib `runCatching` still lets
     * execution through. Without this the test above would pass even if the
     * helper silently stopped running the block at all.
     */
    @Test
    fun `positive control - stdlib runCatching does swallow the cancellation`() = runTest {
        val progress = mutableListOf<String>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        val job = scope.launch {
            runCatching { withContext(Dispatchers.IO) { delay(10_000); "hit" } }
            progress += "onProgress fired"
        }

        repeat(3) { yield() }
        job.cancel()
        job.join()

        assertEquals(listOf("onProgress fired"), progress)
    }

    /** Genuine I/O failures must still be swallowed, not propagated. */
    @Test
    fun `catching still absorbs a real failure`() {
        val r = catchingLikeSmartSearch<String> { error("tile fetch exploded") }
        assertTrue(r.isFailure)
    }

    /** Local mirror of SmartSearch.kt's private `catching`. */
    private inline fun <T> catchingLikeSmartSearch(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (c: kotlin.coroutines.cancellation.CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }

    // ---- 2. viewport clamp geometry ---------------------------------------

    @Test
    fun `contains accepts inside and rejects outside`() {
        val area = SearchArea(south = 37.0, west = -122.0, north = 38.0, east = -121.0)
        assertTrue(area.contains(37.5, -121.5))
        assertFalse("north of the box", area.contains(39.0, -121.5))
        assertFalse("west of the box", area.contains(37.5, -123.0))
    }

    /** A box wrapping past ±180 is the union of two spans, not the gap. */
    @Test
    fun `contains handles an antimeridian-crossing box`() {
        val area = SearchArea(south = -20.0, west = 170.0, north = -15.0, east = -170.0)
        assertTrue("just west of the line", area.contains(-17.0, 175.0))
        assertTrue("just east of the line", area.contains(-17.0, -175.0))
        assertFalse("the far side of the planet is NOT inside", area.contains(-17.0, 0.0))
    }

    @Test
    fun `viewport is padded outwards`() {
        val raw = searchAreaFromViewport(south = 37.0, west = -122.0, north = 38.0, east = -121.0)
        assertTrue("south edge extends below the viewport", raw.south < 37.0)
        assertTrue("north edge extends above the viewport", raw.north > 38.0)
        assertTrue("west edge extends left of the viewport", raw.west < -122.0)
        assertTrue("east edge extends right of the viewport", raw.east > -121.0)
    }

    /**
     * Street-level zoom: a ~100 m viewport must still search its
     * neighbourhood, or "starbucks" while zoomed into one block finds nothing.
     */
    @Test
    fun `a tight zoom is floored to a usable radius`() {
        val area = searchAreaFromViewport(
            south = 37.7745,
            west = -122.4195,
            north = 37.7755,
            east = -122.4185,
        )
        // ~2 km floor on the half-span => ~1.5 km away is still inside.
        assertTrue("1.4 km north stays inside", area.contains(37.7875, -122.4190))
        assertFalse("10 km north is outside", area.contains(37.8650, -122.4190))
    }

    /** A world-spanning view must not wrap into a box that excludes everything. */
    @Test
    fun `a whole-world viewport contains every longitude`() {
        val area = searchAreaFromViewport(south = -80.0, west = -180.0, north = 80.0, east = 180.0)
        assertTrue(area.contains(0.0, 0.0))
        assertTrue(area.contains(0.0, 179.0))
        assertTrue(area.contains(0.0, -179.0))
    }

    /** Near the pole cos(lat)→0; the box must stay finite rather than blow up. */
    @Test
    fun `a polar viewport produces a finite box`() {
        val area = searchAreaFromViewport(south = 89.0, west = -1.0, north = 89.5, east = 1.0)
        assertTrue(area.north.isFinite() && area.south.isFinite())
        assertTrue(area.east.isFinite() && area.west.isFinite())
        assertTrue(area.north <= 90.0)
    }

    // ---- candidate peeling ------------------------------------------

    @Test
    fun `comma query peels the city hint`() {
        val candidates = buildSmartCandidates("1 main street, austin, tx")
        assertEquals("1 main street", candidates.first().address)
        assertTrue(candidates.any { it.hint == "austin tx" })
        assertTrue("bare city must remain reachable", candidates.any { it.hint == "austin" })
    }

    // ---- an IME's comma ------------------------------------------------------

    @Test
    fun `an IME's comma peels the city hint as an ASCII one does`() {
        // Ideographic (U+3001), fullwidth (U+FF0C) and halfwidth ideographic (U+FF64).
        for ((query, address, city) in listOf(
            Triple("東京タワー、東京", "東京タワー", "東京"),
            Triple("上海中心，上海", "上海中心", "上海"),
            Triple("ソウルタワー､ソウル", "ソウルタワー", "ソウル"),
        )) {
            val candidates = buildSmartCandidates(query)
            assertEquals(query, address, candidates.first().address)
            assertTrue(query, candidates.any { it.hint == city })
        }
    }

    @Test
    fun `only an IME's comma is read as a comma`() {
        assertEquals("1 main street, austin, tx", normalizeQueryCommas("1 main street, austin, tx"))
        assertEquals("a,b,c,d", normalizeQueryCommas("a、b，c､d"))
        // The full stop and the middle dot an IME types are not commas.
        assertEquals("東京。駅・前", normalizeQueryCommas("東京。駅・前"))
    }

    @Test
    fun `the whole search reads the query with an IME's comma as a comma`() {
        // smartSearch needs the geocoder; every comma read in it starts from this q.
        val src = java.io.File("src/main/java/com/pingolin/track/domain/repository/SmartSearch.kt").readText()
        assertTrue(src.contains("    val q = normalizeQueryCommas(query).trim()\n"))
        assertTrue(src.contains("            val ranked = rankScopedResults(scoped, q, top.lat, top.lng, known, top.name, addressPart)\n"))
    }

    // ---- corroboration of positional guesses -------------------------------

    /** [standing]: its size against its distance; 3 is a town of some size, near enough. [matchRank]: 0 called the word, 2 a name begins with it or is it. */
    private fun city(name: String, called: Boolean = false, standing: Double = 3.0, matchRank: UInt = if (called) 0u else 2u) =
        uniffi.pingolin_mobile.CityResult(
            geonameId = 1L, name = name, asciiName = name, countryCode = "US",
            admin1 = "", population = 1000L, lat = 0.0, lng = 0.0,
            tileId = "", tileIds = emptyList(), hasShard = false, called = called, matchRank = matchRank, standing = standing,
        )

    private fun candidateFor(query: String, hint: String) =
        buildSmartCandidates(query).first { it.hint == hint }

    /**
     * Only the second-to-last token of a whitespace query is a guess. A comma is
     * the user telling us where the address stops, and "<thing> <city>" is the
     * natural two-token shape: both are taken at face value, which is what keeps
     * alias inputs like "starbucks nyc" working (nyc resolves via alt_names, so
     * the city's own name is "New York City" and an exact-name rule would reject
     * it).
     */
    /** No town is called "ct": "main ct" searched a place called CT 0014 in Montréal, and "north way" Waycross. The web's rule. */
    @Test
    fun `a street word or a single letter is no town`() {
        for (query in listOf("main ct", "north way", "elm st", "845 i st", "oak dr n", "1 rue", "austin tx", "3 Rue")) {
            assertEquals(query, emptyList<SmartCandidate>(), buildSmartCandidates(query))
        }
        // A town is still one, and so is a name that only has a street word in it; of two words, the first too, as a
        // town written first.
        assertEquals(listOf("austin", "starbucks"), buildSmartCandidates("starbucks austin").map { it.hint })
        assertEquals(listOf("ely", "pizza"), buildSmartCandidates("pizza ely").map { it.hint })
        assertEquals(listOf("del corso", "del"), buildSmartCandidates("via del corso").map { it.hint })
        assertEquals("two characters are a name", listOf("東京"), buildSmartCandidates("東京タワー 東京").map { it.hint })
        assertEquals("a single letter outside a to z is not an address's", listOf("東 京"), buildSmartCandidates("タワー 東 京").map { it.hint }.take(1))
        assertTrue(buildSmartCandidates("1 main st springfield illinois").any { it.hint == "springfield" })
        assertTrue(buildSmartCandidates("10 downing st, london").any { it.hint == "london" })
        assertTrue(buildSmartCandidates("pizza st petersburg").any { it.hint == "st petersburg" })
    }

    @Test
    fun `a one-word town read from where it stands is a guess`() {
        assertTrue(candidateFor("pinks hot dogs", "hot").isPositionalGuess)
        assertTrue(candidateFor("Modesto High School", "Modesto").isPositionalGuess)
        assertTrue(candidateFor("the white horse london", "london").isPositionalGuess)
        assertTrue(candidateFor("starbucks austin tx", "austin").isPositionalGuess)
        assertFalse(candidateFor("pinks hot dogs", "hot dogs").isPositionalGuess)
        assertFalse(candidateFor("350 5th ave, nyc", "nyc").isPositionalGuess)
        assertFalse(candidateFor("starbucks nyc", "nyc").isPositionalGuess)
        // A postcode, a road type or a house number says where the town is.
        assertFalse(candidateFor("coffee nyc 10001", "nyc").isPositionalGuess)
        assertFalse(candidateFor("1010 10th st modesto", "modesto").isPositionalGuess)
        assertFalse(candidateFor("900 e 11th austin", "austin").isPositionalGuess)
    }

    /**
     * The central case. "hot" is a real prefix of the real city Hot Springs, so
     * the index alone cannot reject it: nothing in the cities data distinguishes
     * a hot dog from a town. A one-word guess must name a city.
     */
    @Test
    fun `a guess that merely prefixes or contains the city name is rejected`() {
        val c = candidateFor("pinks hot dogs", "hot")
        assertFalse(cityCorroborates(city("Hot Springs"), c))
        assertFalse(cityCorroborates(city("Desert Hot Springs"), c))
        assertFalse(cityCorroborates(city("Ulanhot"), c))
    }

    /**
     * The rescue this candidate exists for must keep working: a full state NAME
     * does not index (only the code does), so the bare token is the only thing
     * that resolves this query.
     */
    @Test
    fun `a guess that names the city outright is accepted`() {
        val c = candidateFor("1 main st springfield illinois", "springfield")
        assertTrue(c.isPositionalGuess)
        // The SDK says which towns are called the hint, accents and other languages included.
        assertTrue(cityCorroborates(city("Springfield", called = true), c))
        assertTrue(cityCorroborates(city("Munich", called = true), candidateFor("1 marienplatz münchen bayern", "münchen")))
        assertFalse(cityCorroborates(city("Springfield Gardens"), c))
    }

    /**
     * Called the word is not enough: "pinks hot dogs" took Hot, in Albania (1,473 people, 10,000 km from
     * Modesto), for a town. A guess's town has to stand at GUESS_FLOOR: as many people as it is km away
     * at home, ten times as many abroad.
     */
    @Test
    fun `a guess's town has to be one the person could mean`() {
        val hot = candidateFor("pinks hot dogs", "hot")
        assertFalse(cityCorroborates(city("Hot", called = true, standing = -0.84), hot))
        assertFalse(cityCorroborates(city("Hot", called = true, standing = 0.99), hot))
        assertTrue(cityCorroborates(city("Hot", called = true, standing = TOWN_FLOOR), hot))
        assertFalse("a name that begins with it is no guess's", cityCorroborates(city("Hot Springs", standing = 5.0), hot))
        assertEquals(1.0, TOWN_FLOOR, 0.0)
        // A town the query marks is never questioned, however far or small.
        assertTrue(cityCorroborates(city("Modesto", standing = -5.0, matchRank = 4u), candidateFor("1010 10th st modesto", "modesto")))
    }

    /** "home depot modesto" tried Home, WA before Modesto: guesses go best-placed first. */
    @Test
    fun `the guesses are searched the best-placed first`() {
        val candidates = buildSmartCandidates("home depot modesto")
        fun guess(hint: String) = candidates.first { it.hint == hint && it.isPositionalGuess }
        val picked = pickGuesses(
            listOf(
                guess("home") to city("Home", called = true, standing = 1.1),
                guess("depot") to city("Depot Hill", called = false, standing = -0.9),
                guess("modesto") to city("Modesto", called = true, standing = 6.34),
            ),
        )
        assertEquals(listOf("Modesto", "Home"), picked.map { it.second.name })
        // Ties keep the rule's order; no town, or one below the floor, is no guess.
        val a = guess("home")
        val b = guess("modesto")
        assertEquals(
            listOf("A", "B"),
            pickGuesses(listOf(a to city("A", true, 2.0), b to city("B", true, 2.0), a to null, b to city("C", true, 0.5))).map { it.second.name },
        )
    }

    /** The guesses are looked up and tried only after every town the query marks. */
    @Test
    fun `the towns the query marks come before any guess`() {
        val src = java.io.File("src/main/java/com/pingolin/track/domain/repository/SmartSearch.kt").readText()
        assertTrue(src.contains("    val placed = candidates.filter { !it.isPositionalGuess }\n"))
        assertTrue(src.contains("            val town = townFor(candidate)?.takeIf { townMeant(it, candidate) }\n"))
        assertTrue(src.contains("pickGuesses(candidates.filter { it.isPositionalGuess }.map { it to townFor(it) })"))
        assertTrue(src.contains("        val (candidate, top) = nextAttempt() ?: break\n"))
        assertFalse(src.contains("for (candidate in candidates) {"))
    }

    /**
     * The last of two words is only placed: "pink salon" searched Salon in India and "corner store"
     * Štore in Slovenia. It has to be called the word, or have a name that begins with it or is it,
     * and stand at TOWN_FLOOR; a nickname is such a name (NYC for "nyc").
     */
    @Test
    fun `a plain town has to be one the person could mean`() {
        val nyc = candidateFor("starbucks nyc", "nyc")
        assertEquals(HintKind.PLAIN, nyc.kind)
        assertTrue("the alias: its own name is nothing like the hint", cityCorroborates(city("New York City", standing = 4.34), nyc))
        assertFalse(cityCorroborates(city("Salon", called = true, standing = 0.04), candidateFor("pink salon", "salon")))
        assertFalse(cityCorroborates(city("Štore", called = true, standing = -0.63), candidateFor("corner store", "store")))
        assertFalse("its name only holds it", cityCorroborates(city("College Station", standing = 2.65, matchRank = 3u), candidateFor("hotel station", "station")))
        assertTrue(cityCorroborates(city("Oakdale", called = true, standing = 4.0), candidateFor("pizza oakdale", "oakdale")))
    }

    // A town's rows ranked as other geocoders rank: how well they match, how well known the place is, then nearness.

    private fun placeRow(text: String, lat: Double, lng: Double, confidence: Double = 1.5, postcode: String? = null) =
        uniffi.pingolin_mobile.GeocodingResult(
            text = text, lat = lat, lng = lng, resultType = if (confidence == 1.5) "poi" else "address", confidence = confidence,
            name = text.substringBefore(','), city = null, state = null, postcode = postcode, country = "US", address = null,
        )

    private fun landmark(name: String, lat: Double, lng: Double, popularity: Long, category: String = "") = uniffi.pingolin_mobile.CityResult(
        geonameId = name.hashCode().toLong(), name = name, asciiName = name, countryCode = "US", admin1 = "CA", population = popularity,
        lat = lat, lng = lng, tileId = "", tileIds = emptyList(), hasShard = false, admin1Name = "Sacramento", category = category,
    )

    private val sacramento = 38.5816 to -121.4944

    @Test
    fun `a well-known place comes before a nearer one the words name too`() {
        val plaza = placeRow("Capitol Plaza Building, Sacramento", 38.5797, -121.4985)
        val capitol = placeRow("California State Capitol, Sacramento", 38.5767, -121.4936)
        val ranked = rankScopedResults(listOf(plaza, capitol), "sacramento capitol", sacramento.first, sacramento.second,
            listOf(landmark("California State Capitol", 38.5767, -121.4936, 13200)))
        assertEquals(listOf(capitol, plaza), ranked)
        assertEquals("nearer first without one", listOf(plaza, capitol), rankScopedResults(listOf(capitol, plaza), "sacramento capitol", sacramento.first, sacramento.second))
    }

    @Test
    fun `a well-known place the rows lack is added`() {
        val plaza = placeRow("Capitol Plaza Building, Sacramento", 38.5797, -121.4985)
        val ranked = rankScopedResults(listOf(plaza), "sacramento capitol", sacramento.first, sacramento.second,
            listOf(landmark("California State Capitol", 38.5767, -121.4936, 13200)))
        assertEquals(listOf("California State Capitol, Sacramento", "Capitol Plaza Building, Sacramento"), ranked.map { it.text })
        // Another place of a like name 2 km off is not it.
        val atm = placeRow("State Capitol ATM, Sacramento", 38.5767, -121.4936)
        val far = rankScopedResults(listOf(atm), "capitol", sacramento.first, sacramento.second,
            listOf(landmark("California State Capitol", 38.5600, -121.4936, 13200)))
        assertEquals(2, far.size)
    }

    private val station = "transport,transport:public,transport:station,transport:rail"

    /** A station is named after a place and is not it: the avenue before the Champs-Élysées - Clemenceau station, shown once. */
    @Test
    fun `a station named after the street is no well-known place for it, and is shown once`() {
        val paris = 48.8566 to 2.3522
        val avenue = placeRow("10 Avenue Des Champs Elysées, Paris", 48.8697, 2.3076, confidence = 1.55)
        val entrances = listOf(48.8675 to 2.3141, 48.8677 to 2.3139, 48.8674 to 2.3144)
            .map { (lat, lng) -> placeRow("Champs-Élysées - Clemenceau, Paris", lat, lng) }
        val known = listOf(landmark("Champs-Élysées - Clemenceau", 48.8675, 2.3141, 10000, station))
        val ranked = rankScopedResults(entrances + avenue, "champs elysees paris", paris.first, paris.second, known, "Paris")
        // The station once: its entrance nearest the town's centre.
        assertEquals(listOf(avenue, entrances[2]), ranked)
        // As the town's search passes the words: the station starts with them, but a stop named after a place is not it.
        assertEquals(listOf(avenue, entrances[2]),
            rankScopedResults(entrances + avenue, "champs elysees paris", paris.first, paris.second, known, "Paris", "champs elysees"))
        // Named outright, the town's name aside, a station is the place meant.
        val gare = placeRow("Paris Gare du Nord, Paris", 48.8809, 2.3553)
        val rue = placeRow("Rue de la Gare du Nord, Paris", 48.8790, 2.3500, confidence = 1.55)
        assertEquals(listOf(gare, rue), rankScopedResults(listOf(rue, gare), "gare du nord paris", paris.first, paris.second,
            listOf(landmark("Paris Gare du Nord", 48.8809, 2.3553, 41000, station)), "Paris"))
        // An airport counts as any place.
        assertTrue(countsAsKnown(landmark("Sacramento International Airport", 38.69, -121.59, 20000, "transport,transport:air,transport:air:aerodrome"), "sacramento airport", "Sacramento"))
    }

    /** At one place, the row named as typed first: Costco before its tire centre and its pharmacy. */
    @Test
    fun `of rows that match alike, the one named as typed comes first`() {
        // The store a little farther from the town's centre than its tire centre and its pharmacy, as in the data.
        val tires = placeRow("Costco Tire Service Center, Sacramento", 38.6025, -121.4440)
        val pharmacy = placeRow("Costco Pharmacy, Sacramento", 38.6026, -121.4438)
        val costco = placeRow("Costco, Sacramento", 38.6040, -121.4420)
        assertEquals("nearest first without the names", listOf(tires, pharmacy, costco),
            listOf(tires, pharmacy, costco).sortedBy { haversineKm(it.lat, it.lng, sacramento.first, sacramento.second) })
        // As the town's search passes the words: "costc" may still be being typed, the town aside.
        assertEquals(listOf(costco, pharmacy, tires),
            rankScopedResults(listOf(tires, pharmacy, costco), "costc sacramento", sacramento.first, sacramento.second, town = "Sacramento", name = "costc"))
        assertEquals(1.0, nameCoverage("Costco", "costc sacramento", "costc"), 0.0)
        assertEquals(0.25, nameCoverage("Costco Tire Service Center", "costc sacramento", "costc"), 0.0)
        // A street type or a number counts for nothing: the address on 10th Street before a crossing named after it.
        val crossing = placeRow("F St + 10th St, Sacramento", 38.5830, -121.4960, confidence = 1.55)
        val address = placeRow("921 10th Street, Sacramento", 38.5790, -121.4930, confidence = 1.55)
        assertEquals(listOf(address, crossing), rankScopedResults(listOf(crossing, address), "10th st sacramento", sacramento.first, sacramento.second, town = "Sacramento"))
        assertEquals(0.5, nameCoverage("F St + 10th St", "10th st sacramento"), 0.0)
        assertEquals(1.0, nameCoverage("921 10th Street", "10th st sacramento"), 0.0)
    }

    /**
     * "micke grove" finds Lodi's Micke Grove cell, where the SDK gives the addresses on Micke Grove Road and the park's
     * places one confidence (rows as it returned them). A place whose name starts with the words leads, a road
     * shows once, and "Mickey's Grove" is not called "micke": the road had come first, and Mickey's Grove before the park.
     */
    @Test
    fun `a place named with the words leads addresses on a road named after it, and a road shows once`() {
        val modesto = 37.64 to -121.0
        fun poi(text: String, lat: Double, lng: Double) = placeRow(text, lat, lng, confidence = 1.55).copy(resultType = "poi")
        val road = listOf(38.0577 to -121.2682, 38.0579 to -121.2683, 38.0582 to -121.2683)
            .mapIndexed { i, (lat, lng) -> placeRow("${10908 + i * 6} North Micke Grove Road", lat, lng, confidence = 1.55) }
        val otherRoad = placeRow("11063 Micke Grove Road", 38.0640, -121.2690, confidence = 1.55)
        val mickeys = poi("Mickey's Grove", 38.0620, -121.2700)
        val park = poi("Micke Grove Park", 38.0819, -121.2729)
        val golf = poi("Micke Grove Golf Links", 38.0790, -121.2780)
        val funTown = poi("Fun Town at Micke Grove", 38.0815, -121.2735)
        val ranked = rankScopedResults(road + otherRoad + mickeys + golf + funTown + park, "micke grove", modesto.first, modesto.second)
        assertEquals(listOf("Micke Grove Park", "Micke Grove Golf Links"), ranked.take(2).map { it.text })
        assertEquals("one row a road", 1, ranked.count { "North Micke Grove Road" in it.text })
        assertTrue("Mickey's Grove is no match for micke", ranked.indexOf(mickeys) > ranked.indexOf(otherRoad))
        // A town's search, the town in the query and the words passed apart.
        val lodi = 38.1302 to -121.2724
        assertEquals("Micke Grove Park",
            rankScopedResults(road + park, "micke grove lodi", lodi.first, lodi.second, town = "Lodi", name = "micke grove").first().text)
        // A house number or a road typed: as before, every address, the road's first.
        assertEquals(road.size, rankScopedResults(road + park, "1 micke grove road", modesto.first, modesto.second).count { "North Micke Grove Road" in it.text })
        assertFalse(placesLead("micke grove road"))
        assertFalse(placesLead("10th st"))
        assertTrue(placesLead("micke grove"))
        assertEquals(0.5, nameCoverage("Mickey's Grove", "micke grove"), 0.0)
        assertEquals(1.0, nameCoverage("Costco Wholesale", "costco wholes"), 0.0)
        assertTrue("the last word may still be being typed", startsWithWords(park, "micke grov"))
        assertFalse(startsWithWords(mickeys, "micke grove"))
    }

    @Test
    fun `how well a row matches comes before nearness, and a postcode before both`() {
        val number = placeRow("1 Market Street", 37.7936, -122.3941, confidence = 1.6)
        val nearerPlace = placeRow("Street Food Market 1 Llc, San Francisco", 37.7790, -122.4170)
        assertEquals(listOf(number, nearerPlace), rankScopedResults(listOf(nearerPlace, number), "1 market st, san francisco", 37.7793, -122.4193))
        val zip = placeRow("Starbucks, Modesto", 37.70, -120.99, postcode = "95355")
        val near = placeRow("Starbucks, Modesto", 37.64, -120.99, postcode = "95354")
        assertEquals(listOf(zip, near), rankScopedResults(listOf(near, zip), "starbucks modesto 95355", 37.6391, -120.9969))
    }

    @Test
    fun `a well-known place names every word, as a word or its start`() {
        assertTrue(namesEveryWord("California State Capitol", "capitol"))
        assertTrue(namesEveryWord("Golden Gate Bridge", "golden gate"))
        assertTrue(namesEveryWord("Avenue des Champs-Élysées", "champs elysees"))
        assertFalse(namesEveryWord("Capitola Village", "sacramento"))
        assertFalse(namesEveryWord("Target Center", "1315 10th st"))
    }
}
