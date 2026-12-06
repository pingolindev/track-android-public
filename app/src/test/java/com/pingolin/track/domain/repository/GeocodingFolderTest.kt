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

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * A sign-out moves the geocoding files to a new folder and deletes the old ones, so a download the previous account
 * started, which may end after its sign-out and make its folder again to write in, is never searched by the next
 * account, and is deleted by the next sweep (iOS alike).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GeocodingFolderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun geocodingFolders(): List<String> =
        context.filesDir.listFiles { f -> f.isDirectory && f.name.startsWith("geocoding") }!!.map { it.name }.sorted()

    @Test
    fun `a sign-out moves the files to a new folder and deletes the old`() {
        val repository = GeocodingRepository(context, Gson())
        val first = repository.geocodingFolder()
        assertEquals("geocoding", first.name)
        File(first, "tiles").mkdirs()
        File(first, "tiles/tile_9q8zn.sqlite").writeText("the first account's area")

        repository.resetForSignOut()
        val second = repository.geocodingFolder()
        assertNotEquals(first.name, second.name)
        assertTrue(second.name.startsWith("geocoding-"))
        assertFalse("the first account's folder is gone", first.exists())
        assertEquals(listOf(second.name), geocodingFolders())

        repository.resetForSignOut()
        val third = repository.geocodingFolder()
        assertNotEquals(second.name, third.name)
        assertEquals(listOf(third.name), geocodingFolders())
    }

    @Test
    fun `a download that ends after the sign-out lands in a folder the next start deletes`() {
        val repository = GeocodingRepository(context, Gson())
        val old = repository.geocodingFolder()
        repository.resetForSignOut()
        val current = repository.geocodingFolder()
        // The previous account's download ends now and makes its folder again, as the SDK does.
        File(old, "tiles").mkdirs()
        File(old, "tiles/tile_9q8zn.sqlite").writeText("late")
        assertFalse("the next account's folder never sees it", File(current, "tiles/tile_9q8zn.sqlite").exists())

        // The next process: the first use of the folder sweeps every other one.
        val next = GeocodingRepository(context, Gson())
        assertEquals(current.name, next.geocodingFolder().name)
        assertEquals(listOf(current.name), geocodingFolders())
    }
}
