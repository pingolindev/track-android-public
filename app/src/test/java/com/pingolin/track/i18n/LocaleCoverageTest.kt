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
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Track speaks seven languages besides English, as the web app does: de, es, fr, ja, ko, pt (Brazilian, as
 * Android's own values-pt is) and zh in Simplified script (values-b+zh+Hans).
 *
 * Every name in i18n/translated-strings.txt stays translated in each of them, with the English's format
 * arguments, markup and plural forms. An argument the code does not pass crashes String.format in that
 * language alone, so the arguments are checked for every translation, listed or not. A new English string is
 * not in the list and fails nothing here (lint reports MissingTranslation as a warning):
 * `tools/i18n-missing.py` lists what is owed, and `tools/i18n-missing.py --snapshot` adds a name once all
 * seven have it. Deleting or renaming an English string takes its translations with it
 * (`tools/i18n-missing.py --drop <name>`), or lint's ExtraTranslation fails the build.
 *
 * Each language keeps Track's register, as on the web: de du, es tú, fr vous, pt Brazilian, zh 你, ja サインイン.
 * The lists are curated forms only the other register uses, so a third person ("sie", "su", "le") never
 * trips them. And no language says more about keys than English may: "recovery key" and "passkey" only.
 */
class LocaleCoverageTest {

    private val folders = mapOf(
        "de" to "values-de", "es" to "values-es", "fr" to "values-fr", "ja" to "values-ja",
        "ko" to "values-ko", "pt" to "values-pt", "zh" to "values-b+zh+Hans",
    )

    /**
     * The languages a PROD build packages (app/build.gradle.kts LANGUAGES_PROD): English, and each language whose
     * every string has been checked in that language, the ones added since included.
     * A language joins here and in LANGUAGES_PROD in a commit of its own.
     */
    private val approvedForProd = listOf("en", "ko", "es", "b+zh+Hans", "de", "ja", "fr", "pt")

    /** The CLDR plural categories getQuantityString picks from in each language (lint: MissingQuantity). */
    private val quantities = mapOf(
        "de" to setOf("one", "other"),
        "es" to setOf("one", "many", "other"), "fr" to setOf("one", "many", "other"), "pt" to setOf("one", "many", "other"),
        "ja" to setOf("other"), "ko" to setOf("other"), "zh" to setOf("other"),
    )

    private fun letters(words: String) = Regex("""(?<!\p{L})(?:$words)(?!\p{L})""")

    /** What only the other register says. */
    private val otherRegister = mapOf(
        "es" to Regex(
            """(?<!\p{L})(?:ustedes|usted|Guárdela|Descárguela|Póngase|Inténtelo|Compruébelo|Asegúrese)(?!\p{L})""" +
                """|(?:^|[.!?:]\s+|[¿¡])(?:Toque|Pulse|Seleccione|Elija|Vuelva|Introduzca|Ingrese|Escriba|Abra|Active|Desactive|Permita)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        ),
        "pt" to Regex(
            """palavras?-passe|telemóve|(?<!\p{L})(?:ficheiros?|ecrã|numa?|Introduza|enviámos|separador|Definições|registo|registou|registar|contacte|secção|para si)(?!\p{L})|encriptad|subscriç|Ser-lhe-á|(?<!\p{L})a funcionar(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        ),
        "fr" to Regex("""(?<!\p{L})(?:tu|toi|ton|ta|tes)(?!\p{L})""", RegexOption.IGNORE_CASE),
        "zh" to Regex("您"),
        "ja" to Regex("ログイン|ログアウト|リカバリーキー"),
        "ko" to Regex("당신"),
    )

    /** German "Sie"/"Ihr" addresses the reader formally except where a sentence starts with it ("Sie" = they). */
    private val germanFormal = letters("Sie|Ihnen|Ihr|Ihre|Ihren|Ihrem|Ihrer|Ihres")

    /** Key words, and the only ones a person may read: their language's "recovery key" and "passkey". */
    private val keyWords = mapOf(
        // "verschlüsselt"/"entschlüsselt" are the plain words for encrypted/decrypted, as on the web
        "de" to (Regex("""(?<!ver)(?<!ent)schlüssel""", RegexOption.IGNORE_CASE) to listOf("wiederherstellungsschlüssel")),
        "es" to (Regex("""(?<!\p{L})(?:claves?|llaves?)(?!\p{L})""", RegexOption.IGNORE_CASE) to
            listOf("claves de recuperación", "clave de recuperación", "llaves de acceso", "llave de acceso")),
        "fr" to (Regex("""(?<!\p{L})(?:clés?|clefs?)(?!\p{L})""", RegexOption.IGNORE_CASE) to
            listOf("clés de récupération", "clé de récupération", "clés d'accès", "clé d'accès")),
        "pt" to (Regex("""(?<!\p{L})chaves?(?!\p{L})""", RegexOption.IGNORE_CASE) to
            listOf("chaves de recuperação", "chave de recuperação", "chaves de acesso", "chave de acesso")),
        "ja" to (Regex("キー|鍵") to listOf("復旧キー", "パスキー")),
        "ko" to (Regex("키|열쇠") to listOf("복구 키", "패스키")),
        "zh" to (Regex("密钥|钥匙|秘钥") to listOf("恢复密钥", "通行密钥")),
    )

    /** The feature is "Notify my circle": an emergency word only where the English names real emergency services. */
    private val emergency = mapOf(
        "de" to Regex("Notfall|Notruf", RegexOption.IGNORE_CASE), "es" to Regex("emergencia", RegexOption.IGNORE_CASE),
        "fr" to Regex("urgence", RegexOption.IGNORE_CASE), "pt" to Regex("emergência", RegexOption.IGNORE_CASE),
        "ja" to Regex("緊急"), "ko" to Regex("긴급|비상"), "zh" to Regex("紧急"),
    )

    private val argument = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")

    private class Entry(val items: Map<String, String>, val markup: List<String>, val plural: Boolean)

    /**
     * The strings files of [folder]: strings.xml and any strings_<part>.xml beside it (a feature may keep its words in
     * a file of its own, as strings_sounds.xml does), so every check covers them all.
     */
    private fun stringsFiles(folder: String, res: File = File("src/main/res")): List<File> =
        File(res, folder).listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty()
            .sortedBy { if (it.name == "strings.xml") "" else it.name }

    /** name → its text (a string's under "", a plural's by quantity), Android's escapes undone, from every strings file. */
    private fun read(folder: String, res: File = File("src/main/res")): Map<String, Entry> {
        val files = stringsFiles(folder, res)
        assertTrue("${File(res, folder)}/strings.xml is missing", files.any { it.name == "strings.xml" })
        val out = linkedMapOf<String, Entry>()
        for (file in files) readInto(file, out)
        return out
    }

    private fun readInto(file: File, out: MutableMap<String, Entry>) {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        for (i in 0 until root.childNodes.length) {
            val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
            val name = node.getAttribute("name")
            when (node.tagName) {
                "string" -> out[name] = Entry(mapOf("" to unescape(node.textContent)), tags(node), plural = false)
                "plurals" -> {
                    val items = node.getElementsByTagName("item")
                    val map = (0 until items.length).associate { j ->
                        val item = items.item(j) as org.w3c.dom.Element
                        item.getAttribute("quantity") to unescape(item.textContent)
                    }
                    out[name] = Entry(map, tags(node).filter { it != "item" }, plural = true)
                }
            }
        }
    }

    private fun tags(node: org.w3c.dom.Element): List<String> {
        val all = node.getElementsByTagName("*")
        return (0 until all.length).map { (all.item(it) as org.w3c.dom.Element).tagName }
    }

    private fun unescape(raw: String): String = buildString {
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                append(if (raw[i + 1] == 'n') '\n' else raw[i + 1])
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }.trim()

    /**
     * The arguments a text uses: a numbered one (%1$s) may repeat or move, since String.format reuses it; an
     * unnumbered one (%d) is consumed in order, so its count has to match.
     */
    private fun arguments(text: String): Pair<Set<String>, List<String>> {
        val found = argument.findAll(text).map { it.value }.filter { it != "%%" }.toList()
        return found.filter { '$' in it }.toSet() to found.filter { '$' !in it }.sorted()
    }

    private val english by lazy { read("values") }

    private val snapshot by lazy {
        File("src/test/resources/i18n/translated-strings.txt").readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    @Test
    fun `PROD packages exactly the approved languages and DEV all eight`() {
        val build = File("build.gradle.kts").readText()
        fun list(name: String): List<String> =
            Regex("""(?m)^val $name = listOf\(([^)]*)\)""").find(build)?.groupValues?.get(1).orEmpty()
                .split(',').map { it.trim().removeSurrounding("\"") }.filter { it.isNotEmpty() }
        assertEquals("build.gradle.kts LANGUAGES_PROD", approvedForProd.toSet(), list("LANGUAGES_PROD").toSet())
        assertEquals(
            "build.gradle.kts LANGUAGES_DEV",
            setOf("en") + folders.values.map { it.removePrefix("values-") },
            list("LANGUAGES_DEV").toSet(),
        )
        // Each variant takes its environment's list, and nothing else sets the filter.
        assertTrue(build.contains("variant.androidResources.localeFilters.set(if (prod) LANGUAGES_PROD else LANGUAGES_DEV)"))
        assertTrue(build.contains("val prod = variant.productFlavors.contains(\"environment\" to \"prod\")"))
        assertEquals(1, Regex("""localeFilters""").findAll(build).count())
        assertEquals(0, Regex("""resourceConfigurations|resConfigs?\b""").findAll(build).count())
    }

    /**
     * The straight quote marks Android shows for a string's raw XML text: `\"` is one, an unescaped `"` only keeps
     * the spaces inside it and shows nothing.
     */
    private fun shownQuotes(raw: String): Int {
        var n = 0
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '\\' && i + 1 < raw.length) {
                if (raw[i + 1] == '"') n++
                i += 2
            } else {
                i++
            }
        }
        return n
    }

    /** Each string's (and plural item's, as name#quantity) raw text in [folder], escapes as written. */
    private fun rawTexts(folder: String): Map<String, String> {
        val text = stringsFiles(folder).joinToString("\n") { it.readText() }
        val out = mutableMapOf<String, String>()
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(text)
            .forEach { out[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<plurals name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(text).forEach { p ->
            Regex("""<item quantity="([^"]+)">(.*?)</item>""", RegexOption.DOT_MATCHES_ALL).findAll(p.groupValues[2])
                .forEach { out["${p.groupValues[1]}#${it.groupValues[1]}"] = it.groupValues[2] }
        }
        return out
    }

    /** A raw XML text as Android shows it: escapes undone, unescaped quotes dropped, entities read. */
    private fun shown(raw: String): String {
        val text = raw.trim()
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length -> {
                    out.append(
                        when (val n = text[i + 1]) {
                            'n' -> '\n'
                            't' -> '\t'
                            else -> n
                        },
                    )
                    i += 2
                }
                c == '"' -> i++
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString().replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }

    /**
     * The corrected translations (reviewed.json): a batch
     * merge or a later edit must not undo one. An entry changes only with the English it translates or a later
     * correction.
     */
    @Test
    fun `every corrected wording applied so far is still in place`() {
        val reviewed = com.google.gson.JsonParser.parseString(File("src/test/resources/i18n/reviewed.json").readText()).asJsonObject
        val texts = folders.mapValues { (_, folder) -> rawTexts(folder).mapValues { shown(it.value) } }
        val problems = mutableListOf<String>()
        val fixes = reviewed.getAsJsonArray("fixes")
        val absent = reviewed.getAsJsonArray("absent")
        for (f in fixes) {
            val o = f.asJsonObject
            val lang = o.get("lang").asString
            val name = o.get("name").asString
            val from = o.get("from").asString
            val t = texts.getValue(lang)
            o.get("is")?.asString?.let { if (t[name] != it) problems += "$lang $name ($from): no longer \"$it\"" }
            o.get("has")?.asString?.let { if (t["$name#other"]?.contains(it) != true) problems += "$lang $name ($from): lost \"$it\"" }
        }
        for (a in absent) {
            val o = a.asJsonObject
            val text = o.get("text").asString
            texts.getValue(o.get("lang").asString).filterValues { text in it }.keys
                .forEach { problems += "${o.get("lang").asString} $it (${o.get("from").asString}): \"$text\" is back" }
        }
        assertTrue("review fixes undone:\n" + problems.joinToString("\n"), problems.isEmpty())
        assertTrue("no entry dropped from reviewed.json", fixes.size() >= 517 && absent.size() >= 17)
    }

    /**
     * Keys that share their English but say different things on purpose, each with why. Any other two keys with the
     * same English carry the same words in each language ("Couldn't remove them just
     * now." is never said two ways). A key and its _mid twin (the same words inside a sentence) always may differ.
     */
    private val sameEnglishSplits = mapOf(
        setOf("check_in_choice_arrived", "check_in_arrived", "destinations_status_arrived", "notif_destination_arrived_title")
            to "the choice a person taps (first person), a check-in's type in a list, a destination's status, a title",
        setOf("map_your_destination", "pending_what_destination")
            to "a label on the map, and the subject of a waiting change's line, which names the sharing",
        setOf("sos_dismiss", "map_dismiss") to "hiding a circle notification for you, and closing a banner",
        setOf("circle_invite_cd", "invite_pending_generic") to "the verb on a button, and the noun naming a pending invitation",
        setOf("check_in_pick_circle_entry", "map_please_select_circle") to "an entry in a picker, and a prompt",
        setOf("member_unknown", "settings_email_unknown") to "a person, and an address's status (French: the gender)",
        setOf("two_factor_code_hint", "parent_code_hint") to "a sign-in code, and a parent's approval code",
        setOf("destinations_status_cancelled", "sos_status_cancelled") to "a destination, and a circle notification (es, pt: the gender)",
        setOf("store_age_sign_out", "settings_sign_out", "devices_sign_out") to "signing yourself out, and signing another device out",
        setOf("alerts_history_acknowledged", "sos_status_acknowledged", "notif_sos_acknowledged_title")
            to "an event in the history, and a circle notification (pt: the gender)",
        setOf("alerts_history_resolved", "sos_status_resolved", "notif_sos_resolved_title")
            to "an event in the history, and a circle notification (pt: the gender)",
        setOf("notifications_day_and_time", "map_address_join", "journal_entry")
            to "a day and its time, and the parts of a list (ja, zh: no comma between a day and a time)",
        setOf("pending_waiting_destination_named", "pending_waiting_share_place") to "a destination, and a place (fr: the noun and its agreement)",
        setOf("auth_email", "place_alert_email") to "the address field, and a delivery channel (zh)",
    )

    @Test
    fun `keys with the same English say the same in each language`() {
        val english = rawTexts("values").filterKeys { '#' !in it }
        val shared = english.entries.groupBy({ it.value }, { it.key }).values.filter { it.size > 1 }
        assertTrue("no shared English read", shared.size > 20)
        val found = mutableListOf<String>()
        for ((lang, folder) in folders) {
            val words = rawTexts(folder)
            for (keys in shared) {
                // A key and its _mid twin are the same words inside a sentence: they may differ.
                val compared = keys.filterNot { k -> k.endsWith("_mid") && k.removeSuffix("_mid") in keys }
                if (compared.size < 2) continue
                val said = compared.associateWith { words[it] }
                if (said.values.toSet().size < 2) continue
                if (sameEnglishSplits.keys.any { it.containsAll(compared) }) continue
                found += "$lang: ${said.entries.joinToString(" | ") { "${it.key}=${it.value}" }}"
            }
        }
        assertEquals("the same English said two ways (or add the split, with why, to sameEnglishSplits)", emptyList<String>(), found)
        // Every split still has two keys with the same English.
        sameEnglishSplits.keys.forEach { keys ->
            assertTrue("$keys: not all in values/strings.xml", keys.all { it in english })
            assertTrue("$keys: their English differs now; take them off sameEnglishSplits", keys.map { english[it] }.toSet().size == 1)
        }
    }

    @Test
    fun `no translation shows a straight quote mark its English doesn't`() {
        // `\"%1$s  %2$d\"` would put its quotes on screen, where the English's unescaped "…" only keeps
        // the two spaces.
        val english = rawTexts("values")
        val found = folders.flatMap { (lang, folder) ->
            rawTexts(folder).mapNotNull { (key, raw) ->
                val en = english[key] ?: english[key.substringBefore('#') + "#other"] ?: return@mapNotNull null
                if (shownQuotes(raw) > shownQuotes(en)) "$lang $key: $raw" else null
            }
        }
        assertEquals("a quote the English doesn't show", emptyList<String>(), found)
    }

    @Test
    fun `no translation glues a time unit to its number`() {
        // « %1$dh » and « %1$dd » are wrong where Track iOS writes « %lld h », and German
        // « %1$dm » reads as metres. German, Spanish and Portuguese take Track iOS's units after a space (Min., Std.,
        // T., J., Sek.; min, h, d, a, s), French its no-break space. Japanese, Korean and Chinese write a unit
        // straight after the number, as Track iOS does, so they are not checked.
        val glued = Regex("""%(\d+\$)?d\p{L}""")
        assertTrue("the check sees « %1\$dh » and « %dm »", glued.containsMatchIn("%1\$dh") && glued.containsMatchIn("vor %dm"))
        assertTrue("the check passes « %1\$d h »", !glued.containsMatchIn("%1\$d h") && !glued.containsMatchIn("%1\$d min"))
        val found = folders.filterKeys { it in setOf("de", "es", "fr", "pt") }.flatMap { (lang, folder) ->
            rawTexts(folder).filterValues { glued.containsMatchIn(it) }.map { (key, raw) -> "$lang $key: $raw" }
        }
        assertEquals("a number glued to its unit", emptyList<String>(), found)
    }

    @Test
    fun `the snapshot is read and names strings English still has`() {
        assertTrue("translated-strings.txt names only ${snapshot.size}", snapshot.size > 400)
        val gone = snapshot.filter { it !in english }
        assertTrue("no longer in values/strings.xml (tools/i18n-missing.py --drop): $gone", gone.isEmpty())
    }

    @Test
    fun `every language has every listed string`() {
        val missing = untranslated(snapshot)
        assertTrue("not translated: $missing", missing.isEmpty())
    }

    /** The listed names some language lacks, from every strings file of each folder under [res]. */
    private fun untranslated(listed: List<String>, res: File = File("src/main/res")): List<String> =
        folders.flatMap { (lang, folder) ->
            val strings = if (File(res, folder).isDirectory) read(folder, res) else emptyMap()
            listed.filter { name -> strings[name]?.items?.values?.all { it.isNotBlank() } != true }.map { "$lang: $it" }
        }

    @Test
    fun `a string in a second strings file is held to every language too`() {
        val res = kotlin.io.path.createTempDirectory("res").toFile()
        try {
            fun write(folder: String, file: String, body: String) =
                File(res, folder).apply { mkdirs() }.resolve(file).writeText("<resources>$body</resources>")
            write("values", "strings.xml", """<string name="a">A</string>""")
            write("values", "strings_sounds.xml", """<string name="b">B</string>""")
            folders.values.forEach { folder ->
                write(folder, "strings.xml", """<string name="a">x</string>""")
                if (folder != "values-de") write(folder, "strings_sounds.xml", """<string name="b">y</string>""")
            }
            assertEquals(listOf("de: b"), untranslated(listOf("a", "b"), res))
        } finally {
            res.deleteRecursively()
        }
        // And the app's own folders: every strings file is read.
        for (folder in listOf("values") + folders.values) {
            val names = stringsFiles(folder).sumOf { f -> Regex("""<(string|plurals) name=""").findAll(f.readText()).count() }
            assertEquals(folder, names, read(folder).size)
        }
    }

    @Test
    fun `no language keeps a string English no longer has`() {
        val extra = folders.flatMap { (lang, folder) -> read(folder).keys.filter { it !in english }.map { "$lang: $it" } }
        assertTrue("delete these with tools/i18n-missing.py --drop: $extra", extra.isEmpty())
    }

    @Test
    fun `every translation has its English arguments and markup`() {
        val wrong = folders.flatMap { (lang, folder) ->
            read(folder).flatMap { (name, entry) ->
                val en = english[name] ?: return@flatMap emptyList()
                val enArgs = arguments(en.items[""] ?: en.items["other"].orEmpty())
                val kind = if (entry.plural != en.plural) listOf("$lang $name: string vs plurals") else emptyList()
                val args = entry.items.filter { (_, text) -> arguments(text) != enArgs }
                    .map { (q, text) -> "$lang $name${if (q.isEmpty()) "" else "[$q]"}: ${arguments(text)} != $enArgs" }
                val markup = if (entry.markup != en.markup) listOf("$lang $name: markup ${entry.markup} != ${en.markup}") else emptyList()
                kind + args + markup
            }
        }
        assertTrue("arguments or markup differ: $wrong", wrong.isEmpty())
    }

    @Test
    fun `every plural has its language's quantities`() {
        val wrong = folders.flatMap { (lang, folder) ->
            read(folder).filter { it.value.plural && it.value.items.keys != quantities.getValue(lang) }
                .map { (name, entry) -> "$lang $name: ${entry.items.keys} != ${quantities.getValue(lang)}" }
        }
        assertTrue("plural quantities: $wrong", wrong.isEmpty())
    }

    @Test
    fun `each language keeps Track's register`() {
        val wrong = folders.flatMap { (lang, folder) ->
            read(folder).flatMap { (name, entry) ->
                entry.items.values.flatMap { text ->
                    val other = otherRegister[lang]?.find(text)?.let { listOf("$lang $name: '${it.value}'") }.orEmpty()
                    val formal = if (lang != "de") emptyList() else germanFormal.findAll(text)
                        .filter { m -> text.substring(0, m.range.first).trimEnd().lastOrNull()?.let { it !in ".!?:\n„\"(" } == true }
                        .map { "$lang $name: '${it.value}' mid-sentence" }.toList()
                    other + formal
                }
            }
        }
        assertTrue("the other register: $wrong", wrong.isEmpty())
    }

    @Test
    fun `no language talks about keys, SOS or emergencies the English does not`() {
        val wrong = folders.flatMap { (lang, folder) ->
            val (word, allowed) = keyWords.getValue(lang)
            read(folder).flatMap { (name, entry) ->
                val en = english[name]?.items?.values?.joinToString(" ").orEmpty()
                entry.items.values.flatMap { text ->
                    val rest = allowed.fold(text.lowercase()) { acc, ok -> acc.replace(ok, " ") }
                    listOfNotNull(
                        word.find(rest)?.let { "$lang $name: key word '${it.value}'" },
                        if ("SOS" in text) "$lang $name: SOS" else null,
                        emergency.getValue(lang).find(text)?.takeIf { !en.contains("emergency", ignoreCase = true) }
                            ?.let { "$lang $name: '${it.value}'" },
                    )
                }
            }
        }
        assertTrue("words the English does not use: $wrong", wrong.isEmpty())
    }

    @Test
    fun `Track and Pingolin keep their names`() {
        val wrong = folders.flatMap { (lang, folder) ->
            read(folder).flatMap { (name, entry) ->
                val en = english[name]?.items?.values?.joinToString(" ").orEmpty()
                listOf("Track", "Pingolin").filter { brand ->
                    // not \b: kana, Hangul and hanzi count as word characters next to "Track" ("Trackは")
                    val own = Regex("""(?<![A-Za-z0-9])$brand(?![A-Za-z0-9])""")
                    own.containsMatchIn(en) && entry.items.values.any { !own.containsMatchIn(it) }
                }.map { "$lang $name: $it" }
            }
        }
        assertTrue("dropped: $wrong", wrong.isEmpty())
    }
}
