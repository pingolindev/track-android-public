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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a released app writes to the phone's log (Log.i, w and e: R8 takes d and v out) names nobody: not the words
 * people typed, no place, and no web address with its query, which can hold somebody's e-mail address.
 */
class LogNamesNobodyTest {

    private fun callsIn(code: String): List<String> = Regex("""\bLog\.(i|w|e|wtf)\(""").findAll(code).map { call ->
        var open = 1
        var end = call.range.last + 1
        while (open > 0 && end < code.length) { when (code[end++]) { '(' -> open++; ')' -> open-- } }
        code.substring(call.range.first, end)
    }.toList()

    private val personal = Regex(
        """(^|[.?!])(\w*[eE]mail|\w*[aA]ddress|latitude|longitude|lat|lng|lon|query|\w*[dD]isplayName|title|notes)(\(\))?$""" +
            """|(^|[.?!])ur[li](\(\))?$""" +
            """|(place|circle|destination|member|zone|person|people|contact|user)\w*[?!]*\.name$""",
        RegexOption.IGNORE_CASE,
    )

    private fun namesSomebody(call: String): List<String> =
        Regex("""\$\{([^}]*)\}|\$(\w+)""").findAll(call).map { it.groupValues[1].ifEmpty { it.groupValues[2] }.trim() }
            .filter { personal.containsMatchIn(it) }.toList()

    @Test
    fun `no line that stays in a release names a person, a place or a web address`() {
        val found = listOf("src/main/java", "src/gms/java", "src/libre/java", "../library/src/main/java/com").map(::File)
            .flatMap { it.walkTopDown().filter { file -> file.extension == "kt" }.toList() }
            .also { assertTrue("the sources are here", it.size > 100) }
            .flatMap { file -> callsIn(file.readText()).flatMap { call -> namesSomebody(call).map { "${file.name}: $it in ${call.take(120)}" } } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `the look itself finds what it should`() {
        // § stands for the dollar sign, which would be filled in here.
        val finds = { line: String -> callsIn(line.replace('§', '$')).flatMap(::namesSomebody) }
        assertEquals(listOf("request.url"), finds("""Log.w(TAG, "Rate limited (429) on §{request.url}. " + "Retry §n")"""))
        assertEquals(listOf("place.name"), finds("""android.util.Log.e("Places", "no key for '§{place.name}' (§{place.circleId})", e)"""))
        assertEquals(listOf("email", "it.latitude"), finds("""Log.i(TAG, "§email at §{it.latitude}")"""))
        assertEquals(emptyList<String>(), finds("""Log.w(TAG, "§{request.url.encodedPath} §{kind.name} §{e.javaClass.simpleName}")"""))
        assertEquals("taken out of a release", emptyList<String>(), finds("""Log.d(TAG, "§email")"""))
    }
}
