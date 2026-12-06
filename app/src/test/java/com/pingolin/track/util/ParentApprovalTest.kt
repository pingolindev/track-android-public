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

package com.pingolin.track.util

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.pingolin.track.data.remote.dto.ApiErrors
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.MinorAnswer
import com.pingolin.track.data.remote.dto.ParentApprovalNeededException
import com.pingolin.track.data.remote.dto.QuotaException
import com.pingolin.track.data.remote.dto.UserResponse
import com.pingolin.track.data.remote.dto.isPremiumGate
import com.pingolin.track.data.remote.dto.premiumErrorCode
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/** Parent-approved accounts on this phone. */
class ParentApprovalTest {

    @Test
    fun `only an adult or an approved child's account goes on, any other state is held back`() {
        assertFalse("an adult (no minor)", ParentApproval.holdsBack(null))
        assertFalse(ParentApproval.holdsBack("approved"))
        assertTrue(ParentApproval.holdsBack("awaiting_parent"))
        assertTrue("a state this app doesn't know yet", ParentApproval.holdsBack("a_later_state"))
        assertTrue(ParentApproval.holdsBack(ParentApproval.STATE_UNKNOWN))
    }

    @Test
    fun `a code is sent without spaces or dashes and in capitals, and what can't be one isn't sent`() {
        assertEquals("ABCDE12345", ParentApproval.normalizeCode("abcde-12345"))
        assertEquals("ABCDE12345", ParentApproval.normalizeCode(" ABCDE 12345 "))
        assertEquals("ABCDE12345", ParentApproval.normalizeCode("abcde–12345"))
        assertEquals("letters the server reads for itself", "OILU012345", ParentApproval.normalizeCode("oilu0-12345"))
        assertNull(ParentApproval.normalizeCode("ABCDE1234"))
        assertNull(ParentApproval.normalizeCode("ABCDE123456"))
        assertNull(ParentApproval.normalizeCode("ABCDE.12345"))
        assertNull(ParentApproval.normalizeCode("ÄBCDE12345"))
        assertNull(ParentApproval.normalizeCode(""))
    }

    @Test
    fun `each age group has its page on the account site, and an unknown one has none`() {
        val base = "https://account.pingolindev.com/"
        assertEquals("https://account.pingolindev.com/family/about/under-13", ParentApproval.aboutUrl(base, "under_13"))
        assertEquals("https://account.pingolindev.com/family/about/13-15", ParentApproval.aboutUrl(base, "13_15"))
        assertEquals("https://account.pingolindev.com/family/about/16-17", ParentApproval.aboutUrl("https://account.pingolindev.com", "16_17"))
        assertNull(ParentApproval.aboutUrl(base, "18_plus"))
        assertNull(ParentApproval.aboutUrl(base, null))
    }

    @Test
    fun `Track's parent_approval_needed is its own refusal, never the premium prompt`() {
        val body = """{"success":false,"error":"A parent needs to approve this account first.","error_code":"parent_approval_needed"}"""
        val refused = ApiErrors.toException(Response.error<Any>(403, body.toResponseBody("application/json".toMediaType())), "fallback")
        assertTrue(refused is ParentApprovalNeededException)
        assertFalse("not a plan's limit", refused is QuotaException)
        assertFalse(refused.isPremiumGate)
        assertNull(refused.premiumErrorCode)

        val quota = """{"success":false,"error":"x","error_code":"quota_circles_exceeded"}"""
        assertTrue("other codes as before", ApiErrors.toException(Response.error<Any>(402, quota.toResponseBody("application/json".toMediaType())), "f") is QuotaException)
    }

    @Test
    fun `auth me's minor and a redeem's answer parse, and an adult's me has none`() {
        val gson = Gson()
        val adult = gson.fromJson("""{"id":"u","email":"a@pingolin.test","public_key":"pk","email_verified":true,"created_at":"x"}""", UserResponse::class.java)
        assertNull(adult.minor)
        val child = gson.fromJson(
            """{"id":"u","email":"k@pingolin.test","public_key":"pk","email_verified":true,"created_at":"x",
               "minor":{"age_group":"13_15","state":"approved","approved_by":"Sam","approved_at":"2026-11-27T08:00:00Z","pending_request":false}}""",
            UserResponse::class.java,
        )
        assertEquals("13_15", child.minor?.ageGroup)
        assertEquals("approved", child.minor?.state)
        assertEquals("Sam", child.minor?.approvedBy)

        val type = object : TypeToken<ApiResponse<MinorAnswer>>() {}.type
        val redeemed: ApiResponse<MinorAnswer> = gson.fromJson("""{"success":true,"data":{"minor":{"age_group":"under_13","state":"approved"}}}""", type)
        assertEquals("approved", redeemed.data?.minor?.state)
        val grownUp: ApiResponse<MinorAnswer> = gson.fromJson("""{"success":true,"data":{"minor":null}}""", type)
        assertNull(grownUp.data?.minor)
    }
}
