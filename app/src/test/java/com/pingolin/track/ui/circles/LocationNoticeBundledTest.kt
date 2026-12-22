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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The notice the app falls back to when it cannot fetch the served one is the served text
 * itself, byte for byte, in the app's language. This is v1.8: "Who can read it" says that
 * someone under 18 is seen only by the people in the circle they choose; "Who handles it on the
 * way" says where Pingolin LLC and its servers are and who may obtain what is held unencrypted;
 * "How long we keep it" says the last location you shared is kept for up to 12 months; and
 * "Stopping" says a minor's history shows only from the moment they turn it on. English is
 * res/raw/location_notice_v1_8.md and each other language res/raw-<language>/ under the same
 * name: the server's files, each with its size and
 * SHA-256 pinned here and in the iOS app's ConsentMembershipTests.
 *
 * A new notice version means copying the server's new notice texts into these folders as
 * `location_notice_v*.md` and pinning their hashes here. A copy is never edited.
 */
class LocationNoticeBundledTest {

    private val file = File("src/main/res/raw/location_notice_v1_8.md")

    /** Each folder's copy: the version it declares, its size and its SHA-256, as the server's file. */
    private val copies = mapOf(
        "raw" to Triple("1.8", 1857, "558bb06943c205b8b58ffda74a546ece3a7ee740aa66ea5273f2ed720fa3ff16"),
        "raw-fr" to Triple("1.8-fr", 2374, "1f9ab5e76875afb7058651c3e28601d1061ca3ff7152da4a7806fb4d6706e323"),
        "raw-de" to Triple("1.8-de", 2242, "92c8b50e1c6c87bd7c0646ec63f0fe20a3e94d2882c5a8fade220daaba454887"),
        "raw-es" to Triple("1.8-es", 2172, "319ec2d239d485f349073deb7878ce29fb8574313e532962acc0bc487f103752"),
        "raw-ja" to Triple("1.8-ja", 2606, "eade05b0886d53c8b65ce0d8db8a5eb80287493f7a55f060026703c867b4b8b2"),
        "raw-ko" to Triple("1.8-ko", 2331, "2eec7df5f93013f722dfb30ac09d8e2f04136e582b0dd1538d397e7b66ce4b43"),
        "raw-pt" to Triple("1.8-pt", 2230, "811e973295af3d9ca7637ea552b7398af6003f7e764236c2db266b3082a0220e"),
        "raw-b+zh+Hans" to Triple("1.8-zh", 1896, "d1ddaf5215ae83a2acaba0c1ccd66ffcfbe292752756d9f46f626e71f95e20e4"),
    )

    @Test
    fun `each bundled notice is the served v1_8 text in its language, byte for byte`() {
        for ((folder, pin) in copies) {
            val copy = File("src/main/res/$folder/location_notice_v1_8.md")
            val bytes = copy.readBytes()
            val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals(folder, pin.third, sha256)
            assertEquals(folder, pin.second, bytes.size)
            assertEquals(folder, pin.first, LocationConsentDialog.versionOf(copy.readText()))
            // One fallback only: no older copy left beside it to be shown by mistake.
            assertEquals(folder, listOf("location_notice_v1_8.md"),
                File("src/main/res/$folder").list()!!.filter { it.startsWith("location_notice") })
            // The dialog stops at the question's heading, which every language keeps in English.
            assertEquals(folder, 1, copy.readText().lines().count { it == "## The question" })
        }
        // No raw folder holds a notice the pins above don't name.
        val holding = File("src/main/res").list()!!
            .filter { (it == "raw" || it.startsWith("raw-")) && File("src/main/res/$it").list()!!.any { name -> name.startsWith("location_notice") } }
        assertEquals(copies.keys.sorted(), holding.sorted())
    }

    @Test
    fun `it declares its own version, and the membership sentence comes before the question`() {
        val text = file.readText()
        assertEquals("1.8", LocationConsentDialog.versionOf(text))
        // v1.8: someone under 18 chooses who sees them; history starts off; someone who joins later sees from the
        // day they join, unless shown the history.
        assertTrue(text.contains("Everyone in this circle sees where you are now; if you're under 18, only the\npeople in it you choose. They see where you've been only once you turn\nlocation history on, and someone who joins later sees that from the day they\njoin, unless the person inviting them chooses to show them your history too.\n"))
        // v1.8: a minor's history only from the moment they turn it on.
        assertTrue(text.contains("of it, including the time it was off; if you're under 18, only what comes\nafter you turn it on. We enforce both on our servers, not just in the app.\n"))
        assertFalse(text.contains("read back"))
        val sentence = text.indexOf("Sharing your location is part of being in a circle.")
        val question = text.indexOf("## The question")
        assertTrue("sentence at $sentence, question at $question", sentence in 0 until question)
        // v1.4 and later: an owner's ways out, on their own line after it.
        assertTrue(text.contains("you leave the circle.\nAs its owner, you delete it, or transfer ownership and then leave.\n"))
    }

    /** The sentence ends at "anywhere."; and no key talk is left in what people read. */
    @Test
    fun `it says what happens without talking about keys, and no longer says we can't read it`() {
        val text = file.readText()
        assertTrue(text.contains("Your position is encrypted on your phone before it goes anywhere.\nTravelling alongside"))
        assertFalse("\"we can't read it.\" is gone", Regex("can.t\\s+read it").containsMatchIn(text))
        assertTrue("key talk: " + Regex("\\bkeys?\\b", RegexOption.IGNORE_CASE).find(text)?.value,
            !Regex("\\bkeys?\\b", RegexOption.IGNORE_CASE).containsMatchIn(text))
    }
}
