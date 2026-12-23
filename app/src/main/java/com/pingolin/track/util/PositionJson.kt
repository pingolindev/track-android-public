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

package com.pingolin.track.util

import org.json.JSONException
import org.json.JSONObject
import uniffi.pingolin_mobile.Location
import uniffi.pingolin_mobile.MobileException

/** An opened position that doesn't read. It says what was wrong and holds nothing of what was opened. */
class UnreadablePosition(what: String) : Exception(what), ForLogsOnly

/** A position sealed as JSON, by the web or by a place's writer. */
object PositionJson {

    /**
     * Reads { latitude, longitude, ... } or { lat, lng, ... }.
     *
     * The parser's own errors quote the text they failed on, which here is where someone is, and its callers log what
     * they catch: so those errors stop here, their cause included.
     */
    fun parse(json: String): Location {
        val o = try {
            JSONObject(json)
        } catch (_: JSONException) {
            throw UnreadablePosition("a position that isn't JSON")
        }
        fun coordinate(name: String, short: String): Double = try {
            o.getDouble(if (o.has(name)) name else short)
        } catch (_: JSONException) {
            throw UnreadablePosition("a position without a $name that is a number")
        }
        fun optional(name: String): Double? = o.optDouble(name).takeIf { !it.isNaN() }
        return Location(
            latitude = coordinate("latitude", "lat"),
            longitude = coordinate("longitude", "lng"),
            altitude = optional("altitude"),
            speed = optional("speed"),
            heading = optional("heading"),
            accuracy = optional("accuracy"),
            timestamp = o.optLong("timestamp", System.currentTimeMillis()),
            batteryLevel = null,
            isCharging = false,
        )
    }
}

/**
 * This error's message, for a log. For an opened value the SDK can't parse it says only that, whatever the SDK's
 * own words for it are.
 */
fun Throwable.messageForLogs(): String? =
    if (this is MobileException.SerializationException) "an opened value that doesn't parse" else message
