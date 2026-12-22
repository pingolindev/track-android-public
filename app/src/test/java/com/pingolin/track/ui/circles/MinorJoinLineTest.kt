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

import android.os.Looper
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.pingolin.track.R
import com.pingolin.track.data.remote.dto.ReceivedInviteResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/**
 * Where a known minor accepts an invitation or agrees to the location notice, one line says they choose who in the
 * circle sees them. The notice's own text is left whole.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MinorJoinLineTest {

    private val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get().also {
        it.setTheme(R.style.Theme_Track)
    }

    private fun cardLine(minor: Boolean): String {
        val adapter = ReceivedInvitesAdapter(onAcceptClick = {}, onDeclineClick = {})
        adapter.setKnownMinor(minor)
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        holder.bind(
            ReceivedInviteResponse(
                id = "i-1", circleId = "c-1", invitedBy = "u-1", inviteType = "email",
                createdDayBucket = 20_000, expiresDayBucket = 20_007, hasEncryptedKey = true,
                inviterDisplayName = "Sam",
            ),
        )
        return holder.itemView.findViewById<TextView>(R.id.tvJoinMeans).text.toString()
    }

    @Test
    fun `the invitation says everyone sees an adult, and that a minor chooses`() {
        assertEquals(activity.getString(R.string.invite_join_means), cardLine(minor = false))
        assertEquals(
            "You choose who in the circle sees your location. Your history is shared only if you turn it on.",
            cardLine(minor = true),
        )
    }

    private fun notice(minor: Boolean): androidx.appcompat.app.AlertDialog {
        LocationConsentDialog.show(
            activity, "Rivera Family", null, LocationConsentDialog.Purpose.JOIN,
            onGrant = {}, onDecline = {}, minorChooses = minor,
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
    }

    private fun texts(column: android.view.ViewGroup, from: Int) =
        (from until column.childCount).map { (column.getChildAt(it) as TextView).text.toString() }

    @Test
    fun `the notice has the minor's line first, apart from its own text, which stays whole`() {
        val line = notice(minor = true).findViewById<TextView>(R.id.tvMinorChooses)!!
        assertEquals("You choose who in the circle sees your location.", line.text.toString())
        // First in the body, before the notice's first heading.
        val minorColumn = line.parent as android.view.ViewGroup
        assertEquals(0, minorColumn.indexOfChild(line))

        val adult = notice(minor = false)
        assertNull("an adult's notice has no such line", adult.findViewById<TextView>(R.id.tvMinorChooses))
        // Below it, the notice exactly as an adult reads it.
        val first = texts(minorColumn, 1).first()
        val adultColumn = findText(adult.window!!.decorView, first)!!.parent as android.view.ViewGroup
        assertTrue(texts(adultColumn, 0).size > 3)
        assertEquals(texts(adultColumn, 0), texts(minorColumn, 1))
    }

    /** The first TextView under [root] that reads [text]. */
    private fun findText(root: android.view.View, text: String): TextView? {
        if (root is TextView && root.text.toString() == text) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) findText(root.getChildAt(i), text)?.let { return it }
        }
        return null
    }

    @Test
    fun `the line is in every language, and so is the card's`() {
        for (lang in listOf("de", "es", "fr", "ja", "ko", "pt", "b+zh+Hans")) {
            val strings = File("src/main/res/values-$lang/strings.xml").readText()
            assertTrue(lang, strings.contains("name=\"minor_join_choose\""))
            assertTrue(lang, strings.contains("name=\"invite_join_means_minor\""))
        }
    }
}
