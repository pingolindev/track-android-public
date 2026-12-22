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

package com.pingolin.track.domain.sounds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Track's sounds, pinned byte for byte, in
 * the format all of them share, each within its length. A channel keeps a sound's URI for as long as the app is
 * installed, so a shipped file is never renamed or removed; a new version of a sound changes these pins.
 */
class BundledSoundsTest {

    private val pins = mapOf(
        "chime" to "5680a44ef4d1fed507c0264cb197793cc20935c5917d73dcdbfe64b5814fa27e",
        "bell" to "6b8c7d3a64173eb68ba056b3d54f450401294d4766d3950cf6e7d40f03c15b66",
        "pulse" to "5c61a79f008efe2550dd5b117db3351c47e77def8324cfc85decbe18779dea52",
        "drop" to "0e81b2f5f07383121e264f602b204c1eb3559f2200a9f50d1f15f1fd7eb2aea0",
        "knock" to "5ff41aa827dff595633dc9a1203610a042217fd431755d02a0afabc9d1cfa6ad",
        "rise" to "505d6ea87a714cd418940a907b9cfd2e8a661bff143538947ab9a93c5ee79b81",
        "circle" to "6b6bfb7957d80d7367856744396d5f116734f6ec25feec7cbed00bd42812c55e",
    )

    /** The longest each may last, in seconds; "circle" lasts 3 to 4. */
    private val longest = mapOf("chime" to 0.9, "bell" to 1.2, "pulse" to 0.6, "drop" to 0.5, "knock" to 0.6, "rise" to 0.9, "circle" to 4.0)

    private fun file(id: String) = File("src/main/res/raw/track_sound_$id.wav")

    @Test
    fun `the bundled sounds are the rule's seven and nothing else`() {
        assertEquals(SoundRule.SOUNDS.toSet(), pins.keys)
        val bundled = File("src/main/res/raw").listFiles()!!.map { it.name }.filter { it.startsWith("track_sound_") }
        assertEquals(SoundRule.SOUNDS.map { "track_sound_$it.wav" }.toSet(), bundled.toSet())
    }

    @Test
    fun `the licences page lists them, CC0`() {
        val page = File("src/main/assets/open_source_licenses.html").readText()
        val section = page.substringAfter("<h2>Bundled sounds</h2>", missingDelimiterValue = "")
        assertTrue("no Bundled sounds section: run ./gradlew :app:generateThirdPartyLicenses", section.isNotEmpty())
        assertTrue(section.contains("CC0 1.0 Universal"))
        for (id in SoundRule.SOUNDS) assertTrue(id, section.contains("track_sound_$id.wav"))
        assertTrue(File("../THIRD_PARTY_LICENSES.md").readText().contains("## Bundled sounds"))
    }

    @Test
    fun `each is the docs' own file`() {
        for ((id, pin) in pins) {
            val digest = MessageDigest.getInstance("SHA-256").digest(file(id).readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(id, pin, digest)
        }
    }

    @Test
    fun `each is 16-bit PCM, mono, 44_1 kHz, within its length`() {
        for (id in SoundRule.SOUNDS) {
            val bytes = ByteBuffer.wrap(file(id).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(at: Int) = String(ByteArray(4) { bytes.get(at + it) }, Charsets.US_ASCII)
            assertEquals(id, "RIFF", tag(0))
            assertEquals(id, "WAVE", tag(8))
            var at = 12
            var dataBytes = -1
            while (at + 8 <= bytes.limit()) {
                val size = bytes.getInt(at + 4)
                when (tag(at)) {
                    "fmt " -> {
                        assertEquals("$id: PCM", 1, bytes.getShort(at + 8).toInt())
                        assertEquals("$id: mono", 1, bytes.getShort(at + 10).toInt())
                        assertEquals("$id: 44.1 kHz", 44_100, bytes.getInt(at + 12))
                        assertEquals("$id: 16-bit", 16, bytes.getShort(at + 22).toInt())
                    }
                    "data" -> dataBytes = size
                }
                at += 8 + size + (size and 1)
            }
            assertTrue("$id: no data", dataBytes > 0)
            val seconds = dataBytes / 2.0 / 44_100
            assertTrue("$id lasts $seconds s", seconds <= longest.getValue(id) + 1e-9)
            if (id == SoundRule.CIRCLE) assertTrue("circle lasts $seconds s", seconds >= 3.0)
        }
    }
}
