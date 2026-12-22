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

/**
 * Do Not Disturb access lets an app change Do Not Disturb itself. Track asks for it only so that "Notify my circle"
 * can ring through: no source here may change Do Not Disturb, and only the alarm's
 * channel asks to get through it.
 */
class NeverChangesDoNotDisturbTest {

    private val sources = listOf("src/main/java", "src/gms/java", "src/libre/java").map(::File).filter { it.exists() }
        .flatMap { root -> root.walk().filter { it.isFile && it.extension == "kt" }.toList() }

    /**
     * A source's code without its comment lines and trailing comments, which may name these calls to explain them.
     * Line by line, so a comment opener inside a string can't take real code out with it.
     */
    private fun code(file: File): String = file.readLines()
        .filterNot { line -> line.trimStart().let { it.startsWith("*") || it.startsWith("//") || it.startsWith("/*") } }
        .joinToString("\n") { it.replace(Regex("""\s//.*$"""), "") }

    @Test
    fun `nothing changes Do Not Disturb`() {
        assertTrue(sources.size > 100)
        for (call in listOf("setInterruptionFilter(", "setNotificationPolicy(", "addAutomaticZenRule(", "updateAutomaticZenRule(",
            "setAutomaticZenRuleState(", "removeAutomaticZenRule(")) {
            val users = sources.filter { code(it).contains(call) }.map { it.name }
            assertEquals("$call is called in $users", emptyList<String>(), users)
        }
    }

    @Test
    fun `only the alarm's channel asks to ring through Do Not Disturb`() {
        val asking = sources.filter { code(it).contains("setBypassDnd(true)") }.map { it.name }
        assertEquals(listOf("SoundChannels.kt"), asking)
        val channels = code(File("src/main/java/com/pingolin/track/domain/sounds/SoundChannels.kt"))
        fun body(start: String) = channels.substring(channels.indexOf(start)).let { it.substring(0, it.indexOf("\n    }\n")) }
        assertEquals(2, Regex("setBypassDnd\\(true\\)").findAll(channels).count())
        assertTrue(body("private fun circleChannel(").contains("setBypassDnd(true)"))
        assertTrue(body("private fun oldCircleChannel(").contains("setBypassDnd(true)"))
    }
}
