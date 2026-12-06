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
package com.pingolin.track.data.remote

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pingolin.track.data.remote.api.CanonicalIdsTrackApi
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiErrors
import com.pingolin.track.data.remote.dto.AvatarShareRequest
import com.pingolin.track.data.remote.dto.PutAvatarRequest
import com.pingolin.track.data.remote.dto.PutAvatarShareRequest
import com.pingolin.track.testutil.startOnIpv4Loopback
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** Profile pictures on the wire: the server's routes and fields, and the ids a reply names where they are decoded. */
class AvatarWireTest {

    private val server = MockWebServer().apply { startOnIpv4Loopback() }
    private val logged = mutableListOf<String>()
    private val api = CanonicalIdsTrackApi(
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(TrackApi::class.java),
    ) { logged += it }

    private val ann = "a11ce000-0000-4000-8000-00000000000a"
    private val circle = "c1c1c1c1-0000-4000-8000-0000000000c1"
    private val avatar = "e9f8d7c6-b5a4-4938-a271-605f4e3d2c1b"

    @After
    fun tearDown() = server.shutdown()

    private fun reply(data: String, code: Int = 200) = server.enqueue(
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody("""{"success":true,"data":$data,"error":null}"""),
    )

    private fun sent(): Pair<String, JsonObject?> = server.takeRequest().let { request ->
        val body = request.body.readUtf8()
        "${request.method} ${request.path}" to body.takeIf { it.isNotEmpty() }?.let { JsonParser.parseString(it).asJsonObject }
    }

    @Test
    fun `a picture is saved with the fields the server reads, the shares among them`() = runTest {
        reply("null")
        val taken = api.putAvatar(
            PutAvatarRequest(avatar, "Y2lwaGVy", "bm9uY2U=", "b3duZXI=", "b25vbmNl", listOf(AvatarShareRequest(circle, "d3JhcA==", "bg==", 3))),
        )
        assertTrue(taken.isSuccessful && taken.body()!!.success)
        val (route, body) = sent()
        assertEquals("PUT /api/v1/avatar", route)
        assertEquals(
            JsonParser.parseString(
                """{"avatar_id":"$avatar","ciphertext":"Y2lwaGVy","nonce":"bm9uY2U=","owner_wrapped_key":"b3duZXI=","owner_wrap_nonce":"b25vbmNl",
                    "shares":[{"circle_id":"$circle","wrapped_key":"d3JhcA==","nonce":"bg==","key_version":3}]}""",
            ),
            body,
        )
    }

    @Test
    fun `a picture with no shares says so, and a share alone has its own route`() = runTest {
        reply("null")
        reply("null")
        api.putAvatar(PutAvatarRequest(avatar, "a", "b", "c", "d", emptyList()))
        assertEquals(0, sent().second!!.getAsJsonArray("shares").size())
        api.putAvatarShare(circle, PutAvatarShareRequest(avatar, "d3JhcA==", "bg==", 4))
        assertEquals(
            "PUT /api/v1/circles/$circle/avatar-share" to
                JsonParser.parseString("""{"avatar_id":"$avatar","wrapped_key":"d3JhcA==","nonce":"bg==","key_version":4}"""),
            sent(),
        )
    }

    @Test
    fun `the other routes`() = runTest {
        repeat(4) { reply("null") }
        api.deleteAvatar()
        api.getOwnAvatar()
        api.getCircleAvatars(circle)
        api.getMemberAvatar(circle, ann)
        assertEquals(
            listOf(
                "DELETE /api/v1/avatar", "GET /api/v1/avatar", "GET /api/v1/circles/$circle/avatars",
                "GET /api/v1/circles/$circle/members/$ann/avatar",
            ),
            List(4) { sent().first },
        )
    }

    @Test
    fun `the own picture - its id and its circles in their one spelling, a circle that is none left out`() = runTest {
        reply(
            """{"avatar_id":"${avatar.uppercase()}","ciphertext":"Y2lwaGVy","nonce":"bm9uY2U=","owner_wrapped_key":"b3duZXI=","owner_wrap_nonce":"b25vbmNl",
                "updated_at":"2026-11-24T20:00:00Z","shares":[{"circle_id":"{${circle.uppercase()}}","key_version":3},
                {"circle_id":"00000000-0000-0000-0000-000000000000","key_version":1},{"circle_id":"family","key_version":1}]}""",
        )
        val own = api.getOwnAvatar().body()!!.data!!
        assertEquals(avatar, own.avatarId)
        assertEquals("Y2lwaGVy" to "bm9uY2U=", own.ciphertext to own.nonce)
        assertEquals("b3duZXI=" to "b25vbmNl", own.ownerWrappedKey to own.ownerWrapNonce)
        assertEquals(listOf(circle to 3), own.shares!!.map { it.circleId to it.keyVersion })
    }

    @Test
    fun `a circle's shares - each member and picture in their one spelling, a row naming no member or no picture left out`() = runTest {
        fun row(user: String?, id: String?) =
            """{"user_id":${user?.let { "\"$it\"" }},"avatar_id":${id?.let { "\"$it\"" }},"wrapped_key":"d3JhcA==","nonce":"bg==","key_version":3}"""
        reply("[${listOf(row(ann.uppercase(), avatar.uppercase()), row("ann", avatar), row(ann, "../x"), row(null, avatar), row(ann, null)).joinToString(",")}]")
        val rows = api.getCircleAvatars(circle).body()!!.data!!
        assertEquals(listOf(ann to avatar), rows.map { it.userId to it.avatarId })
        assertEquals(Triple("d3JhcA==", "bg==", 3), rows.single().let { Triple(it.wrappedKey, it.nonce, it.keyVersion) })
        assertEquals(1, logged.size)
    }

    @Test
    fun `a picture's bytes - its id in its one spelling, and one that names none is no answer`() = runTest {
        reply("""{"avatar_id":"${avatar.uppercase()}","ciphertext":"Y2lwaGVy","nonce":"bm9uY2U="}""")
        reply("""{"avatar_id":"mine","ciphertext":"Y2lwaGVy","nonce":"bm9uY2U="}""")
        reply("""{"ciphertext":"Y2lwaGVy","nonce":"bm9uY2U="}""")
        assertEquals(avatar, api.getMemberAvatar(circle, ann).body()!!.data!!.avatarId)
        repeat(2) {
            val body = api.getMemberAvatar(circle, ann).body()!!
            assertFalse(body.success)
            assertNull(body.data)
        }
        reply("""{"avatar_id":"mine"}""")
        assertNull(api.getOwnAvatar().body()!!.data)
    }

    @Test
    fun `a member's row names a picture on every page, one that is no UUID is none, and an older server's row has none`() = runTest {
        val page = { more: Boolean, cursor: String ->
            """{"items":[{"user_id":"$ann","role":"member","avatar_id":"${avatar.uppercase()}"},{"user_id":"b0b00000-0000-4000-8000-00000000000b","role":"member","avatar_id":"not-an-id"},
                {"user_id":"c0c00000-0000-4000-8000-00000000000c","role":"member","avatar_id":null},{"user_id":"d0d00000-0000-4000-8000-00000000000d","role":"member"}],
                "has_more":$more,"next_cursor":$cursor}"""
        }
        reply(page(true, "\"next\""))
        reply(page(false, "null"))
        for (cursor in listOf(null, "next")) {
            val members = api.getCircleMembers(circle, 100, cursor).body()!!.data!!.items
            assertEquals(listOf(avatar, null, null, null), members.map { it.avatarId })
        }
        assertEquals("a member is never left out for it", emptyList<String>(), logged)
    }

    @Test
    fun `the server's own refusal is told from a proxy's in front of it`() {
        fun refusal(code: Int, body: String) = runBlocking {
            server.enqueue(MockResponse().setResponseCode(code).setBody(body))
            api.getOwnAvatar()
        }
        assertTrue(ApiErrors.isServersOwn(refusal(404, """{"success":false,"data":null,"error":"No photo"}""")))
        for (body in listOf("", "404 page not found", "<html>Not Found</html>", "{}", "null", "[]")) {
            assertFalse(body, ApiErrors.isServersOwn(refusal(404, body)))
        }
        assertEquals("avatar_share_stale", ApiErrors.codeOf(refusal(409, """{"success":false,"error":"A newer key is already shared.","error_code":"avatar_share_stale"}""")))
    }
}
