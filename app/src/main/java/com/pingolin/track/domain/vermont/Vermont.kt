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

import java.time.Instant
import java.time.ZoneId

/**
 * Notifications for a minor whose phone is in Vermont (9 V.S.A. 2449d(a)(1)(H), 2449f(a)(5)):
 * the rules this app applies, as the servers apply them.
 */

/**
 * Whether a position is in Vermont, decided as the servers decide it: the one ring of the bundled
 * vermont.geojson (longitude, latitude), even-odd along a ray towards increasing longitude, an edge counting when
 * exactly one of its ends has a latitude above the position's. Outside the ring's bounding box: not in Vermont.
 */
class VermontRule(private val ring: List<DoubleArray>) {
    private val minLon = ring.minOf { it[0] }
    private val maxLon = ring.maxOf { it[0] }
    private val minLat = ring.minOf { it[1] }
    private val maxLat = ring.maxOf { it[1] }

    fun inVermont(lat: Double, lon: Double): Boolean {
        if (lon < minLon || lon > maxLon || lat < minLat || lat > maxLat) return false
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val (xi, yi) = ring[i][0] to ring[i][1]
            val (xj, yj) = ring[j][0] to ring[j][1]
            if ((yi > lat) != (yj > lat)) {
                val x = (xj - xi) * (lat - yi) / (yj - yi) + xi
                if (lon < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    companion object {
        /** The bundled boundary: app assets, `vermont/vermont.geojson`. */
        const val ASSET = "vermont/vermont.geojson"

        /** The one ring of a GeoJSON FeatureCollection whose first feature is a Polygon with one ring. */
        fun parse(geojson: String): VermontRule {
            val root = com.google.gson.JsonParser.parseString(geojson).asJsonObject
            val geometry = root.getAsJsonArray("features")[0].asJsonObject.getAsJsonObject("geometry")
            require(geometry["type"].asString == "Polygon") { "not a polygon" }
            val rings = geometry.getAsJsonArray("coordinates")
            require(rings.size() == 1) { "not one ring" }
            val ring = rings[0].asJsonArray.map { point ->
                val p = point.asJsonArray
                doubleArrayOf(p[0].asDouble, p[1].asDouble)
            }
            return VermontRule(ring)
        }
    }
}

/** No notification in [00:00, 06:01) America/New_York (6:00 itself is held too). */
object VermontNight {
    val ZONE: ZoneId = ZoneId.of("America/New_York")

    fun holds(atMs: Long): Boolean {
        val local = Instant.ofEpochMilli(atMs).atZone(ZONE)
        return local.hour < 6 || (local.hour == 6 && local.minute == 0)
    }
}

/**
 * The kinds a minor turns on, by a notification's type: the servers' table, plus the names
 * this app's own notifications go by.
 */
object MinorPushKinds {
    const val CIRCLE_INVITE = "circle_invite"
    const val MEMBER_JOINED = "member_joined"
    const val PLACE_ALERT = "place_alert"
    const val SAFETY_ALERT = "safety_alert"
    const val DESTINATION = "destination"
    const val CHECK_IN = "check_in"
    const val SOS = "sos"
    const val ACCOUNT = "account"
    const val OTHER = "other"

    /** Every kind, in the order Settings lists them. */
    val ALL = listOf(CIRCLE_INVITE, MEMBER_JOINED, PLACE_ALERT, SAFETY_ALERT, DESTINATION, CHECK_IN, SOS, ACCOUNT, OTHER)

    fun of(type: String): String = when (type) {
        "circle_invite" -> CIRCLE_INVITE
        "member_joined" -> MEMBER_JOINED
        "place_alert", "place_alert_enter", "place_alert_exit", "boundary_enter", "boundary_exit",
        // This app's own place crossings, and its notice of a place that moved.
        "place_arrival", "place_departure", "place_moved" -> PLACE_ALERT
        "inactivity", "inactivity_alert", "inactivity_recovered", "battery_low",
        // This app's own names for the same alert rules.
        "low_battery", "offline" -> SAFETY_ALERT
        "destination_shared", "destination_arrival", "route_arrival" -> DESTINATION
        // A check-in rule's missed check-in is the check-in rule's kind.
        "check_in", "missed_check_in" -> CHECK_IN
        "sos", "sos_alert", "emergency", "sos_acknowledged", "sos_resolved" -> SOS
        "key_rotation_required", "key_rotation", "security", "new_device", "password_changed",
        "circle_ownership_claim", "update_required" -> ACCOUNT
        else -> OTHER
    }
}
