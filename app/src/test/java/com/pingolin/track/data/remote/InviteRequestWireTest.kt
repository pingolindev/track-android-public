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

package com.pingolin.track.data.remote

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.pingolin.track.data.remote.dto.InviteRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** `share_past` goes only when the person chose it: the server reads it as a plain yes or no. */
class InviteRequestWireTest {

    private val gson = Gson()

    @Test
    fun `the past is sent only when chosen, and never as null`() {
        assertFalse(gson.toJson(InviteRequest(email = "dan@x.test")).contains("share_past"))
        val chosen = JsonParser.parseString(gson.toJson(InviteRequest(email = "dan@x.test", sharePast = true))).asJsonObject
        assertEquals(true, chosen["share_past"].asBoolean)
    }
}
