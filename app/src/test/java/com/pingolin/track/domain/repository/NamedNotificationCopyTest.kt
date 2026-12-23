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

package com.pingolin.track.domain.repository

import com.pingolin.track.domain.repository.NamedNotificationCopy.Detail
import com.pingolin.track.domain.repository.NamedNotificationCopy.Names
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The words of a named notification row, which the app fills in with names and places itself:
 * from the server's own nameless text and what this device resolved, as far as "Notification
 * detail" allows.
 */
class NamedNotificationCopyTest {

    private fun copy(type: String, title: String, body: String?, names: Names, detail: Detail = Detail.FULL) =
        NamedNotificationCopy.rowCopy(com.pingolin.track.testutil.EnglishWords, type, title, body, names, detail)

    @Test
    fun `an arrival and a departure name the person and the place`() {
        assertEquals(
            "Arrival" to "Alice arrived at Home",
            copy("place_alert", "Member arrived at a place", null, Names(person = "Alice", place = "Home")),
        )
        assertEquals(
            "Departure" to "Alice left Home",
            copy("place_alert", "Member left a place", null, Names(person = "Alice", place = "Home")),
        )
    }

    @Test
    fun `names only says who, never where, and a missing half falls back to plain words`() {
        assertEquals(
            "Departure" to "Alice left a place",
            copy("place_alert", "Member left a place", null, Names(person = "Alice", place = "Home"), Detail.NAMES),
        )
        assertEquals(
            "Arrival" to "A member arrived at Home",
            copy("place_alert", "Member arrived at a place", null, Names(place = "Home")),
        )
    }

    @Test
    fun `generic, or nothing resolved, a crossing names nobody and nothing`() {
        for (named in listOf(Names(person = "Alice", place = "Home") to Detail.GENERIC, Names() to Detail.FULL)) {
            assertEquals("Arrival" to "A member arrived at a place", copy("place_alert", "A member arrived at a place", null, named.first, named.second))
            assertEquals("Departure" to "A member left a place", copy("place_alert", "A member left a place", null, named.first, named.second))
            assertEquals("no way said", "Place Alert" to null, copy("place_alert", "Place Alert", null, named.first, named.second))
        }
    }

    @Test
    fun `generic, or nothing resolved, a join says someone, and what they can see`() {
        for (seen in listOf("They can see its location history.", "They can see its locations from now on.")) {
            val body = "Someone joined a circle you are in. $seen"
            val said = "New circle member" to body
            assertEquals(said, copy("member_joined", "New circle member", body, Names(person = "Ana", circle = "Family"), Detail.GENERIC))
            assertEquals(said, copy("member_joined", "New circle member", body, Names(circle = "Family")))
        }
        assertEquals("other words stay", "New circle member" to "Someone joined.", copy("member_joined", "New circle member", "Someone joined.", Names()))
    }

    /** Each word answered with its own name, so that what still comes from the server shows. */
    private val named = object : com.pingolin.track.util.Words {
        private fun of(id: Int) = com.pingolin.track.R.string::class.java.fields.first { it.getInt(null) == id }.name
        override fun get(id: Int, vararg args: Any): String = (listOf(of(id)) + args).joinToString(" ")
        override fun plural(id: Int, count: Int, vararg args: Any): String = "plural"
    }

    @Test
    fun `rows that name nobody are in the app's own words, none of the server's`() {
        fun said(type: String, title: String, body: String?) = NamedNotificationCopy.rowCopy(named, type, title, body, Names(), Detail.GENERIC)
        assertEquals(
            "notif_place_departure_title" to "notif_place_left_somewhere notif_unnamed_member",
            said("place_alert", "A member left a place", null),
        )
        assertEquals(
            "notif_member_joined_title" to "notif_joined_any_from_now notif_someone",
            said("member_joined", "New circle member", "Someone joined a circle you are in. They can see its locations from now on."),
        )
        assertEquals(
            "notif_destination_shared_title" to "notif_destination_shared_new notif_unnamed_circle_member",
            NamedNotificationCopy.unnamedDestination(named, "Destination shared"),
        )
        assertEquals(
            "notif_destination_arrived_title" to "notif_destination_arrived_theirs notif_unnamed_circle_member",
            NamedNotificationCopy.unnamedDestination(named, "Arrived"),
        )
        assertEquals("notif_self_arrived_title" to "notif_self_arrived", NamedNotificationCopy.unnamedDestination(named, "You've arrived!"))
        assertEquals(null, NamedNotificationCopy.unnamedDestination(named, "Something else"))
        for ((body, word) in listOf(
            "A circle member has checked in." to "notif_row_checked_in",
            "A circle member has checked in safely." to "notif_row_checked_in_safely",
            "A circle member has confirmed they are OK." to "notif_row_confirmed_ok",
        )) assertEquals("notif_check_in_title" to "$word notif_unnamed_circle_member", said("check_in", "Check-in", body))
        assertEquals(
            "notif_sos_title_unnamed" to "notif_sos_row_body notif_unnamed_circle_member",
            said("sos_alert", "Someone needs attention", "A circle member asked their circle to check on them"),
        )
        assertEquals(
            "notif_responding notif_someone" to "notif_sos_acknowledged_by notif_unnamed_circle_member",
            said("sos_acknowledged", "Someone is responding", "A circle member acknowledged your request to check on you"),
        )
        assertEquals(
            "the title has no words yet", "Alert resolved" to "notif_sos_resolved_body",
            said("sos_resolved", "Alert resolved", "A circle member marked the request to check on them resolved"),
        )
        assertEquals("ownership_claim_title" to "Refuse by Oct 28.", said("circle_ownership_claim", "Someone asked to take over your circle", "Refuse by Oct 28."))
        assertEquals("ownership_transferred_title" to "b", said("circle_ownership_transferred", "Circle ownership changed", "b"))
    }

    @Test
    fun `generic, or nothing resolved, keeps the server's words for the rest`() {
        assertEquals(
            "Check-in" to "A circle member has checked in.",
            copy("check_in", "Check-in", "A circle member has checked in.", Names(place = "Home"), Detail.NAMES),
        )
    }

    @Test
    fun `a check-in says who, and where at full detail, in the server's three sentences`() {
        assertEquals(
            "Check-in" to "Alice has checked in at Home.",
            copy("check_in", "Check-in", "A circle member has checked in.", Names(person = "Alice", place = "Home")),
        )
        assertEquals(
            "Check-in" to "Alice has checked in safely at Home.",
            copy("check_in", "Check-in", "A circle member has checked in safely.", Names(person = "Alice", place = "Home")),
        )
        assertEquals(
            "Check-in" to "Alice has confirmed they are OK.",
            copy("check_in", "Check-in", "A circle member has confirmed they are OK.", Names(person = "Alice", place = "Home")),
        )
        assertEquals(
            "Check-in" to "Alice has checked in.",
            copy("check_in", "Check-in", "A circle member has checked in.", Names(person = "Alice", place = "Home"), Detail.NAMES),
        )
        // Words it doesn't know are left as the server wrote them.
        assertEquals(
            "Check-in" to "Something new.",
            copy("check_in", "Check-in", "Something new.", Names(person = "Alice")),
        )
    }

    @Test
    fun `asking to be checked on, and the answer, name the person once known`() {
        assertEquals(
            "Alice needs attention" to "Alice asked their circle to check on them",
            copy("sos_alert", "Someone needs attention", "A circle member asked their circle to check on them", Names(person = "Alice")),
        )
        assertEquals(
            "Bob is responding" to "Bob acknowledged your request to check on you",
            copy("sos_acknowledged", "Someone is responding", "A circle member acknowledged your request to check on you", Names(person = "Bob")),
        )
        // Nobody resolved: the server's words.
        assertEquals(
            "Someone is responding" to "A circle member acknowledged your request to check on you",
            copy("sos_acknowledged", "Someone is responding", "A circle member acknowledged your request to check on you", Names()),
        )
    }

    @Test
    fun `who is responding - one, several, and someone this device can't name`() {
        val title = "Someone is responding"
        val body = "A circle member acknowledged your request to check on you"
        assertEquals(
            "Bob and 1 other are responding" to "Bob acknowledged your request to check on you",
            copy("sos_acknowledged", title, body, Names(person = "Bob", others = 1)),
        )
        assertEquals(
            "Bob and 3 others are responding" to "Bob acknowledged your request to check on you",
            copy("sos_acknowledged", title, body, Names(person = "Bob", others = 3)),
        )
        // Someone this device can't name: the count, and the server's own body (as web and iOS).
        assertEquals(
            "Someone and 2 others are responding" to body,
            copy("sos_acknowledged", title, body, Names(others = 2)),
        )
        // There is no place to drop, so names only says who as well; generic keeps the server's words.
        assertEquals(
            "Bob and 1 other are responding" to "Bob acknowledged your request to check on you",
            copy("sos_acknowledged", title, body, Names(person = "Bob", others = 1), Detail.NAMES),
        )
        assertEquals(title to body, copy("sos_acknowledged", title, body, Names(person = "Bob", others = 1), Detail.GENERIC))
    }

    @Test
    fun `a closed alert says who closed it when the row says so`() {
        val body = "A circle member marked the request to check on them resolved"
        assertEquals("Alert resolved" to "Bob closed the alert", copy("sos_resolved", "Alert resolved", body, Names(person = "Bob", closer = true)))
        assertEquals("Alert resolved" to "Someone closed the alert", copy("sos_resolved", "Alert resolved", body, Names(closer = true)))
        assertEquals("Alert resolved" to "You closed the alert", copy("sos_resolved", "Alert resolved", body, Names(personIsMe = true, closer = true)))
        assertEquals(
            "Alert resolved" to "Bob closed the alert",
            copy("sos_resolved", "Alert resolved", body, Names(person = "Bob", closer = true), Detail.NAMES),
        )
        assertEquals("Alert resolved" to body, copy("sos_resolved", "Alert resolved", body, Names(person = "Bob", closer = true), Detail.GENERIC))
    }

    @Test
    fun `respondingCopy counts the others, and closedCopy says who`() {
        assertEquals("Ana is responding", NamedNotificationCopy.respondingCopy(com.pingolin.track.testutil.EnglishWords, "Ana", 0))
        assertEquals("Ana is responding", NamedNotificationCopy.respondingCopy(com.pingolin.track.testutil.EnglishWords, "Ana", -1))
        assertEquals("Ana and 1 other are responding", NamedNotificationCopy.respondingCopy(com.pingolin.track.testutil.EnglishWords, "Ana", 1))
        assertEquals("Ana and 4 others are responding", NamedNotificationCopy.respondingCopy(com.pingolin.track.testutil.EnglishWords, "Ana", 4))
        assertEquals("Ana closed the alert", NamedNotificationCopy.closedCopy(com.pingolin.track.testutil.EnglishWords, "Ana"))
    }

    @Test
    fun `an older resolved row, with no closed_by, still names whose request it was`() {
        val body = "A circle member marked the request to check on them resolved"
        assertEquals(
            "Alert resolved" to "Alice's request to be checked on was marked resolved",
            copy("sos_resolved", "Alert resolved", body, Names(person = "Alice")),
        )
        assertEquals(
            "Alert resolved" to "Your request to be checked on was marked resolved",
            copy("sos_resolved", "Alert resolved", body, Names(personIsMe = true)),
        )
    }

    @Test
    fun `a newcomer is named, with the circle at full detail`() {
        val body = "Someone joined a circle you are in. They can see its location history."
        assertEquals(
            "New circle member" to "Ana joined Family. They can see its location history.",
            copy("member_joined", "New circle member", body, Names(person = "Ana", circle = "Family")),
        )
        assertEquals(
            "New circle member" to "Ana joined a circle you are in. They can see its location history.",
            copy("member_joined", "New circle member", body, Names(person = "Ana", circle = "Family"), Detail.NAMES),
        )
    }

    @Test
    fun `a newcomer shown the circle from when they joined is named with that sentence`() {
        val body = "Someone joined a circle you are in. They can see its locations from now on."
        assertEquals(
            "New circle member" to "Ana joined Family. They can see its locations from now on.",
            copy("member_joined", "New circle member", body, Names(person = "Ana", circle = "Family")),
        )
        assertEquals(
            "New circle member" to "Ana joined a circle you are in. They can see its locations from now on.",
            copy("member_joined", "New circle member", body, Names(person = "Ana", circle = "Family"), Detail.NAMES),
        )
    }

    @Test
    fun `ownership changes say who asked and who owns it now`() {
        assertEquals(
            "Bob asked to take over your circle" to "Refuse by Oct 28.",
            copy("circle_ownership_claim", "Someone asked to take over your circle", "Refuse by Oct 28.", Names(person = "Bob")),
        )
        assertEquals(
            "Circle ownership changed" to "You did not respond to the request, so this circle has been transferred to Bob.",
            copy(
                "circle_ownership_transferred", "Circle ownership changed",
                "You did not respond to the request, so this circle has been transferred to an admin.", Names(person = "Bob"),
            ),
        )
        assertEquals(
            "Circle ownership changed" to "Bob is now this circle's owner. The previous owner did not respond to a request to take it over.",
            copy(
                "circle_ownership_transferred", "Circle ownership changed",
                "This circle has a new owner. The previous owner did not respond to a request to take it over.", Names(person = "Bob"),
            ),
        )
        assertEquals(
            "Circle ownership changed" to "You are now this circle's owner. The previous owner did not respond to a request to take it over.",
            copy(
                "circle_ownership_transferred", "Circle ownership changed",
                "This circle has a new owner. The previous owner did not respond to a request to take it over.", Names(personIsMe = true),
            ),
        )
    }

    @Test
    fun `no named sentence says SOS or emergency`() {
        val types = listOf("place_alert", "check_in", "sos_alert", "sos_acknowledged", "sos_resolved", "member_joined",
            "circle_ownership_transferred", "circle_ownership_claim")
        for (type in types) {
            val (title, body) = copy(type, "Member arrived at a place", "A circle member has checked in.", Names(person = "Alice", place = "Home", circle = "Family"))
            listOf("SOS", "emergency").forEach { word ->
                assertFalse("$type: $title / $body", "$title $body".contains(word, ignoreCase = true))
            }
        }
    }

    @Test
    fun `a check-in's kind is read back from the server's words, and only those`() {
        assertEquals("safe_arrival", NamedNotificationCopy.checkInTypeOf("A circle member has checked in safely."))
        assertEquals("emergency_ok", NamedNotificationCopy.checkInTypeOf("A circle member has confirmed they are OK."))
        assertEquals("general", NamedNotificationCopy.checkInTypeOf("A circle member has checked in."))
        assertEquals(null, NamedNotificationCopy.checkInTypeOf(null))
        assertEquals(null, NamedNotificationCopy.checkInTypeOf("Alice says hi"))
    }

    @Test
    fun `the detail setting maps to what a row may name, full when unknown`() {
        assertEquals(Detail.GENERIC, NamedNotificationCopy.detailOf("generic"))
        assertEquals(Detail.NAMES, NamedNotificationCopy.detailOf("names"))
        assertEquals(Detail.FULL, NamedNotificationCopy.detailOf("full"))
        assertEquals(Detail.FULL, NamedNotificationCopy.detailOf("anything else"))
    }

    @Test
    fun `a place row's title says which way, in each wording the server has used`() {
        assertEquals(true, NamedNotificationCopy.placeRowIsArrival("A member arrived at a place"))
        assertEquals(false, NamedNotificationCopy.placeRowIsArrival("A member left a place"))
        assertEquals(true, NamedNotificationCopy.placeRowIsArrival("Member arrived at a place"))
        assertEquals(false, NamedNotificationCopy.placeRowIsArrival("Member left a place"))
        assertEquals(null, NamedNotificationCopy.placeRowIsArrival("Place alert"))
        assertEquals(null, NamedNotificationCopy.placeRowIsArrival(null))
    }
}
