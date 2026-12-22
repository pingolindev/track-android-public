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

package com.pingolin.track.domain.history

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * A minor's history from the moment they turn it on, by the rule Track web, Android and iOS share:
 * the rule's answers (history-shown-from-vectors.json), copied here byte for byte and pinned. Track web and
 * iOS check the same file.
 */
class HistoryShownFromVectorsTest {

    private val file = File("src/test/resources/minor-history/history-shown-from-vectors.json")
    private val vector = JsonParser.parseString(file.readText()).asJsonObject

    @Test
    fun `the vectors are the ones history_shown_from py writes`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("98e589421dc01b1fb00a562693905ee0a25c213f974f7d0d8a0c7652b318d53a", sha)
        assertEquals(1, vector["format"].asInt)
        assertEquals(vector["moment_ms"].asLong, HistoryShownFrom.momentMs(vector["moment"].asString))
    }

    @Test
    fun `every point shows or not as the rule says`() {
        val readers = vector["readers"].asJsonArray
        assertTrue(readers.size() >= 26)
        var points = 0
        for (case in readers) {
            val c = case.asJsonObject
            val name = c["name"].asString
            val member = c["member"].asJsonObject
            // As the members list reaches the app: absent and null are none; anything else is read as text (Gson
            // reads a number or a boolean into a String field as its text, which the rule then refuses).
            val value = member["history_shown_from"]?.takeIf { !it.isJsonNull }?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else it.toString()
            }
            for (point in c["points"].asJsonArray) {
                val p = point.asJsonObject
                val tMs = p["t_ms"]?.takeIf { !it.isJsonNull }?.asLong
                assertEquals("$name, t_ms=$tMs", p["shown"].asBoolean, HistoryShownFrom.shown(value, tMs))
                points++
            }
        }
        assertTrue(points >= 80)
    }

    @Test
    fun `a value that is not an instant is no moment at all`() {
        assertNull(HistoryShownFrom.momentMs("2026-02-29T09:14:05.120Z"))
        assertNull(HistoryShownFrom.momentMs("2026-12-13T09:14:05.120Z\n"))
        assertEquals(vector["moment_ms"].asLong, HistoryShownFrom.momentMs("2026-12-13T09:14:05.120Z"))
    }
}
