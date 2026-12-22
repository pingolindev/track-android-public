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
 * Track puts no English of its own on screen. Every text a layout, a menu or the code hands to the screen, a
 * notification or the system's settings comes from a string resource, so it is translated with the rest. So does a
 * message [com.pingolin.track.util.plainText] may show: a plain `Exception`'s, or one of the app's own exception
 * types'. A message for the log goes in an `IllegalStateException` or a `ForLogsOnly` type. [allowed] keeps each
 * literal that no one reads in their language, with the reason.
 */
class NoHardCodedEnglishTest {

    private val letters = """[^"\n]*\p{L}[^"\n]*"""

    /** Where code hands a text to the screen, the notification shade or the system's settings. */
    private val sinks = mapOf(
        "a view's text" to Regex(
            """\.(text|hint|contentDescription|title|subtitle|summary|label|tooltipText|helperText|errorText|""" +
                """placeholderText)\s*=\s*"$letters"""",
        ),
        "a Toast or a Snackbar" to Regex("""(Toast\.makeText|Snackbar\.make)\([^,]+,\s*"$letters""""),
        "a setter" to Regex(
            """\.set(Title|Message|PositiveButton|NegativeButton|NeutralButton|ContentTitle|ContentText|SubText|Ticker|""" +
                """Text|Hint|Error|Subtitle|ContentDescription|TooltipText|Summary|BigContentTitle|SummaryText)\(\s*"$letters"""",
        ),
        "a notification or a share sheet" to Regex(
            """(\.bigText\(|NotificationChannel(Group)?\(\s*[^,]+,|\.addAction\([^,]+,|Intent\.createChooser\([^,]+,)\s*"$letters"""",
        ),
        "a channel's description" to Regex("""\bdescription\s*=\s*"$letters""""),
        "plainText's fallback" to Regex("""plainText\(\s*"$letters""""),
        "a refusal's fallback" to Regex("""\b(refused|toException|plainLine)\((?:[^()"\n]|\([^()\n]*\))*,\s*"$letters""""),
        "an error state" to Regex("""\b(Error|showStatus|showError|showToast|showMessage|showSnackbar)\(\s*"$letters""""),
        "a plain Exception's message" to Regex("""(?<![\w.])Exception\(\s*"$letters""""),
        "a hand-made plural" to Regex("""==\s*1\)?\s*"[^"\n]*"\s*else\s*"[^"\n]*s\b"""),
        "an English date pattern" to Regex("""SimpleDateFormat\(\s*"[^"\n]*(MMM|EEE)"""),
    )

    /** A literal no one reads in their language: file (under src/<build>/java/com/pingolin/track/) to the literal, with why. */
    private val allowed = mapOf(
        // Attestation is off: Android never calls AttestationManager, and Privacy 1.1 says so.
        "util/AttestationManager.kt" to listOf(
            "AttestationResult.Error(\"No attestation method available\")",
            "AttestationResult.Error(\"Attestation failed: \${e.message}\")",
            "AttestationResult.Error(\"Verification failed\")",
        ),
        // The crash log a person may hand to support is read by support, in English.
        "util/CrashReporter.kt" to listOf("SimpleDateFormat(\"MMM dd, yyyy HH:mm\""),
    )

    private fun kotlinFiles(): List<File> = listOf("main", "gms", "libre").map { File("src/$it/java") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun relative(file: File): String = file.path.replace('\\', '/').substringAfter("/java/com/pingolin/track/")

    /** A declaration of a class, up to its body (or the blank line after it, for one with none). */
    private data class Declaration(val name: String, val start: Int, val end: Int, val text: String)

    private val classStart = Regex("""\bclass\s+(\w+)""")
    private val extendsException = Regex(""":\s*(?:[\w.]+\.)?\w*(Exception|Throwable)\(""")
    private val literalMessage = Regex(""":\s*(?:[\w.]+\.)?\w*Exception\(\s*"$letters"""")

    private fun declarations(text: String): List<Declaration> = classStart.findAll(text).map { m ->
        val ends = listOf(text.indexOf('{', m.range.last), text.indexOf("\n\n", m.range.last)).filter { it >= 0 }
        val end = ends.minOrNull() ?: text.length
        Declaration(m.groupValues[1], m.range.first, end, text.substring(m.range.first, end))
    }.toList()

    private fun isCommentOrLog(text: String, at: Int): Boolean {
        val lineStart = text.lastIndexOf('\n', at) + 1
        val line = text.substring(lineStart, at).trimStart()
        return line.startsWith("//") || line.startsWith("*") || line.startsWith("/*") || "Log." in line
    }

    @Test
    fun `no Kotlin file in any build hands the screen English of its own`() {
        val files = kotlinFiles()
        assertTrue("no Kotlin read", files.size > 300)
        val texts = files.associateWith { it.readText() }
        val decls = texts.mapValues { (_, text) -> declarations(text) }
        val appTypes = decls.values.flatten().filter { extendsException.containsMatchIn(it.text) }
        val forLogs = appTypes.filter { "ForLogsOnly" in it.text }.map { it.name }.toSet()
        val shown = appTypes.map { it.name }.toSet() - forLogs
        val constructed = shown.map { name -> name to Regex("""(?<![\w.])$name\(\s*"$letters"""") }

        val found = mutableListOf<String>()
        for ((file, text) in texts) {
            val path = relative(file)
            val allowedHere = allowed[path].orEmpty()
            val logOnly = decls.getValue(file).filter { it.name in forLogs }
            fun report(kind: String, at: Int, hit: String) {
                if (isCommentOrLog(text, at) || allowedHere.any { it in hit || hit in it }) return
                if (kind == "a plain Exception's message" && logOnly.any { at in it.start until it.end }) return
                found += "$path: $kind: ${hit.trim()}"
            }
            sinks.forEach { (kind, rx) -> rx.findAll(text).forEach { report(kind, it.range.first, it.value) } }
            constructed.forEach { (name, rx) -> rx.findAll(text).forEach { report("a message of $name", it.range.first, it.value) } }
            decls.getValue(file).filter { it.name in shown }.forEach { d ->
                literalMessage.find(d.text)?.let { report("a message of ${d.name}", d.start + it.range.first, it.value) }
            }
        }
        assertEquals("words for people come from strings.xml; words for the log go in IllegalStateException or ForLogsOnly",
            emptyList<String>(), found.distinct().sorted())
    }

    /** Any text-like attribute, of the platform or of Material's views, that isn't a resource or a theme reference. */
    private val anyLayoutText = Regex(
        """(?<![\w:])(android|app):(text|hint|contentDescription|title|label|tooltipText|summary|subtitle|helperText|""" +
            """placeholderText|prefixText|suffixText|errorText|textOn|textOff)="(?![@?])[^"]*\p{L}[^"]*"""",
    )

    @Test
    fun `no layout, menu or screen name in any build carries a text of its own`() {
        val files = listOf("main", "gms", "libre").map { File("src/$it/res") }.filter { it.isDirectory }
            .flatMap { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && it.extension == "xml" && !it.parentFile.name.startsWith("values") }
                    .toList()
            }
        assertTrue("no layouts read", files.size > 100)
        val found = files.flatMap { f -> anyLayoutText.findAll(f.readText()).map { "${f.path}: ${it.value}" }.toList() }
        assertEquals("sample values go in tools: attributes", emptyList<String>(), found)
    }

    @Test
    fun `every allowed literal still exists`() {
        val texts = kotlinFiles().associate { relative(it) to it.readText() }
        allowed.forEach { (path, literals) ->
            val text = texts[path] ?: error("$path is gone: take it off allowed")
            literals.forEach { assertTrue("$path no longer has $it: take it off allowed", it in text) }
        }
    }

    @Test
    fun `the checks find what they look for`() {
        val sample = """
            Toast.makeText(context, "Saved", Toast.LENGTH_SHORT)
            binding.title.text = "Places"
            Result.failure(Exception("Couldn't save"))
            Result.failure(IllegalStateException("No user"))
            it.plainText("Failed to load")
            if (n == 1) "" else "s"
        """.trimIndent()
        val hits = sinks.mapValues { (_, rx) -> rx.findAll(sample).count() }.filterValues { it > 0 }.keys
        assertEquals(
            setOf("a Toast or a Snackbar", "a view's text", "a plain Exception's message", "plainText's fallback", "a hand-made plural"),
            hits,
        )
    }
}
