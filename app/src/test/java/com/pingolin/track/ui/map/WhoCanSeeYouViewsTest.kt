/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.ui.map

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import com.google.android.material.button.MaterialButton
import com.pingolin.track.R
import com.pingolin.track.databinding.SheetWhoCanSeeYouBinding
import com.pingolin.track.domain.whocansee.SignCircle
import com.pingolin.track.domain.whocansee.SignState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The sign's pill in each of its states, and its sheet with real cards, laid out in the app's theme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class WhoCanSeeYouViewsTest {

    private val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get().apply { setTheme(R.style.Theme_Track) }

    // On its own: the map's layout needs MapLibre's native library (MapLayout stands a plain view in for it).
    private fun pill(state: SignState): MaterialButton =
        MaterialButton(activity).apply { visibility = View.GONE }.also { WhoCanSeeYouPill.show(it, state) }

    @Test
    fun `the pill says the count and describes the rest, in each state`() {
        val sharing = pill(SignState.Sharing(4, null))
        assertEquals("4 can see you", sharing.text.toString())
        assertEquals("4 people can see your location. Show who.", sharing.contentDescription)
        assertEquals(View.VISIBLE, sharing.visibility)
        assertNotNull(sharing.icon)

        val one = pill(SignState.Sharing(1, null))
        assertEquals("1 person can see your location. Show who.", one.contentDescription)

        val zone = pill(SignState.Sharing(2, "Home"))
        assertEquals("2 can see you", zone.text.toString())
        assertEquals("2 people see your privacy zone's center. Show who.", zone.contentDescription)

        val paused = pill(SignState.Paused)
        assertEquals("Paused", paused.text.toString())
        assertEquals("Sharing is paused in every circle. Show who can see you.", paused.contentDescription)

        val notSending = pill(SignState.NotSending)
        assertEquals("Not sending", notSending.text.toString())
        assertEquals("Track can't send your location. Show who can see you.", notSending.contentDescription)
        assertTrue("outlined amber", notSending.strokeWidth > 0)

        val onlyYou = pill(SignState.OnlyYou)
        assertEquals("Only you", onlyYou.text.toString())
        assertEquals("Only you see your location. Show more.", onlyYou.contentDescription)
        assertNull(onlyYou.icon)
    }

    private fun sheet(sign: Sign): Pair<SheetWhoCanSeeYouBinding, MutableList<String>> {
        val inflater = LayoutInflater.from(activity)
        val b = SheetWhoCanSeeYouBinding.inflate(inflater)
        val opened = mutableListOf<String>()
        WhoCanSeeYouSheetContent.bind(b, sign, inflater) { opened += it }
        return b to opened
    }

    private fun texts(view: View): List<String> =
        if (view is TextView) listOf(view.text.toString()) else (view as? android.view.ViewGroup)?.children?.flatMap { texts(it) }?.toList().orEmpty()

    @Test
    fun `the sheet says who sees what, circle by circle, and each opens its privacy settings`() {
        val family = SignCircle("family", "Family", listOf("m", "d"), listOf("Mum", "Dad"), paused = false,
            approximateMiles = null, historyVisible = false, alertsAllowed = true)
        val club = SignCircle("club", "Climbing club", listOf("a"), listOf("Alex"), paused = false,
            approximateMiles = 5, historyVisible = true, alertsAllowed = false)
        val (b, opened) = sheet(Sign(SignState.Sharing(3, "Home"), listOf(family, club)))

        assertEquals("3 people see where you are now.", b.tvSignSummary.text.toString())
        assertEquals("You're in Home. Your circles see its center.", b.tvSignZone.text.toString())
        assertEquals(2, b.signCircles.childCount)
        val first = texts(b.signCircles.getChildAt(0))
        assertTrue(first.containsAll(listOf("Family", "Exact", "Mum and Dad", "Where you are now", "Not where you've been",
            "They can set alerts about you", "Privacy settings")))
        val second = texts(b.signCircles.getChildAt(1))
        assertTrue(second.toString(), second.containsAll(listOf("Climbing club", "Approximate", "Alex", "Roughly where you are, within 5 mi",
            "Where you've been", "They can't set alerts about you")))

        b.signCircles.getChildAt(1).findViewById<View>(R.id.btnSignPrivacy).performClick()
        assertEquals(listOf("club"), opened)
    }

    @Test
    fun `a paused circle says so, and the other states have their own lines`() {
        val paused = SignCircle("family", "Family", listOf("m"), listOf("Mum"), paused = true,
            approximateMiles = 2, historyVisible = true, alertsAllowed = true)
        val (b, _) = sheet(Sign(SignState.Paused, listOf(paused)))
        assertEquals("Sharing is paused in every circle.", b.tvSignSummary.text.toString())
        assertEquals(View.GONE, b.tvSignZone.visibility)
        val card = texts(b.signCircles.getChildAt(0))
        assertTrue(card.containsAll(listOf("Paused", "Nothing new while you're paused")))

        assertEquals("Track can't send your location now. Your circles see your last one.",
            sheet(Sign(SignState.NotSending, listOf(paused))).first.tvSignSummary.text.toString())
        val (none, _) = sheet(Sign(SignState.OnlyYou, emptyList()))
        assertEquals("Nobody else sees your location.", none.tvSignSummary.text.toString())
        assertEquals(0, none.signCircles.childCount)
        assertEquals("You're in a privacy zone. Your circles see its center.",
            sheet(Sign(SignState.Sharing(1, ""), listOf(paused.copy(paused = false)))).first.tvSignZone.text.toString())
    }
}
