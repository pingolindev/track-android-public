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

package com.pingolin.track.domain.vermont

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Whether a position is in Vermont, by the rule Track's Android and iOS apps share:
 * the boundary this app bundles and the rule's answers (vermont-vectors.json), both copied byte for byte
 * and pinned. iOS checks the same files.
 */
class VermontRuleVectorsTest {

    private val boundary = File("src/main/assets/${VermontRule.ASSET}")
    private val vectors = File("src/test/resources/vermont/vermont-vectors.json")
    private val rule by lazy { VermontRule.parse(boundary.readText()) }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the bundled boundary and the vectors are the ones in track docs`() {
        assertEquals("39e134a08a3cfdda41ec69a8f4355e435e41c232bce8fc1d3b534d2ecab6a28a", sha256(boundary))
        assertEquals("c9e22b03cf996969ed2065c030dadb7064c7ecb8d33651c58e0cb1ed23977dce", sha256(vectors))
    }

    @Test
    fun `every vector answers as the rule says`() {
        val cases = JsonParser.parseString(vectors.readText()).asJsonObject.getAsJsonArray("cases")
        assertTrue("the vectors hold the places on both sides of the line", cases.size() >= 25)
        val wrong = cases.map { it.asJsonObject }.filter { c ->
            rule.inVermont(c["lat"].asDouble, c["lon"].asDouble) != c["in_vermont"].asBoolean
        }.map { it["name"].asString }
        assertEquals("answered otherwise", emptyList<String>(), wrong)
        // Both answers are tested: the vectors aren't all one way.
        assertTrue(cases.any { it.asJsonObject["in_vermont"].asBoolean })
        assertTrue(cases.any { !it.asJsonObject["in_vermont"].asBoolean })
    }

    @Test
    fun `across Lake Champlain and the Connecticut River`() {
        // The ferry pair a few kilometres apart across the lake, and the river towns facing each other.
        assertTrue(rule.inVermont(44.3128, -73.2795)) // Charlotte, VT
        assertFalse(rule.inVermont(44.3110, -73.3510)) // Essex, NY
        assertTrue(rule.inVermont(43.6490, -72.3193)) // White River Junction, VT
        assertFalse(rule.inVermont(43.6448, -72.3104)) // West Lebanon, NH
        assertTrue(rule.inVermont(43.1334, -72.4440)) // Bellows Falls, VT
        assertFalse(rule.inVermont(43.1393, -72.4321)) // North Walpole, NH
    }

    @Test
    fun `far away is never in Vermont`() {
        assertFalse(rule.inVermont(0.0, 0.0))
        assertFalse(rule.inVermont(51.5074, -0.1278))
        assertFalse(rule.inVermont(-44.2601, 72.5754))
    }

    @Test
    fun `the boundary is one ring and nothing else`() {
        val bad = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":
            {"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,0]],[[0,0],[1,0],[1,1],[0,0]]]}}]}"""
        assertTrue(runCatching { VermontRule.parse(bad) }.isFailure)
    }
}
