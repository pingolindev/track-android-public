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

package com.pingolin.track.domain.sounds

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Which sound a notification plays: the one rule Track for Android and Track
 * for iPhone both apply, checked against vectors they share
 * (SoundRuleVectorsTest pins them). A change to the rule goes into both apps.
 *
 * - An alert type's kind comes from [KIND_OF_TYPE]; a type with none is [UNCHANGED]: posted as it always was.
 * - "sos" (the "Notify my circle" alarm) takes its type choice, never a circle's or a person's, and is never silent.
 * - Any other kind takes the first of: the person's choice (not this account's own), the circle's, the kind's,
 *   [DEFAULT].
 * - An unknown value never silences anything. Settings count only with "v": 1 and this account as "owner"; ids are
 *   canonical UUIDs.
 */
object SoundRule {

    const val UNCHANGED = "unchanged"
    const val DEFAULT = "default"
    const val SILENT = "silent"
    const val CIRCLE = "circle"

    /** Track's sounds, by the ids that never change once shipped. [CIRCLE] belongs to "Notify my circle" alone. */
    val SOUNDS = listOf("chime", "bell", "pulse", "drop", "knock", "rise", CIRCLE)
    val ROUTINE = SOUNDS - CIRCLE

    const val SOS = "sos"
    const val PLACE_ALERT = "place_alert"
    const val CHECK_IN = "check_in"
    const val SAFETY_ALERT = "safety_alert"
    const val DESTINATION = "destination"
    const val CIRCLE_INVITE = "circle_invite"
    const val MEMBER_JOINED = "member_joined"

    val KINDS = listOf(SOS, PLACE_ALERT, CHECK_IN, SAFETY_ALERT, DESTINATION, CIRCLE_INVITE, MEMBER_JOINED)

    val KIND_OF_TYPE: Map<String, String> = linkedMapOf(
        "sos" to SOS, "sos_alert" to SOS, "emergency" to SOS,
        "place_alert" to PLACE_ALERT, "place_alert_enter" to PLACE_ALERT, "place_alert_exit" to PLACE_ALERT,
        "boundary_enter" to PLACE_ALERT, "boundary_exit" to PLACE_ALERT,
        "place_arrival" to PLACE_ALERT, "place_departure" to PLACE_ALERT,
        "check_in" to CHECK_IN, "missed_check_in" to CHECK_IN,
        "inactivity" to SAFETY_ALERT, "inactivity_alert" to SAFETY_ALERT, "inactivity_recovered" to SAFETY_ALERT,
        "battery_low" to SAFETY_ALERT, "low_battery" to SAFETY_ALERT, "offline" to SAFETY_ALERT,
        "destination_shared" to DESTINATION, "destination_arrival" to DESTINATION, "route_arrival" to DESTINATION,
        "circle_invite" to CIRCLE_INVITE,
        "member_joined" to MEMBER_JOINED,
    )
    val CIRCLE_KINDS = listOf(PLACE_ALERT, CHECK_IN, SAFETY_ALERT, DESTINATION, MEMBER_JOINED)
    val PERSON_KINDS = listOf(PLACE_ALERT, CHECK_IN, SAFETY_ALERT, DESTINATION)

    private val CANONICAL = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** An id in its canonical form, or null. Any case is accepted, as the servers may send it. */
    fun canonical(value: String?): String? = value?.trim()?.lowercase()?.takeIf { CANONICAL.matches(it) }

    fun kindOf(alertType: String?): String? = alertType?.lowercase()?.let { KIND_OF_TYPE[it] }

    /** The settings if they are [me]'s and of a version this rule reads, else null. */
    fun usable(settings: JsonElement?, me: String?): JsonObject? {
        val obj = settings?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val version = obj.get("v")?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
        if (!version.isNumber || version.asDouble != 1.0) return null
        val owner = canonical(string(obj.get("owner"))) ?: return null
        return obj.takeIf { owner == canonical(me) }
    }

    private fun string(element: JsonElement?): String? =
        element?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun table(settings: JsonObject?, name: String): JsonObject? =
        settings?.get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    fun typeChoice(settings: JsonObject?, kind: String): String {
        val value = string(table(settings, "types")?.get(kind))
        return if (kind == SOS) {
            value?.takeIf { it == CIRCLE || it == DEFAULT || it in ROUTINE } ?: CIRCLE
        } else {
            value?.takeIf { it == DEFAULT || it == SILENT || it in ROUTINE } ?: DEFAULT
        }
    }

    private fun override(settings: JsonObject?, name: String, id: String): String? =
        string(table(settings, name)?.get(id))?.takeIf { it == SILENT || it in ROUTINE }

    /** [UNCHANGED], [DEFAULT], [SILENT] or a sound id. */
    fun resolve(alertType: String?, settings: JsonElement?, circle: String?, person: String?, me: String?): String {
        val kind = kindOf(alertType) ?: return UNCHANGED
        val usable = usable(settings, me)
        if (kind == SOS) return typeChoice(usable, SOS)
        val meId = canonical(me)
        val personId = canonical(person)
        val circleId = canonical(circle)
        if (kind in PERSON_KINDS && personId != null && personId != meId) {
            override(usable, "people", personId)?.let { return it }
        }
        if (kind in CIRCLE_KINDS && circleId != null) {
            override(usable, "circles", circleId)?.let { return it }
        }
        return typeChoice(usable, kind)
    }
}
