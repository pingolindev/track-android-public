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
 * A control's label is an action ("Acknowledge"); what a toast or snackbar says afterwards is what happened
 * ("Acknowledged"). One key can't be both: languages word the two differently, and a shared key made the circle
 * notification card's buttons read as already done in every language.
 */
class NoControlLabelIsAToastTest {

    private val main = File("src/main")

    @Test
    fun `no key is both a control's label and a toast's words`() {
        val controls = mutableMapOf<String, MutableList<String>>()
        val tagged = Regex("""<([A-Za-z0-9_.]+)\b([^>]*?)android:(text|title)="@string/([a-z0-9_]+)"""", RegexOption.DOT_MATCHES_ALL)
        File(main, "res").listFiles { f -> f.isDirectory && (f.name.startsWith("layout") || f.name == "menu") }.orEmpty()
            .flatMap { dir -> dir.listFiles { f -> f.extension == "xml" }.orEmpty().toList() }
            .forEach { file ->
                tagged.findAll(file.readText()).forEach { m ->
                    val tag = m.groupValues[1].substringAfterLast('.')
                    if (file.parentFile.name == "menu" || Regex("Button|Chip|CheckBox|Switch|RadioButton|ToggleButton").containsMatchIn(tag)) {
                        controls.getOrPut(m.groupValues[4]) { mutableListOf() } += file.name
                    }
                }
            }
        val kotlin = File(main, "java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val dialogButton = Regex("""set(Positive|Negative|Neutral)Button\(\s*(?:getString\()?R\.string\.([a-z0-9_]+)""")
        val toast = Regex("""(Toast\.makeText|Snackbar\.make)\([^,]+,\s*(?:(?:requireContext\(\)\.|context\.)?getString\()?R\.string\.([a-z0-9_]+)""")
        val toasts = mutableMapOf<String, MutableList<String>>()
        kotlin.forEach { file ->
            val text = file.readText()
            dialogButton.findAll(text).forEach { controls.getOrPut(it.groupValues[2]) { mutableListOf() } += file.name }
            toast.findAll(text).forEach { toasts.getOrPut(it.groupValues[2]) { mutableListOf() } += file.name }
        }
        assertTrue("the checks read nothing", controls.size > 100 && toasts.size > 30)
        val both = (controls.keys intersect toasts.keys).sorted().map { "$it: a control in ${controls[it]}, a toast in ${toasts[it]}" }
        assertEquals("give the toast a key of its own, in the words of what happened", emptyList<String>(), both)
    }
}
