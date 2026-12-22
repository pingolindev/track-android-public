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

package com.pingolin.track.i18n

import com.google.gson.JsonParser
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A PROD build fails while a language in LANGUAGES_PROD has a string nobody has checked in that language yet
 * (app/build.gradle.kts, checkReviewedStrings, wired to the prod variants only; i18n/reviewed-hashes.json, written by
 * tools/reviewed-strings.py when a check is logged). The DEV build and these tests don't run it;
 * they keep its inputs in shape.
 */
class ReviewedStringsTest {

    @Test
    fun `every language has a reviewed set`() {
        val doc = JsonParser.parseString(File("src/test/resources/i18n/reviewed-hashes.json").readText()).asJsonObject
        val languages = doc.getAsJsonObject("languages")
        for (lang in listOf("de", "es", "fr", "ja", "ko", "pt", "zh")) {
            val set = languages.getAsJsonArray(lang)
            assertTrue("$lang has no reviewed strings", set != null && set.size() > 1000)
            set.forEach { assertTrue("$lang: $it is not a 16-digit hash", Regex("[0-9a-f]{16}").matches(it.asString)) }
        }
    }

    @Test
    fun `only the prod variants run the check, over LANGUAGES_PROD`() {
        val build = File("build.gradle.kts").readText()
        assertTrue(build.contains("tasks.matching { it.name.startsWith(\"preProd\") && it.name.endsWith(\"Build\") }.configureEach { dependsOn(checkReviewedStrings) }"))
        assertTrue(build.contains("languages.set(LANGUAGES_PROD)"))
        assertTrue(build.contains("reviewed.set(layout.projectDirectory.file(\"src/test/resources/i18n/reviewed-hashes.json\"))"))
        // The batch merge never writes it.
        assertTrue(File("../tools/reviewed-strings.py").readText().contains("Only this tool writes the file"))
    }
}
