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

package com.pingolin.track.ui.report

import com.google.gson.JsonParser
import com.pingolin.track.testutil.EnglishWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The report screen's child helpline: the shared table, its checks, and the words. */
class HelplinesTest {

    private val file = File("src/main/assets/helplines.json")
    private val json = file.readText()
    private val table = Helplines.parse(json)

    @Test
    fun `the table is the four apps' shared table, byte for byte`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("helplines.json changed: pin its new hash", HASH, sha)
    }

    @Test
    fun `every check in the table picks its line, name and keyword`() {
        val checks = JsonParser.parseString(json).asJsonObject.getAsJsonArray("checks")
        assertTrue("no checks read", checks.size() > 20)
        for (c in checks) {
            val o = c.asJsonObject
            val region = o.get("region")?.takeUnless { it.isJsonNull }?.asString
            val language = o.get("language").asString
            val line = Helplines.choose(table, region, language)
            val what = "$region / $language"
            assertEquals(what, o.get("line").asString, line.line)
            o.get("name")?.let { assertEquals(what, it.asString, line.values["name"]?.shown) }
            o.get("keyword")?.let { assertEquals(what, it.asString, line.values["keyword"]?.shown) }
        }
    }

    @Test
    fun `every line has its words, taking exactly its values`() {
        val lines = table.regions.values.flatten().map { it.line } + table.default
        for (line in lines) {
            val order = Helplines.ORDER[line.line] ?: error("${line.line} has no order: add it, and its words")
            assertEquals(line.line, order.toSet(), line.values.keys)
            val template = EnglishWords.get(Helplines.words(line.line))
            val used = Regex("""%(\d+)\${'$'}s""").findAll(template).map { it.groupValues[1].toInt() }.toSet()
            assertEquals(line.line, (1..order.size).toSet(), used)
        }
    }

    @Test
    fun `the UK line reads as before, with its number and site tappable`() {
        val gb = Helplines.choose(table, "GB", "en")
        val filled = Helplines.fill(EnglishWords.get(Helplines.words("gb")), gb)
        assertEquals(
            "Talk to someone you trust. In the UK, call Childline free on 0800 1111 or visit childline.org.uk.",
            filled.text.replace('\u00A0', ' '),
        )
        assertEquals(listOf("tel:08001111", "https://www.childline.org.uk"), filled.links.map { it.third })
        assertEquals("0800\u00A01111", filled.text.substring(filled.links[0].first, filled.links[0].second))
    }

    @Test
    fun `two values that read the same keep their own links`() {
        // "call 988 … text AYUDA to 988": the first calls, the second texts the keyword.
        val line = Helplines.choose(table, "US", "es")
        val filled = Helplines.fill(EnglishWords.get(Helplines.words(line.line)), line)
        val links = filled.links.map { filled.text.substring(it.first, it.second) to it.third }
        assertEquals("988" to "tel:988", links[0])
        assertEquals("988" to "sms:988?&body=AYUDA", links[1])
        assertEquals("1\u2011800\u2011422\u20114453" to "tel:18004224453", links[2])
    }

    @Test
    fun `a number used twice is filled twice`() {
        val kr = Helplines.choose(table, "KR", "ko")
        val filled = Helplines.fill(EnglishWords.get(Helplines.words("kr")), kr)
        assertEquals(2, Regex("1388(?!\\.go)").findAll(filled.text).count())
        assertEquals(listOf("https://www.1388.go.kr"), filled.links.map { it.third })
    }

    private companion object {
        const val HASH = "2bceaf8a56b9b12ae7249af8db60a0485564503dfc741fc68285fc656c284ff2"
    }
}
