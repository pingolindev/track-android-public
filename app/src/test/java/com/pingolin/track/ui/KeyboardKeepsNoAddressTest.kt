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

package com.pingolin.track.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The keyboard doesn't learn the e-mail addresses and postal addresses typed here, and doesn't offer them again in
 * other apps: each of those fields says textNoSuggestions. Passwords and PINs never are learned (SecretFieldsTest).
 */
class KeyboardKeepsNoAddressTest {

    private data class Field(val layout: String, val id: String, val type: List<String>)

    private val fields = File("src/main/res").listFiles { it: File -> it.name.startsWith("layout") }!!
        .flatMap { it.listFiles()!!.toList() }
        .flatMap { layout ->
            val all = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout).getElementsByTagName("*")
            (0 until all.length).map { all.item(it) as Element }.filter { it.hasAttribute("android:inputType") }
                .map { Field(layout.name, it.getAttribute("android:id").substringAfter('/'), it.getAttribute("android:inputType").split("|")) }
        }

    @Test
    fun `every field for an e-mail address`() {
        val email = fields.filter { "textEmailAddress" in it.type }
        assertEquals(setOf("activity_auth.xml", "activity_awaiting_parent.xml", "dialog_join_circle.xml", "fragment_blocked_people.xml"), email.map { it.layout }.toSet())
        assertEquals(emptyList<Field>(), email.filter { "textNoSuggestions" !in it.type })
        val inCode = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.readText().contains("TYPE_TEXT_VARIATION_EMAIL_ADDRESS") }.map { it.name }.toList()
        assertEquals("a type set in code replaces the layout's whole", emptyList<String>(), inCode)
    }

    @Test
    fun `every field for a postal address`() {
        val address = fields.filter { it.id == "etSearch" || it.id == "etMapSearchQuery" }
        assertEquals(setOf("dialog_create_destination.xml", "dialog_create_place.xml", "dialog_map_address_search.xml"), address.map { it.layout }.toSet())
        assertTrue("$address", address.all { "textNoSuggestions" in it.type })
    }
}
