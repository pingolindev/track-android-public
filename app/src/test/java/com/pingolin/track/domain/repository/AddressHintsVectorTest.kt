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

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The towns an address search tries, read out of a query, and which text is long enough to search
 * before Enter: one rule for the web, Android and iOS, in the vector the three share
 * (address-hints-vector.json). The web's addressHintsVector.test.ts makes it and says how to change it.
 */
class AddressHintsVectorTest {

    private val file = File("src/test/resources/address-hints-vector.json")
    private val vector = JsonParser.parseString(file.readText()).asJsonObject

    @Test
    fun `is the copy the web and iOS pin`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(SHA256, sha)
    }

    @Test
    fun `reads every query as the vector says`() {
        for (entry in vector.getAsJsonArray("hints")) {
            val query = entry.asJsonArray[0].asString
            val want = entry.asJsonArray[1].asJsonArray.map { h ->
                h.asJsonArray.let { Triple(it[0].asString, it[1].asString, it[2].asString) }
            }
            assertEquals(query, want, buildSmartCandidates(query).map { Triple(it.hint, it.address, it.kind.name.lowercase()) })
        }
    }

    @Test
    fun `holds the countries the rule knows`() {
        assertEquals(vector.getAsJsonArray("countries").map { it.asString }, COUNTRY_NAMES)
    }

    @Test
    fun `says what the vector says of each text being long enough`() {
        for (entry in vector.getAsJsonArray("longEnough")) {
            val text = entry.asJsonArray[0].asString
            assertEquals(text, entry.asJsonArray[1].asBoolean, isLongEnough(text))
        }
    }

    private companion object {
        const val SHA256 = "b4c44d58de8e6093b487d7c6f8682e1978553b972a23f9314583fa0cfaebdba2"
    }
}
