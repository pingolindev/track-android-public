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

package com.pingolin.track.ui.circles

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * A circle whose name Pingolin hid after a report shows the neutral word in its language's
 * quotes. Where a language's own text quotes a circle's slot, the bare word goes in
 * (circleNameIn reads that text), so the quotes are never doubled, whichever languages quote the slot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WithheldCircleNameTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val folders = listOf(
        "values", "values-de", "values-es", "values-fr", "values-ja", "values-ko", "values-pt", "values-b+zh+Hans",
    )
    private val qualifiers = mapOf(
        "en" to "en", "de" to "de", "es" to "es", "fr" to "fr", "ja" to "ja", "ko" to "ko", "pt" to "pt",
        "zh" to "b+zh+Hans",
    )

    private fun strings(folder: String): Map<String, String> =
        File("src/main/res/$folder").listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }!!
            .flatMap { f ->
                Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
                    .findAll(f.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList()
            }.toMap()

    private fun res(key: String): Int = context.resources.getIdentifier(key, "string", context.packageName)

    @Test
    fun `a slot counts as quoted by every quote style the languages use, spaces aside`() {
        for (t in listOf("„%1\$s“", "“%1\$s”", "« %1\$s »", "«%1\$s»", "「%1\$s」", "\"%1\$s\"", "'%1\$s'",
            "‘%1\$s’", "%1\$s hat dich zu „%2\$s“ eingeladen", "Invitation to join \"%s\"")) {
            val slot = if (t.contains("%2\$s")) 2 else 1
            assertTrue(t, quotesSlot(t, slot))
        }
        for (t in listOf("%1\$s", "Leave %1\$s?", "(%1\$s)", "%1\$s’s", "l’%1\$s", "“%1\$s and", "%1\$s invited you to join %2\$s")) {
            assertFalse(t, quotesSlot(t, if (t.contains("%2\$s")) 2 else 1))
        }
        assertFalse("slot 1 of a text that quotes only slot 2", quotesSlot("%1\$s hat dich zu „%2\$s“ eingeladen", 1))
    }

    @Test
    fun `the row holds the quoted word, the bare one goes only where the text quotes it, in every language`() {
        for ((lang, q) in qualifiers) {
            RuntimeEnvironment.setQualifiers(q)
            val bare = context.getString(R.string.circle_name_withheld)
            val quoted = context.getString(R.string.circle_name_withheld_quoted)
            // One pair of the language's quotes around the bare word, with no-break spaces inside in French.
            assertEquals(lang, bare, quoted.drop(1).dropLast(1).trim(' '))
            assertTrue(lang, quoted.first() in OPENING_QUOTES && quoted.last() in QUOTE_MARKS)
            assertTrue(lang, isWithheldCircleName(context, quoted))
            assertFalse(lang, isWithheldCircleName(context, bare))
            // Any other name goes in as it is, the bare word typed as a name included.
            for (name in listOf(bare, "Family")) {
                assertEquals(lang, name, circleNameIn(context, R.string.circles_transfer_confirm, 1, name))
            }
        }
        RuntimeEnvironment.setQualifiers("en")
        assertEquals("“Circle”", context.getString(R.string.circle_name_withheld_quoted))
    }

    @Test
    fun `no sentence that takes a circle's name shows it in two pairs of quotes, in any language`() {
        for ((lang, q) in qualifiers) {
            RuntimeEnvironment.setQualifiers(q)
            val bare = Regex.escape(context.getString(R.string.circle_name_withheld))
            val quoted = context.getString(R.string.circle_name_withheld_quoted)
            val marks = Regex.escape(QUOTE_MARKS)
            val doubled = Regex("[$marks][\\s\\u00a0]*[$marks][\\s\\u00a0]*$bare|$bare[\\s\\u00a0]*[$marks][\\s\\u00a0]*[$marks]")
            for ((key, slots) in CIRCLE_SLOTS) {
                val id = res(key)
                val template = context.getString(id)
                val count = Regex("%(\\d+)\\\$s").findAll(template).count().coerceAtLeast(1)
                for (slot in slots) {
                    val args = (1..count).map { if (it == slot) circleNameIn(context, id, slot, quoted) else "Sam" }
                    val out = context.getString(id, *args.toTypedArray())
                    assertFalse("$lang $key %$slot: $out", doubled.containsMatchIn(out))
                    assertTrue("$lang $key %$slot: $out", out.contains(quoted) || quotesSlot(template, slot))
                }
            }
        }
    }

    @Test
    fun `the sentences read as they should with the neutral word`() {
        fun say(q: String, key: String, slot: Int, vararg around: String): String {
            RuntimeEnvironment.setQualifiers(q)
            val id = res(key)
            val name = circleNameIn(context, id, slot, context.getString(R.string.circle_name_withheld_quoted))
            val args = around.toMutableList().apply { add(slot - 1, name) }
            return context.getString(id, *args.toTypedArray())
        }
        // German quotes notif_invite_body's circle, English doesn't.
        assertEquals("Alice hat dich zu „Kreis“ eingeladen", say("de", "notif_invite_body", 2, "Alice"))
        assertEquals("Alice invited you to join “Circle”", say("en", "notif_invite_body", 2, "Alice"))
        assertTrue(say("de", "circles_transfer_confirm", 1, "Sam").contains("von „Kreis“ an Sam"))
        assertTrue(say("fr", "circles_transfer_confirm", 1, "Sam").contains("« Cercle »"))
        assertTrue(say("es", "circles_claim_ask_body", 1).contains("«Círculo»"))
        assertTrue(say("ja", "invite_received_from_to", 2, "Alice").contains("「サークル」"))
        assertTrue(say("ko", "circles_transfer_confirm", 1, "Sam").contains("'서클'"))
        assertTrue(say("pt", "invite_received_to", 1).contains("“Círculo”"))
        assertTrue(say("zh", "circles_share_places_confirm", 2, "Sam").contains("“圈子”"))
        RuntimeEnvironment.setQualifiers("en")
    }

    @Test
    fun `every string that quotes an argument in any language is sorted, and a circle's goes through circleNameIn`() {
        // A new one fails here until it is placed: a circle's name goes through circleNameIn at its call site.
        val quoting = folders.flatMap { folder ->
            strings(folder).filter { (_, v) -> QUOTED_ARG.containsMatchIn(v.replace("\\\"", "\"").replace("\\'", "'")) }.keys
        }.toSortedSet()
        assertEquals((CIRCLE_SLOTS.keys + NOT_A_CIRCLE_NAME).toSortedSet(), quoting)
        val sources = listOf(
            "src/main/java/com/pingolin/track/ui/circles/CirclesFragment.kt",
            "src/main/java/com/pingolin/track/ui/circles/ReceivedInvitesAdapter.kt",
            "src/main/java/com/pingolin/track/util/AlertHandler.kt",
        ).joinToString("\n") { File(it).readText() }
        for ((key, slots) in CIRCLE_SLOTS) {
            for (slot in slots) {
                assertTrue("$key %$slot", Regex("""circleNameIn\((requireContext\(\)|context|words), R\.string\.$key, $slot, """).containsMatchIn(sources))
            }
        }
    }

    @Test
    fun `the rows hold the quoted word, and a hidden name is not offered for a report`() {
        val repo = File("src/main/java/com/pingolin/track/domain/repository/CircleRepository.kt").readText()
        assertTrue(repo.contains("if (dto.nameWithheld && opened != LockedCircle.PLACEHOLDER_NAME) {\n" +
            "            context.getString(com.pingolin.track.R.string.circle_name_withheld_quoted)"))
        val adapter = File("src/main/java/com/pingolin/track/ui/circles/CirclesAdapter.kt").readText()
        assertTrue(adapter.contains(
            "val reportable = !circle.isOwner && !locked && !isWithheldCircleName(context, circle.name)\n" +
                "            binding.btnReport.visibility = if (reportable) View.VISIBLE else View.GONE"))
    }

    private companion object {
        val QUOTED_ARG = Regex("""["'“”„«»「」『』‘’‚][\s  ]*%(\d+\$)?s[\s  ]*["'“”„«»「」『』‘’‚]""")

        /**
         * The texts that take a circle's name in a slot some language quotes, and those slots. An invitation's name
         * (invite_received_*, notif_invite_body) is the one it carries, never a row's today, and still goes through.
         */
        val CIRCLE_SLOTS = mapOf(
            "circles_claim_ask_body" to listOf(1),
            "circles_transfer_confirm" to listOf(1),
            "circles_share_places_title" to listOf(1),
            "circles_share_places_confirm" to listOf(1, 2),
            "invite_received_from_to" to listOf(2),
            "invite_received_to" to listOf(1),
            "notif_invite_body" to listOf(2),
        )

        /** Quoted arguments that are not a circle's name: a place, a destination, a town or what was searched. */
        val NOT_A_CIRCLE_NAME = setOf(
            "city_scope_no_match", "destination_limit_body", "destinations_cancel_body", "destinations_delete_body",
            "destinations_report_arrival_body", "map_cancelling_trip", "map_delete_place_confirm",
            "map_search_no_match_here", "notif_destination_created_for", "notif_place_moved_body",
            "places_manage_sharing_title",
        )
    }
}
