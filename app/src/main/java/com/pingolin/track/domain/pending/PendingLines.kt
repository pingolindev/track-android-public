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

package com.pingolin.track.domain.pending

import androidx.annotation.PluralsRes
import com.pingolin.track.R
import com.pingolin.track.util.Words

/**
 * Every line a change waiting to sync shows, in [Words]' language (the phone's).
 */
object PendingLines {

    /** How a change is named in the lines about it: "{what}", and inside a sentence for
     * [cancelledMaybeSent].
     */
    data class Subject(
        val what: String,
        val whatLower: String,
        /** What [deleted] says was deleted. */
        val thing: Thing,
    )

    /** What a change is about, for [deleted]: a place or a member by name, or one of these. */
    sealed interface Thing {
        data class Named(val name: String) : Thing
        /** A member whose name this phone doesn't know: their lines are whole sentences of their own. */
        data object Someone : Thing
        data object Invitation : Thing
        data object Place : Thing
        data object Destination : Thing
        data object Alert : Thing
    }

    /** The tag a waiting item carries. */
    fun tag(words: Words) = words.get(R.string.circles_pending_title)

    // Waiting, in place, with the tag and Cancel.
    fun invite(words: Words, email: String) = words.get(R.string.pending_waiting_invite, email)
    // A blank name is a member this phone doesn't know by name: the unnamed sentence, never a stand-in in a name's place.
    fun makeAdmin(words: Words, name: String) =
        if (name.isBlank()) words.get(R.string.pending_waiting_make_admin_unnamed) else words.get(R.string.pending_waiting_make_admin, name)
    fun letIn(words: Words, name: String) =
        if (name.isBlank()) words.get(R.string.pending_waiting_let_in_unnamed) else words.get(R.string.pending_waiting_let_in, name)
    fun renew(words: Words, email: String) = words.get(R.string.pending_waiting_renew, email)

    /** The invite and renewal lines when the address couldn't be checked. */
    fun inviteWhenChecked(words: Words, email: String) = words.get(R.string.pending_waiting_invite_when_checked, email)
    fun renewWhenChecked(words: Words, email: String) = words.get(R.string.pending_waiting_renew_when_checked, email)
    fun checkIn(words: Words) = words.get(R.string.pending_waiting_check_in)
    fun destination(words: Words, name: String?, circle: String) =
        if (name == null) words.get(R.string.pending_waiting_destination, circle)
        else words.get(R.string.pending_waiting_destination_named, name, circle)
    fun arrived(words: Words) = words.get(R.string.pending_waiting_arrived)
    fun sharePlace(words: Words, place: String, circle: String) = words.get(R.string.pending_waiting_share_place, place, circle)
    fun copyPlaces(words: Words, place: String, circle: String) = words.get(R.string.pending_waiting_copy_place, place, circle)
    /** All of a circle's [n] places. */
    fun copyPlaces(words: Words, n: Int, circle: String) = words.plural(R.plurals.pending_waiting_copy_places, n, n, circle)
    fun editPlace(words: Words, place: String) = words.get(R.string.pending_waiting_edit_place, place)
    fun newAlert(words: Words) = words.get(R.string.pending_waiting_new_alert)
    fun alertChange(words: Words) = words.get(R.string.pending_waiting_alert_change)

    // A pending item's state.
    fun sending(words: Words) = words.get(R.string.pending_sending)
    fun cancelling(words: Words) = words.get(R.string.pending_cancelling)
    fun waitingForPassword(words: Words) = words.get(R.string.pending_waiting_for_password)

    /** On the circle's "Waiting to sync" notice. */
    fun count(words: Words, n: Int) = words.plural(R.plurals.circles_changes_waiting, n, n)

    // Not done; one line replaces the pending item.
    fun tooOld(words: Words, s: Subject) = words.get(R.string.pending_too_old, s.what)
    fun alreadyIn(words: Words, email: String, circle: String) = words.get(R.string.pending_already_in, email, circle)
    fun alreadyInvited(words: Words, email: String, circle: String) = words.get(R.string.pending_already_invited, email, circle)
    fun alreadyLetIn(words: Words, name: String) =
        if (name.isBlank()) words.get(R.string.pending_already_let_in_unnamed) else words.get(R.string.pending_already_let_in, name)
    fun alreadyShared(words: Words, place: String, circle: String) = words.get(R.string.pending_already_shared, place, circle)
    /** [name]: null or blank for a member whose name this phone doesn't have. */
    fun memberLeft(words: Words, s: Subject, name: String?, circle: String) =
        if (name.isNullOrBlank()) words.get(R.string.pending_member_left_unnamed, s.what, circle)
        else words.get(R.string.pending_member_left, s.what, name, circle)
    fun invitationEnded(words: Words, email: String) = words.get(R.string.pending_invitation_ended, email)
    fun deleted(words: Words, s: Subject) = when (val thing = s.thing) {
        is Thing.Named -> words.get(R.string.pending_deleted_named, s.what, thing.name)
        Thing.Someone -> words.get(R.string.pending_deleted_someone, s.what)
        Thing.Invitation -> words.get(R.string.pending_deleted_invitation, s.what)
        Thing.Place -> words.get(R.string.pending_deleted_place, s.what)
        Thing.Destination -> words.get(R.string.pending_deleted_destination, s.what)
        Thing.Alert -> words.get(R.string.pending_deleted_alert, s.what)
    }
    fun placeChanged(words: Words, place: String) = words.get(R.string.pending_place_changed, place)
    /** [placeChanged]'s line for an alert change, in the singular. */
    fun alertChanged(words: Words) = words.get(R.string.pending_alert_changed)
    fun notOwner(words: Words, s: Subject, circle: String) = words.get(R.string.pending_not_owner, s.what, circle)

    /**
     * The free plan's limit of [n] on what the 402's `quota.resource` names; [notDone]'s line
     * for a resource these lines don't name.
     */
    fun limit(words: Words, s: Subject, circle: String, n: Long, resource: String): String {
        val line = limitLine(resource) ?: return notDone(words, s)
        return words.plural(line, n.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), s.what, circle, n)
    }

    /** [limit]'s line by the server's resource name. */
    @PluralsRes
    private fun limitLine(resource: String): Int? = when (resource) {
        "places" -> R.plurals.pending_limit_places
        "place_alerts" -> R.plurals.pending_limit_place_alerts
        "alert_rules", "inactivity_alerts" -> R.plurals.pending_limit_alerts
        "circles" -> R.plurals.pending_limit_circles
        "members" -> R.plurals.pending_limit_members
        "destinations" -> R.plurals.pending_limit_destinations
        else -> null
    }

    fun circleGone(words: Words, s: Subject, circle: String) = words.get(R.string.pending_circle_gone, s.what, circle)
    fun inviteDetailsKeepChanging(words: Words, email: String) = words.get(R.string.pending_invite_details_keep_changing, email)
    fun adminDetailsKeepChanging(words: Words, name: String) =
        if (name.isBlank()) words.get(R.string.pending_admin_details_keep_changing_unnamed)
        else words.get(R.string.pending_admin_details_keep_changing, name)
    fun letInDetailsKeepChanging(words: Words, name: String) =
        if (name.isBlank()) words.get(R.string.pending_let_in_details_keep_changing_unnamed)
        else words.get(R.string.pending_let_in_details_keep_changing, name)
    fun renewalDetailsKeepChanging(words: Words) = words.get(R.string.pending_renewal_details_keep_changing)
    fun notDone(words: Words, s: Subject) = words.get(R.string.pending_not_done, s.what)
    /**
     * The server's cap on invitation e-mails (`invite_limit_reached`); the words follow the
     * item's {what}. Both windows slide, so the line names no day.
     */
    fun inviteLimit(words: Words, s: Subject) = words.get(R.string.pending_invite_limit, s.what)

    // Cancel after a lost answer.
    fun alreadyWentOut(words: Words, s: Subject) = words.get(R.string.pending_already_went_out, s.what)
    fun cancelledMaybeSent(words: Words, s: Subject) = words.get(R.string.pending_cancelled_maybe_sent, s.whatLower)

    /** Refused at once, nothing queued. */
    fun tooMany(words: Words, circle: String) =
        words.plural(R.plurals.pending_too_many, PendingChanges.MAX_PER_CIRCLE, PendingChanges.MAX_PER_CIRCLE, circle)

    /** The sign-out confirmation's extra line. */
    fun signOut(words: Words, n: Int) = words.plural(R.plurals.pending_sign_out, n, n)

    /** Removing a member while behind; the removal's own line follows it. */
    fun removed(words: Words, name: String, circle: String) = words.get(R.string.pending_removed, name, circle)
}
