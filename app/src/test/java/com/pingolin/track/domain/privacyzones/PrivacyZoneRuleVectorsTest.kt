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

package com.pingolin.track.domain.privacyzones

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The lock rule as the shared reference writes it down: its answers
 * (zone-rule-vectors.json), copied here byte for byte and pinned. iOS checks the same file.
 */
class PrivacyZoneRuleVectorsTest {

    private val file = File("src/test/resources/privacy-zones/zone-rule-vectors.json")
    private val vector = JsonParser.parseString(file.readText()).asJsonObject

    @Test
    fun `the vectors are the ones zone_rule py writes`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("1674a296a46415f3b05530e8aecc9d6b9dfde42febf5a0cda7d1bd10af7bcb6e", sha)
        assertEquals(PrivacyZoneRule.EARTH_RADIUS_M, vector["earth_radius_m"].asDouble, 0.0)
    }

    private fun zones(array: JsonElement): List<PrivacyZone> = array.asJsonArray.map { e ->
        val o = e.asJsonObject
        PrivacyZone(o["id"].asString, o["name"].asString, o["lat"].asDouble, o["lng"].asDouble, o["radius_m"].asInt)
    }

    private fun accuracy(fix: JsonObject): Double? = fix["accuracy_m"]?.takeIf { !it.isJsonNull }?.asDouble

    private fun check(name: String, zone: PrivacyZone?, fix: JsonObject, expect: JsonElement?) {
        if (expect == null || expect.isJsonNull) {
            assertNull(name, zone)
            return
        }
        val e = expect.asJsonObject
        assertEquals(name, e["zone_id"].asString, zone?.id)
        assertEquals(name, e["lat"].asDouble, zone!!.lat, 0.0)
        assertEquals(name, e["lng"].asDouble, zone.lng, 0.0)
        assertEquals(name, e["accuracy_m"].asDouble, PrivacyZoneRule.lockedAccuracyM(zone, accuracy(fix)), 0.0)
    }

    @Test
    fun `every single fix locks as the rule says`() {
        val singles = vector["singles"].asJsonArray
        assertTrue(singles.size() >= 18)
        for (case in singles) {
            val c = case.asJsonObject
            val fix = c["fix"].asJsonObject
            val before = c["locked_before"]?.takeIf { !it.isJsonNull }?.asString
            val zone = PrivacyZoneRule.lock(zones(c["zones"]), fix["lat"].asDouble, fix["lng"].asDouble, before)
            check(c["name"].asString, zone, fix, c["expect"])
        }
    }

    @Test
    fun `a live stream carries its lock from fix to fix`() {
        for (walk in vector["walks"].asJsonArray) {
            val w = walk.asJsonObject
            val zones = zones(w["zones"])
            var locked: String? = null
            w["steps"].asJsonArray.forEachIndexed { i, step ->
                val s = step.asJsonObject
                val fix = s["fix"].asJsonObject
                val zone = PrivacyZoneRule.lock(zones, fix["lat"].asDouble, fix["lng"].asDouble, locked)
                check("${w["name"].asString} step $i", zone, fix, s["expect"])
                locked = zone?.id
            }
        }
    }
}
