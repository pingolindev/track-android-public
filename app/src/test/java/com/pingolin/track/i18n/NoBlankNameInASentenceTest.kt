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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A member whose name this phone doesn't know has a blank name, and every sentence that names a member has an
 * unnamed form of its own: "Let this person into Family?", never "Let  into Family?" or a stand-in
 * such as "They" in the name's place. Each use of a named sentence sits beside the choice of its unnamed form, so
 * this test refuses a named sentence used with no unnamed one within a few lines of it.
 */
class NoBlankNameInASentenceTest {

    /** Each sentence that takes a member's name, and its form for no name. */
    private val unnamed = listOf(
        "let_in_title", "unconfirmed_invite_body", "member_reset_title", "member_reset_body", "member_reset_check",
        "membership_question_join", "membership_question_join_names_only", "pending_member_left",
        "pending_waiting_make_admin", "pending_waiting_let_in", "pending_already_let_in",
        "pending_admin_details_keep_changing", "pending_let_in_details_keep_changing",
        "pending_what_make_admin", "pending_what_make_admin_mid", "pending_what_let_in", "pending_what_let_in_mid",
    ).associateWith { "${it}_unnamed" }

    private val near = 6

    @Test
    fun `every sentence that names a member has its unnamed form beside it`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        unnamed.forEach { (named, plain) ->
            assertTrue("$named has no $plain", strings.contains("<string name=\"$plain\">"))
        }
        val files = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val found = mutableListOf<String>()
        var uses = 0
        for (file in files) {
            val lines = file.readLines()
            lines.forEachIndexed { i, line ->
                unnamed.forEach { (named, plain) ->
                    if (Regex("""R\.string\.$named(?![A-Za-z0-9_])""").containsMatchIn(line)) {
                        uses++
                        val around = lines.subList(maxOf(0, i - near), minOf(lines.size, i + near + 1)).joinToString("\n")
                        if (!Regex("""R\.string\.$plain(?![A-Za-z0-9_])""").containsMatchIn(around)) {
                            found += "${file.name}:${i + 1}: $named without $plain"
                        }
                    }
                }
            }
        }
        assertTrue("no named sentence found: the check reads nothing", uses >= unnamed.size)
        assertEquals("a blank name would sit in the sentence", emptyList<String>(), found)
    }
}
