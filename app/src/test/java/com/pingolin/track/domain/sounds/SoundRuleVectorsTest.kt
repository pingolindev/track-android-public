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

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The sound rule that Track's Android and iOS apps share: its answers
 * (sound-rule-vectors.json), copied here byte for byte and pinned. track-ios checks the same file.
 */
class SoundRuleVectorsTest {

    private val file = File("src/test/resources/notification-sounds/sound-rule-vectors.json")

    @Test
    fun `the vectors are the docs' own`() {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("b6112eb3b2b6ac4e78ca3ceef8ee49a926ab90946ae66f333854e9f7e47ff924", digest)
    }

    @Test
    fun `the tables are the rule's`() {
        val vectors = JsonParser.parseString(file.readText()).asJsonObject
        assertEquals(SoundRule.SOUNDS, vectors.getAsJsonArray("sounds").map { it.asString })
        assertEquals(SoundRule.ROUTINE, vectors.getAsJsonArray("routine").map { it.asString })
        assertEquals(SoundRule.KINDS, vectors.getAsJsonArray("kinds").map { it.asString })
        assertEquals(SoundRule.CIRCLE_KINDS, vectors.getAsJsonArray("circle_kinds").map { it.asString })
        assertEquals(SoundRule.PERSON_KINDS, vectors.getAsJsonArray("person_kinds").map { it.asString })
        assertEquals(SoundRule.KIND_OF_TYPE, vectors.getAsJsonObject("kind_of_type").entrySet().associate { it.key to it.value.asString })
    }

    @Test
    fun `every case answers as the rule does`() {
        val cases = JsonParser.parseString(file.readText()).asJsonObject.getAsJsonArray("cases")
        assertEquals(86, cases.size())
        for (element in cases) {
            val case = element.asJsonObject
            fun text(name: String) = case.get(name)?.takeIf { !it.isJsonNull }?.asString
            val settings = case.get("settings")?.takeIf { !it.isJsonNull }
            val got = SoundRule.resolve(text("alert_type"), settings, text("circle"), text("person"), text("me"))
            assertEquals(text("name"), text("expect"), got)
        }
    }
}
