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

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * The window [00:00, 06:01) America/New_York and the kinds,
 * with the servers' cases.
 */
class VermontNightTest {

    private fun held(at: String) = VermontNight.holds(Instant.parse(at).toEpochMilli())

    @Test
    fun `winter, 2027-01-15`() {
        assertEquals(true, held("2027-01-15T05:00:00Z"))
        assertEquals(true, held("2027-01-15T11:00:59Z"))
        assertEquals(false, held("2027-01-15T04:59:59Z"))
        assertEquals(false, held("2027-01-15T11:01:00Z"))
    }

    @Test
    fun `summer, 2027-07-15`() {
        assertEquals(true, held("2027-07-15T04:00:00Z"))
        assertEquals(true, held("2027-07-15T10:00:59Z"))
        assertEquals(false, held("2027-07-15T03:59:59Z"))
        assertEquals(false, held("2027-07-15T10:01:00Z"))
    }

    @Test
    fun `both clock changes of 2027`() {
        // 14 March: 02:00 EST becomes 03:00 EDT, so the night is an hour shorter in UTC.
        assertEquals(true, held("2027-03-14T05:00:00Z")) // 00:00 EST
        assertEquals(true, held("2027-03-14T10:00:59Z")) // 06:00:59 EDT
        assertEquals(false, held("2027-03-14T10:01:00Z")) // 06:01 EDT
        assertEquals(false, held("2027-03-14T04:59:59Z")) // 23:59:59 EST the day before
        // 7 November: 02:00 EDT becomes 01:00 EST, an hour longer.
        assertEquals(true, held("2027-11-07T04:00:00Z")) // 00:00 EDT
        assertEquals(true, held("2027-11-07T11:00:59Z")) // 06:00:59 EST
        assertEquals(false, held("2027-11-07T11:01:00Z")) // 06:01 EST
        assertEquals(false, held("2027-11-07T03:59:59Z")) // 23:59:59 EDT the day before
    }

    @Test
    fun `the kinds follow the servers' table`() {
        val table = mapOf(
            "circle_invite" to "circle_invite",
            "member_joined" to "member_joined",
            "place_alert" to "place_alert", "place_alert_enter" to "place_alert", "place_alert_exit" to "place_alert",
            "boundary_enter" to "place_alert", "boundary_exit" to "place_alert",
            "inactivity" to "safety_alert", "inactivity_alert" to "safety_alert",
            "inactivity_recovered" to "safety_alert", "battery_low" to "safety_alert",
            "destination_shared" to "destination", "destination_arrival" to "destination", "route_arrival" to "destination",
            "check_in" to "check_in",
            "sos" to "sos", "sos_alert" to "sos", "emergency" to "sos", "sos_acknowledged" to "sos", "sos_resolved" to "sos",
            "key_rotation_required" to "account", "key_rotation" to "account", "security" to "account",
            "new_device" to "account", "password_changed" to "account", "circle_ownership_claim" to "account",
            "update_required" to "account",
            "circle_ownership_transferred" to "other", "privacy_resumed" to "other", "anything_new" to "other",
        )
        table.forEach { (type, kind) -> assertEquals(type, kind, MinorPushKinds.of(type)) }
    }

    @Test
    fun `this app's own names take the kind of the feature that fires them`() {
        // Place crossings judged here, the alert rules (battery, inactivity) and a check-in rule's missed check-in.
        assertEquals("place_alert", MinorPushKinds.of("place_arrival"))
        assertEquals("place_alert", MinorPushKinds.of("place_departure"))
        assertEquals("safety_alert", MinorPushKinds.of("low_battery"))
        assertEquals("safety_alert", MinorPushKinds.of("offline"))
        assertEquals("check_in", MinorPushKinds.of("missed_check_in"))
        assertEquals(
            listOf("circle_invite", "member_joined", "place_alert", "safety_alert", "destination", "check_in", "sos", "account", "other"),
            MinorPushKinds.ALL,
        )
    }
}
