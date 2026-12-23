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

import com.pingolin.track.R
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.Words

/**
 * The words of a notification row once this device has put names to it.
 *
 * The server writes every row with nobody in it, for example "Member arrived at a place", "A circle
 * member has checked in." It holds no names, since the roster and the places are
 * end-to-end encrypted. The ids it does write (`target_user_id`, `place_id`, `joined_user_id`,
 * …) are turned into names here only from what this device opens itself ([NotificationNames]),
 * and only as far as the lock-screen detail setting allows: "Notification detail" governs the
 * list the same way it governs the shade (AlertHandler.resolveDisplayMessage). An unknown
 * person is "A member", an unknown place "a place". Never "SOS": the feature asks a circle to
 * check on someone.
 *
 * Pure, so every sentence is tested without a device: the words come in [Words], in the phone's
 * language. The server's own words are read here too, never shown as they stand: they say which
 * kind of row it is.
 */
object NamedNotificationCopy {

    /**
     * The server's join notice for a newcomer shown the circle from when they joined, the
     * default (its notice for one shown the past says "They can see its location history.").
     */
    const val JOINED_FROM_NOW = "They can see its locations from now on."

    /**
     * A named join notice: who joined, which circle ([circle], null for "a circle you are in"), and what the
     * newcomer is shown, as the server's notice ([body]) says it. A notice from before says the past, which
     * they were shown then.
     */
    fun joinedCopy(words: Words, who: String, circle: String?, body: String?): String {
        val fromNow = body?.contains(JOINED_FROM_NOW) == true
        return when {
            circle != null && fromNow -> words.get(R.string.notif_joined_from_now, who, circle)
            circle != null -> words.get(R.string.notif_joined_history, who, circle)
            fromNow -> words.get(R.string.notif_joined_any_from_now, who)
            else -> words.get(R.string.notif_joined_any_history, who)
        }
    }

    /** The server's join notices, with nobody named. */
    private val JOINED_UNNAMED = setOf(
        "Someone joined a circle you are in. They can see its location history.",
        "Someone joined a circle you are in. $JOINED_FROM_NOW",
    )

    /** What the setting lets a row name. */
    enum class Detail { GENERIC, NAMES, FULL }

    fun detailOf(level: String): Detail = when (level) {
        SessionManager.NOTIF_DETAIL_GENERIC -> Detail.GENERIC
        SessionManager.NOTIF_DETAIL_NAMES -> Detail.NAMES
        else -> Detail.FULL
    }

    /**
     * What this device resolved for one row. [person] is whoever the row is about (the
     * crosser, the one checking in, the one who asked to be checked on, the responder, the
     * newcomer, the new owner, the claimant, the one who closed an alert); [personIsMe] when
     * that is this account.
     */
    data class Names(
        val person: String? = null,
        val personIsMe: Boolean = false,
        val place: String? = null,
        val circle: String? = null,
        /** A response to my request (sos_acknowledged): how many others had answered it by then. */
        val others: Int = 0,
        /** A closed alert (sos_resolved): [person] is who closed it, from the row's `closed_by`. */
        val closer: Boolean = false,
    )

    /**
     * Who is responding to a request to be checked on: "Ana is responding", "Ana and 1 other are
     * responding", "Ana and 3 others are responding".
     */
    fun respondingCopy(words: Words, who: String, others: Int): String =
        if (others <= 0) words.get(R.string.notif_responding, who)
        else words.plural(R.plurals.notif_responding_with_others, others, who, others)

    /** Who closed a request to be checked on: "Ana closed the alert". */
    fun closedCopy(words: Words, who: String): String = words.get(R.string.notif_sos_closed_by, who)

    /** A place crossing in a direction: "Alice arrived at Home", "Alice left a place" with no [place]. */
    fun crossingCopy(words: Words, arrival: Boolean, who: String, place: String?): String = when {
        place != null -> words.get(if (arrival) R.string.notif_place_arrived else R.string.notif_place_left, who, place)
        else -> words.get(if (arrival) R.string.notif_place_arrived_somewhere else R.string.notif_place_left_somewhere, who)
    }

    /**
     * Whether a place_alert row's title says an arrival (true) or a departure (false), null when it
     * says neither. The server knows which of an alert's two hashes fired and writes it there, so
     * this holds even where this device can't read the direction back off the hash. Never shown as
     * it stands: the title has nobody in it.
     */
    fun placeRowIsArrival(title: String?): Boolean? = when {
        title == null -> null
        title.contains("arrived") -> true
        title.contains("left") -> false
        else -> null
    }

    /** The server's title in the phone's language; as it stands when the app has no words for it. */
    fun titleOf(words: Words, title: String): String = when (title) {
        "Check-in" -> words.get(R.string.notif_check_in_title)
        "Someone needs attention" -> words.get(R.string.notif_sos_title_unnamed)
        "Someone is responding" -> respondingCopy(words, words.get(R.string.notif_someone), others = 0)
        "Someone asked to take over your circle" -> words.get(R.string.ownership_claim_title)
        "Circle ownership changed" -> words.get(R.string.ownership_transferred_title)
        "New circle member" -> words.get(R.string.notif_member_joined_title)
        "Destination shared" -> words.get(R.string.notif_destination_shared_title)
        "Arrived" -> words.get(R.string.notif_destination_arrived_title)
        "You've arrived!" -> words.get(R.string.notif_self_arrived_title)
        else -> title
    }

    /** The server's sentence about a request to be checked on in the phone's language; any other as it stands. */
    private fun bodyOf(words: Words, body: String?): String? {
        val member = { words.get(R.string.notif_unnamed_circle_member) }
        return when (body) {
            "A circle member asked their circle to check on them" -> words.get(R.string.notif_sos_row_body, member())
            "A circle member acknowledged your request to check on you" -> words.get(R.string.notif_sos_acknowledged_by, member())
            "A circle member marked the request to check on them resolved" -> words.get(R.string.notif_sos_resolved_body)
            else -> body
        }
    }

    /** A destination's row with nobody and nothing to name, in the words of its notification. Null for any other. */
    fun unnamedDestination(words: Words, title: String): Pair<String, String>? {
        val member = words.get(R.string.notif_unnamed_circle_member)
        val body = when (title) {
            "Destination shared" -> words.get(R.string.notif_destination_shared_new, member)
            "Arrived" -> words.get(R.string.notif_destination_arrived_theirs, member)
            "You've arrived!" -> words.get(R.string.notif_self_arrived)
            else -> return null
        }
        return titleOf(words, title) to body
    }

    /**
     * The row's (title, body) after naming. With the setting generic, or nothing resolved, nobody is named, in the
     * phone's language where the app has the words; wording this does not know stays as the server wrote it.
     */
    fun rowCopy(words: Words, type: String, title: String, body: String?, names: Names, detail: Detail): Pair<String, String?> {
        if (type == "place_alert") {
            val arrival = placeRowIsArrival(title) ?: return title to body
            // As this phone words a crossing it saw itself.
            return words.get(if (arrival) R.string.notif_place_arrival_title else R.string.notif_place_departure_title) to
                crossingCopy(
                    words, arrival,
                    who = names.person?.takeIf { detail != Detail.GENERIC } ?: words.get(R.string.notif_unnamed_member),
                    place = names.place.takeIf { detail == Detail.FULL },
                )
        }
        if (type == "member_joined") {
            val person = names.person?.takeIf { detail != Detail.GENERIC }
            // Unnamed, only the two notices it can say the same as.
            if (person == null && body !in JOINED_UNNAMED) return titleOf(words, title) to body
            return titleOf(words, title) to joinedCopy(
                words, person ?: words.get(R.string.notif_someone),
                circle = names.circle.takeIf { person != null && detail == Detail.FULL }, body = body,
            )
        }
        if (type == "check_in" && (detail == Detail.GENERIC || (names.person == null && names.place.takeIf { detail == Detail.FULL } == null))) {
            return titleOf(words, title) to checkInBody(words, body, words.get(R.string.notif_unnamed_circle_member), place = null)
        }
        val said = titleOf(words, title)
        val plain = bodyOf(words, body)
        if (detail == Detail.GENERIC) return said to plain
        val place = names.place.takeIf { detail == Detail.FULL }
        // Who is responding and who closed the alert are said even when this device can't name
        // them ("Someone"): the server's words say neither how many answered nor that anyone closed it.
        if (type == "sos_acknowledged" && (names.person != null || names.others > 0)) {
            // Only a named responder is named in the body too (as on iOS).
            return respondingCopy(words, names.person ?: words.get(R.string.notif_someone), names.others) to
                (names.person?.let { words.get(R.string.notif_sos_acknowledged_by, it) } ?: plain)
        }
        if (type == "sos_resolved" && names.closer) {
            return said to if (names.personIsMe) words.get(R.string.notif_sos_closed_by_you)
                else closedCopy(words, names.person ?: words.get(R.string.notif_someone))
        }
        if (names.person == null && !names.personIsMe && place == null) return said to plain
        val who = names.person ?: words.get(R.string.notif_unnamed_member)
        return when (type) {
            "check_in" -> said to checkInBody(words, body, who, place)
            "sos_alert" -> if (names.person == null) said to plain
                else words.get(R.string.notif_sos_title, who) to words.get(R.string.notif_sos_row_body, who)
            "sos_resolved" -> when {
                names.personIsMe -> said to words.get(R.string.notif_sos_your_request_resolved)
                names.person != null -> said to words.get(R.string.notif_sos_their_request_resolved, who)
                else -> said to plain
            }
            "circle_ownership_transferred" -> when {
                names.personIsMe -> said to words.get(R.string.ownership_transferred_to_you)
                names.person == null -> said to plain
                // The server's words to the former owner.
                body?.startsWith("You did not respond") == true -> said to words.get(R.string.ownership_transferred_from_you, who)
                else -> said to words.get(R.string.ownership_transferred_to, who)
            }
            "circle_ownership_claim" -> if (names.person == null) said to plain
                else words.get(R.string.ownership_claim_row_title, who) to plain
            else -> said to plain
        }
    }

    /**
     * A check-in's body from the server's three ("A circle member has checked in." /
     * "…checked in safely." / "…confirmed they are OK."): the same sentence with the name,
     * and where they checked in when the setting allows.
     */
    private fun checkInBody(words: Words, body: String?, who: String, place: String?): String? = when (checkInTypeOf(body)) {
        "safe_arrival" -> place?.let { words.get(R.string.notif_row_checked_in_safely_at, who, it) }
            ?: words.get(R.string.notif_row_checked_in_safely, who)
        "emergency_ok" -> words.get(R.string.notif_row_confirmed_ok, who)
        "general" -> place?.let { words.get(R.string.notif_row_checked_in_at, who, it) }
            ?: words.get(R.string.notif_row_checked_in, who)
        else -> body
    }

    /** The check-in's kind, read back from the server's body; null for words it doesn't write. */
    fun checkInTypeOf(body: String?): String? = when (body) {
        "A circle member has checked in safely." -> "safe_arrival"
        "A circle member has confirmed they are OK." -> "emergency_ok"
        "A circle member has checked in." -> "general"
        else -> null
    }
}
