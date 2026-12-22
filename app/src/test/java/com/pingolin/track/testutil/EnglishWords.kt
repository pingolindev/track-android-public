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

package com.pingolin.track.testutil

import com.pingolin.track.R
import com.pingolin.track.util.Words
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * [Words] in English, read from src/main/res/values/strings*.xml as Android reads them (one set of names), for plain
 * JVM tests: the sentences a test expects are the app's own English. Plurals choose "one" for 1 and "other" otherwise,
 * as English does.
 */
object EnglishWords : Words {

    private class Res(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    private val res: Res by lazy {
        val strings = mutableMapOf<String, String>()
        val plurals = mutableMapOf<String, Map<String, String>>()
        // strings.xml, and any strings_<area>.xml beside it until it is folded in.
        val files = File("src/main/res/values").listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
            .orEmpty().sortedBy { it.name }
        for (file in files) {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            for (i in 0 until root.childNodes.length) {
                val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
                when (node.tagName) {
                    "string" -> strings[node.getAttribute("name")] = unescape(node.textContent)
                    "plurals" -> {
                        val items = node.getElementsByTagName("item")
                        plurals[node.getAttribute("name")] = (0 until items.length).associate { j ->
                            val item = items.item(j) as org.w3c.dom.Element
                            item.getAttribute("quantity") to unescape(item.textContent)
                        }
                    }
                }
            }
        }
        Res(strings, plurals)
    }

    private fun namesOf(type: Class<*>): Map<Int, String> =
        type.fields.associate { it.getInt(null) to it.name }

    private val stringNames by lazy { namesOf(R.string::class.java) }
    private val pluralNames by lazy { namesOf(R.plurals::class.java) }

    /** Android's escapes undone: \' \" \n \t \\ \@ \?, and a string's surrounding double quotes. */
    internal fun unescape(raw: String): String = buildString {
        var text = raw.trim()
        if (text.length >= 2 && text.startsWith('"') && text.endsWith('"')) text = text.substring(1, text.length - 1)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    'n' -> append('\n')
                    't' -> append('\t')
                    else -> append(next)
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }

    /** The English of the string named [name], unformatted. */
    fun text(name: String): String = res.strings[name] ?: error("no string $name in values/strings.xml")

    override fun get(id: Int, vararg args: Any): String {
        val name = stringNames[id] ?: error("no string id $id")
        val text = text(name)
        return if (args.isEmpty()) text else String.format(Locale.US, text, *args)
    }

    override fun plural(id: Int, count: Int, vararg args: Any): String {
        val name = pluralNames[id] ?: error("no plurals id $id")
        val forms = res.plurals[name] ?: error("no plurals $name in values/strings.xml")
        val text = (if (count == 1) forms["one"] else null) ?: forms["other"] ?: error("$name has no other")
        return String.format(Locale.US, text, *args)
    }
}
