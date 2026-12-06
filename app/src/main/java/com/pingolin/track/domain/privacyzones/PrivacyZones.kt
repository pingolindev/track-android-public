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

package com.pingolin.track.domain.privacyzones

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One privacy zone: while this phone is in it, every circle is sent the zone's centre
 * instead of where the phone is, until it is outside again. Synced to the account's other devices, sealed with
 * the personal key ([PrivacyZoneRepository]).
 */
data class PrivacyZone(
    /** A lowercase UUID. */
    val id: String,
    /** At most [PrivacyZoneRule.MAX_NAME] characters; may be empty. Only the account's own devices read it. */
    val name: String,
    val lat: Double,
    val lng: Double,
    /** [PrivacyZoneRule.MIN_RADIUS_M] to [PrivacyZoneRule.MAX_RADIUS_M]. */
    val radiusM: Int,
)

/** The synced list as it is sealed: its revision is the server's, carried inside so an older list can't pass for newer. */
data class PrivacyZoneList(val revision: Long, val zones: List<PrivacyZone>)

/**
 * The lock rule, written down in a shared reference; [PrivacyZoneRuleVectorsTest] checks this against the
 * answers it writes. iOS applies the same rule.
 */
object PrivacyZoneRule {
    const val EARTH_RADIUS_M = 6371008.8
    const val MIN_RADIUS_M = 200
    const val MAX_RADIUS_M = 5000
    const val DEFAULT_RADIUS_M = 500
    const val RADIUS_STEP_M = 50
    const val MAX_ZONES = 20
    const val MAX_NAME = 60

    /** Haversine on a sphere of [EARTH_RADIUS_M]. */
    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lng2 - lng1)
        val sdp = sin(dp / 2)
        val sdl = sin(dl / 2)
        val a = sdp * sdp + cos(p1) * cos(p2) * sdl * sdl
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(a)))
    }

    /** How far past its edge a live stream stays locked to a zone. */
    fun marginM(radiusM: Int): Double = max(50.0, 0.1 * radiusM)

    /** The zone a point is in: the smallest, a tie to the lowest id; null outside every zone. */
    fun choose(zones: List<PrivacyZone>, lat: Double, lng: Double): PrivacyZone? =
        zones.filter { distanceM(lat, lng, it.lat, it.lng) <= it.radiusM }
            .minWithOrNull(compareBy<PrivacyZone> { it.radiusM }.thenBy { it.id })

    /**
     * The live stream's zone for a point, given the one it was locked to before ([lockedId]): that one while the
     * point is within its margin, even inside another zone, else [choose] from scratch.
     */
    fun lock(zones: List<PrivacyZone>, lat: Double, lng: Double, lockedId: String?): PrivacyZone? {
        if (lockedId != null) {
            val current = zones.firstOrNull { it.id == lockedId }
            if (current != null && distanceM(lat, lng, current.lat, current.lng) <= current.radiusM + marginM(current.radiusM)) {
                return current
            }
        }
        return choose(zones, lat, lng)
    }

    /** A locked point's accuracy: never finer than the zone. */
    fun lockedAccuracyM(zone: PrivacyZone, accuracyM: Double?): Double =
        max(zone.radiusM.toDouble(), max(accuracyM ?: 0.0, 0.0))
}

/** The sealed list's plaintext (format 1). A list this version can't read decodes to null: unreadable, never empty. */
object PrivacyZoneCodec {
    const val FORMAT = 1

    fun encode(list: PrivacyZoneList): String {
        val zones = JsonArray()
        for (z in list.zones) {
            zones.add(JsonObject().apply {
                addProperty("id", z.id)
                addProperty("name", z.name)
                addProperty("lat", z.lat)
                addProperty("lng", z.lng)
                addProperty("radius_m", z.radiusM)
            })
        }
        return JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("revision", list.revision)
            add("zones", zones)
        }.toString()
    }

    fun decode(json: String): PrivacyZoneList? = try {
        val root = JsonParser.parseString(json).asJsonObject
        val format = root.get("format")?.asInt
        val revision = root.get("revision")?.asLong
        val array = root.get("zones")?.asJsonArray
        if (format != FORMAT || revision == null || revision < 1 || array == null || array.size() > PrivacyZoneRule.MAX_ZONES) {
            null
        } else {
            val zones = array.map { element ->
                val o = element.asJsonObject
                PrivacyZone(
                    id = o.get("id").asString,
                    name = o.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                    lat = o.get("lat").asDouble,
                    lng = o.get("lng").asDouble,
                    radiusM = o.get("radius_m").asInt,
                )
            }
            if (zones.all(::isValid) && zones.map { it.id }.toSet().size == zones.size) PrivacyZoneList(revision, zones) else null
        }
    } catch (e: Exception) {
        null
    }

    fun isValid(zone: PrivacyZone): Boolean =
        UUID_LOWER.matches(zone.id) &&
            zone.name.length <= PrivacyZoneRule.MAX_NAME &&
            zone.lat.isFinite() && zone.lat in -90.0..90.0 &&
            zone.lng.isFinite() && zone.lng in -180.0..180.0 &&
            zone.radiusM in PrivacyZoneRule.MIN_RADIUS_M..PrivacyZoneRule.MAX_RADIUS_M

    private val UUID_LOWER = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
}
