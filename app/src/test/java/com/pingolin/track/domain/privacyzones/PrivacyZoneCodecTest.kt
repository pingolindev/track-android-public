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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The sealed list's plaintext: what this version can't read decodes to null (unreadable), never to no zones. */
class PrivacyZoneCodecTest {

    private val home = PrivacyZone("0f1e2d3c-0000-4000-8000-000000000001", "Home", 52.52, 13.405, 500)

    @Test
    fun `a list round-trips`() {
        val list = PrivacyZoneList(3, listOf(home, home.copy(id = "0f1e2d3c-0000-4000-8000-000000000002", name = "", radiusM = 200)))
        assertEquals(list, PrivacyZoneCodec.decode(PrivacyZoneCodec.encode(list)))
    }

    @Test
    fun `a list this version can't read is unreadable`() {
        fun json(zone: String, format: Int = 1, revision: Long = 1) = """{"format":$format,"revision":$revision,"zones":[$zone]}"""
        val ok = """{"id":"${home.id}","name":"Home","lat":52.52,"lng":13.405,"radius_m":500}"""
        assertEquals(1, PrivacyZoneCodec.decode(json(ok))?.zones?.size)
        assertNull("a newer format", PrivacyZoneCodec.decode(json(ok, format = 2)))
        assertNull("no revision", PrivacyZoneCodec.decode(json(ok, revision = 0)))
        assertNull("too small", PrivacyZoneCodec.decode(json(ok.replace("500", "150"))))
        assertNull("too big", PrivacyZoneCodec.decode(json(ok.replace("500", "5001"))))
        assertNull("not a lowercase id", PrivacyZoneCodec.decode(json(ok.replace(home.id, home.id.uppercase()))))
        assertNull("off the map", PrivacyZoneCodec.decode(json(ok.replace("52.52", "95.0"))))
        assertNull("the same zone twice", PrivacyZoneCodec.decode(json("$ok,$ok")))
        assertNull("not JSON", PrivacyZoneCodec.decode("garbage"))
        val tooMany = (1..21).joinToString(",") { ok.replace(home.id, "0f1e2d3c-0000-4000-8000-0000000000%02d".format(it)) }
        assertNull("21 zones", PrivacyZoneCodec.decode(json(tooMany)))
    }
}
