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

package com.pingolin.track.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.pingolin_mobile.MobileException
import java.io.File

/** An error about an opened position says what was wrong, never where someone is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PositionJsonTest {

    private val broken = listOf(
        "Elm Street 5, 37.7749", "\"Elm Street 5\"", "[37.7749]", "{\"latitude\":37.7749", "",
        "{\"latitude\":\"Elm Street 5\",\"longitude\":-122.4194}", "{\"latitude\":37.7749,\"longitude\":{\"Elm\":1}}",
        "{\"lat\":37.7749}", "{\"latitude\":null,\"longitude\":-122.4194}",
    )
    private val pieces = listOf("Elm", "37.7", "122.4")

    @Test
    fun `an error never holds the text, in its message, its cause or its trace`() {
        for (text in broken) {
            val error = assertThrows(text, UnreadablePosition::class.java) { PositionJson.parse(text) }
            assertNull(text, error.cause)
            for (piece in pieces) assertFalse("$text: $error", error.stackTraceToString().contains(piece))
        }
        // What this is for: the platform's own error does quote it.
        assertTrue(runCatching { org.json.JSONObject(broken.first()) }.exceptionOrNull()!!.message!!.contains("Elm"))
    }

    @Test
    fun `both spellings read, with what else is there`() {
        val full = PositionJson.parse("{\"latitude\":1.5,\"longitude\":2.5,\"accuracy\":7,\"altitude\":null,\"timestamp\":99}")
        assertEquals(listOf(1.5, 2.5, 7.0, null), listOf(full.latitude, full.longitude, full.accuracy, full.altitude))
        assertEquals(99L, full.timestamp)
        val short = PositionJson.parse("{\"lat\":1.5,\"lng\":2.5}")
        assertEquals(1.5 to 2.5, short.latitude to short.longitude)
    }

    @Test
    fun `the SDK's error for a value that doesn't parse is told without it, and others as they are`() {
        val quoting = MobileException.SerializationException("invalid type: string \"Elm Street 5\", expected f64 at line 1 column 27")
        assertEquals("an opened value that doesn't parse", quoting.messageForLogs())
        assertEquals("no key", MobileException.KeyNotFound("no key").messageForLogs())
    }

    @Test
    fun `the repositories read positions through it, and log what they catch without the text`() {
        fun source(path: String) = File("src/main/java/com/pingolin/track/$path").readText()
        for (name in listOf("PlaceRepository", "LocationRepository")) {
            val source = source("domain/repository/$name.kt")
            assertFalse(name, source.contains("JSONObject(json)"))
            assertTrue(name, source.contains("PositionJson.parse("))
        }
        val locations = source("domain/repository/LocationRepository.kt")
        for (log in listOf("Session key decryption failed for \$keyId, falling back to circle key: ", "(\$detail): ")) {
            assertTrue(log, locations.contains(log + "\${e.messageForLogs()}"))
        }
        assertFalse(source("util/RetainedTrust.kt").contains("not restored: \${it.message}"))
    }
}
