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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A sign-out lets go of what the running app holds of the account's searches: before, the files went but the
 * opened tiles, lists and recent searches stayed in memory, and the next account searched them until a restart.
 */
class GeocodingSignOutTest {

    private class Fake : AutoCloseable {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    @Test
    fun `one object until a reset, then a new one, and the old one is closed`() {
        var made = 0
        val holder = Resettable { made++; Fake() }
        val first = holder.get()
        assertSame(first, holder.get())
        assertEquals(1, made)
        holder.reset()
        assertTrue("the old one is closed", first.closed)
        val second = holder.get()
        assertNotSame(first, second)
        assertFalse(second.closed)
        assertEquals(2, made)
    }

    @Test
    fun `a reset before anything was made makes and closes nothing`() {
        var made = 0
        val holder = Resettable { made++; Fake() }
        holder.reset()
        assertEquals(0, made)
    }

    @Test
    fun `an object that fails to close is still let go`() {
        val holder = Resettable { object : AutoCloseable { override fun close() = error("closed twice") } }
        val first = holder.get()
        holder.reset()
        assertNotSame(first, holder.get())
    }

    private val repository = File("src/main/java/com/pingolin/track/domain/repository/GeocodingRepository.kt").readText()
    private val auth = File("src/main/java/com/pingolin/track/domain/repository/AuthRepository.kt").readText()

    @Test
    fun `the sign-out resets the geocoding before its files go`() {
        val reset = auth.indexOf("runCatching { geocoding?.get()?.resetForSignOut() }")
        val delete = auth.indexOf("runCatching { java.io.File(context.filesDir, \"geocoding\").deleteRecursively() }")
        assertTrue(reset > 0 && delete > reset)
        assertTrue(auth.substring(auth.indexOf("suspend fun clearLocalData()"), reset).isNotEmpty())
    }

    @Test
    fun `the reset lets go of every object, cache and choice of the account`() {
        val body = repository.substringAfter("fun resetForSignOut() {").substringBefore("\n    }\n")
        for (line in listOf(
            "tileGeocoderHolder.reset()",
            "cityIndexHolder.reset()",
            "synchronized(searchCache) { searchCache.clear() }",
            "secondLandmarksAsked.set(false)",
            "runCatching { prefs.edit().clear().commit() }",
            "_preferences.value = null",
            "listLoads.coroutineContext.cancelChildren()",
            "runCatching { LandmarkListsWorker.cancel(context) }",
            "?.unregisterNetworkCallback(callback) }",
        )) {
            assertTrue(line, body.contains(line))
        }
        // No other way to the SDK objects than through the holders the reset clears.
        assertFalse(repository.contains("val tileGeocoder: TileGeocoder by lazy"))
        assertFalse(repository.contains("val cityIndex: uniffi.pingolin_mobile.CityIndex by lazy"))
        assertTrue(repository.contains("private val tileGeocoder: TileGeocoder get() = tileGeocoderHolder.get()"))
        assertTrue(repository.contains("private val cityIndex: uniffi.pingolin_mobile.CityIndex get() = cityIndexHolder.get()"))
    }
}
