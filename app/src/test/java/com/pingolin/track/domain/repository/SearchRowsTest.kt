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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult

/**
 * Which rows lead the list: the rule the web (searchRows.test.ts) and iOS
 * (LeadingRowsTests) have too.
 */
class SearchRowsTest {

    /** What may reach the server: the web and iOS hold to the same. */
    @Test
    fun `three characters, or two of Chinese, Japanese or Korean, are long enough`() {
        for (text in listOf("pin", "東京", "서울", "パリ", "とう", " 北京 ", "東 京", "starbucks")) {
            assertTrue(text, isLongEnough(text))
        }
        for (text in listOf("", "p", "pi", "  pi  ", "東", "ab", "ул", "東a", "1東", "😀a")) {
            assertEquals(text, false, isLongEnough(text))
        }
    }

    /**
     * Server-side lookup is gone: nothing in the app asks the server to look up a place, and the
     * setting that turned it on is not read.
     */
    @Test
    fun `no lookup goes to the server`() {
        val main = java.io.File("src/main")
        val sources = main.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.toList()
        assertTrue(sources.size > 100)
        for (file in sources) {
            val text = file.readText()
            for (word in listOf("api/v1/geocode", "use_server_geocoder", "ServerGeocoder", "GeocodeTokenManager")) {
                assertFalse("${file.path} still names $word", text.contains(word))
            }
        }
    }

    /** Fellbach, in tier 1, is nearly Ferlach, in tier 2: a misspelling waits until no list is left to fetch. */
    @Test
    fun `a misspelling of another town is asked for only after the last list`() {
        val repository = java.io.File("src/main/java/com/pingolin/track/domain/repository/GeocodingRepository.kt").readText()
        assertTrue(repository.contains("            typing = typing,\n            nearly = false,\n        )"))
        assertTrue(repository.contains("cityIndex.searchRanked(q, limit.toUInt(), options.copy(nearly = nearly))"))
        assertEquals(1, Regex("""nearly = true""").findAll(repository).count())
        val last = repository.indexOf("""hits("nearly", nearly = true)""")
        assertTrue(last > repository.indexOf("ensureTier3Loaded()\n        val tier3Hits = hits(\"tier3\")"))
        assertEquals(1, Regex("""cityIndex\.searchRanked\(""").findAll(repository).count())
    }

    /**
     * Compact area and place files on a metered network, where they cost a fifth of the files or less, and in dev
     * builds on any; on Wi-Fi the files, which are quicker there. The network is followed as it changes.
     */
    @Test
    fun `compact files are on where the network is metered, and in dev builds`() {
        val repository = java.io.File("src/main/java/com/pingolin/track/domain/repository/GeocodingRepository.kt").readText()
        assertTrue(repository.contains("geocoder.setCompactFiles(dev || cm?.isActiveNetworkMetered != false)"))
        assertTrue(repository.contains("geocoder.setCompactFiles(!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))"))
        assertTrue(repository.contains("if (!dev && cm != null) {\n                try {\n                    val callback = object : android.net.ConnectivityManager.NetworkCallback() {"))
        // Kept, so the sign-out lets go of it with the geocoder it sets.
        assertTrue(repository.contains("cm.registerDefaultNetworkCallback(callback)\n                    compactNetworkCallback = callback"))
        assertEquals(2, Regex("""setCompactFiles\(""").findAll(repository).count())
    }

    /**
     * The lists of well-known places: one already on the phone opens on any network and is never downloaded again; a
     * download happens one at a time; after a miss both download on an unmetered network only, once.
     */
    @Test
    fun `the well-known place lists open from the phone and download on an unmetered network`() {
        val repository = java.io.File("src/main/java/com/pingolin/track/domain/repository/GeocodingRepository.kt").readText()
        assertTrue(repository.contains("if (cityIndex.isLandmarksLoaded(tier) || cityIndex.openLandmarks(tier)) return true\n        if (!download) return false"))
        assertTrue(repository.contains("landmarkLocks.getValue(tier).withLock {"))
        assertEquals(1, Regex("""cityIndex\.ensureLandmarks\(""").findAll(repository).count())
        assertTrue(repository.contains("if (!landmarkList(1u, false) || !landmarkList(2u, false)) LandmarkListsWorker.enqueue(context)"))
        val worker = java.io.File("src/main/java/com/pingolin/track/worker/LandmarkListsWorker.kt").readText()
        assertTrue(worker.contains(".setRequiredNetworkType(NetworkType.UNMETERED)"))
        assertTrue(worker.contains("enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)"))
    }

    @Test
    fun `the town lists follow the manifest's version once it is fetched`() {
        val repository = java.io.File("src/main/java/com/pingolin/track/domain/repository/GeocodingRepository.kt").readText()
        val fetched = repository.indexOf("val result = tileGeocoder.fetchManifest()")
        val follows = repository.indexOf("followTownListsVersion()\n")
        assertTrue("after the fetch", fetched > 0 && follows > fetched && follows < repository.indexOf("return@withContext // Success", fetched))
        assertTrue(repository.contains("cityIndex.followListsVersion(tileGeocoder.citiesVersion())"))
    }

    private fun town(name: String, cc: String, called: Boolean = false) = CityResult(
        geonameId = (name + cc).hashCode().toLong(), name = name, asciiName = name, countryCode = cc, admin1 = "",
        population = 1, lat = 0.0, lng = 0.0, tileId = "aaaa", tileIds = emptyList(), hasShard = false, called = called,
    )

    private fun place(name: String) = GeocodingResult(
        text = "$name, 1 Main St", lat = 0.0, lng = 0.0, resultType = "poi", confidence = 1.0, name = name,
        city = null, state = null, postcode = null, country = null, address = null,
    )

    private fun shown(addresses: List<GeocodingResult>, cities: List<CityResult>, query: String): List<String> {
        val rows = searchRows(addresses, cities, query)
        return rows.leadingPlaces.map { it.name!! } + rows.leadingCities.map { "${it.name}, ${it.countryCode}" } + "-" +
            rows.places.map { it.name!! } + rows.cities.map { "${it.name}, ${it.countryCode}" }
    }

    @Test
    fun `every town called what was typed leads the places that only start with it`() {
        assertEquals(
            listOf("Hamburg, DE", "Hamburg, US", "-", "Hamburger Mary's", "Hamburger Haven", "Hamburgsund, SE"),
            shown(
                listOf(place("Hamburger Mary's"), place("Hamburger Haven")),
                listOf(town("Hamburg", "DE", true), town("Hamburg", "US", true), town("Hamburgsund", "SE")), "Hamburg",
            ),
        )
    }

    @Test
    fun `a town called that under another name leads too`() {
        assertEquals(
            listOf("Munich, DE", "-", "Münchensteinerstrasse", "Münchenstein, CH"),
            shown(listOf(place("Münchensteinerstrasse")), listOf(town("Munich", "DE", true), town("Münchenstein", "CH")), "München"),
        )
    }

    @Test
    fun `an exact place comes before the towns`() {
        assertEquals(
            listOf("Berlin", "Berlin, DE", "-", "Berliner Weisse"),
            shown(listOf(place("Berliner Weisse"), place("Berlin")), listOf(town("Berlin", "DE", true)), " berlin "),
        )
        val rows = searchRows(listOf(place("Hamburger Mary's")), emptyList(), "hamburger marys")
        assertEquals("any case, with or without the apostrophe", 1, rows.leadingPlaces.size)
    }

    @Test
    fun `a town that is called that stays below one that is not but came first`() {
        assertEquals(
            listOf("-", "Kin Marché", "Kinshasa, CD", "Kin, JP"),
            shown(listOf(place("Kin Marché")), listOf(town("Kinshasa", "CD"), town("Kin", "JP", true)), "kin"),
        )
    }

    @Test
    fun `nothing leads when nothing is named so, and no row is lost`() {
        val rows = searchRows(listOf(place("A"), place("B")), listOf(town("C", "US"), town("D", "US")), "q")
        assertTrue(rows.leadingPlaces.isEmpty() && rows.leadingCities.isEmpty())
        assertEquals(listOf("A", "B"), rows.places.map { it.name })
        assertEquals(listOf("C", "D"), rows.cities.map { it.name })
    }
}
