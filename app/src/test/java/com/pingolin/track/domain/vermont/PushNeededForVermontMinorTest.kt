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

package com.pingolin.track.domain.vermont

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The "Track can't share your location yet" dialog, which a Google-free phone with no notification app shows, stays for
 * a minor whose phone is in Vermont: it serves the sharing they use. Its words are then only about
 * sharing working, never about getting notifications, and it is never asked again.
 */
class PushNeededForVermontMinorTest {

    private val main = File("src/main/java/com/pingolin/track/ui/main/MainActivity.kt").readText()

    private fun body(of: String): String {
        val start = main.indexOf(of)
        assertTrue("$of not found", start >= 0)
        return main.substring(start, main.indexOf("\n    }\n", start))
    }

    @Test
    fun `a minor in Vermont reads only what sharing needs, and a dismissal is an answer`() {
        val show = body("fun showPushNeeded()")
        assertTrue(show.contains("if (vermont) R.string.push_needed_body_sharing else R.string.push_needed_body"))
        assertTrue(show.contains(".setOnCancelListener { if (vermont) sessionManager.setPushUnavailableShown(true) }"))
    }

    @Test
    fun `a delivery path coming back doesn't re-arm it for a minor in Vermont`() {
        val check = body("private fun checkPushDeliveryAvailable()")
        assertTrue(check.contains("if (sessionManager.isPushUnavailableShown() && !vermontStatus.inVermont()) sessionManager.setPushUnavailableShown(false)"))
    }

    @Test
    fun `its words are about sharing, not notifications`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        val line = Regex("""<string name="push_needed_body_sharing">(.*?)</string>""").find(strings)!!.groupValues[1]
        assertTrue(line.contains("share your location"))
        // "notification app" names what sharing needs; nothing else of notifications or alerts.
        val rest = line.replace("notification app", "")
        for (word in listOf("notification", "alert", "Circle notifications")) {
            assertFalse("'$word' in: $line", rest.contains(word, ignoreCase = true))
        }
    }
}
