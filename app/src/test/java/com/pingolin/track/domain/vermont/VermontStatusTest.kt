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

import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.PatchDeviceBySessionRequest
import com.pingolin.track.testutil.InMemoryPrefs
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.File
import java.time.Instant
import java.util.Base64

/**
 * Whether a minor's phone is in Vermont, what it reports, and what it holds back.
 * Robolectric for the access token's session id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VermontStatusTest {

    private val prefs = InMemoryPrefs()
    private var minor = true
    private var account = "aaaaaaaa-0000-4000-8000-000000000001"
    private var session = "11111111-0000-4000-8000-0000000000a1"
    private var fix: VermontStatus.Fix? = null
    private var region: Boolean? = null
    private var regionAsks = 0
    private val patched = mutableListOf<Boolean>()
    private var patchCode = 200
    private var serverKinds: List<String>? = emptyList()
    private val puts = mutableListOf<Map<String, Any>>()

    private fun token(sid: String): String {
        val encode = { s: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray()) }
        return "${encode("""{"alg":"none"}""")}.${encode("""{"sid":"$sid"}""")}.sig"
    }

    private val sessionManager = mockk<SessionManager>(relaxed = true).also {
        every { it.isLoggedIn() } returns true
        every { it.isMinor() } answers { minor }
        every { it.getUserId() } answers { account }
        every { it.getAccessToken() } answers { token(session) }
    }

    private val api = mockk<TrackApi>().also { api ->
        val body = slot<PatchDeviceBySessionRequest>()
        coEvery { api.patchDeviceBySession(any(), capture(body)) } answers {
            if (patchCode == 200) {
                patched += body.captured.vermont
                Response.success(ApiResponse(success = true, data = Unit, error = null))
            } else {
                Response.error(patchCode, "{}".toResponseBody(null))
            }
        }
        coEvery { api.getNotificationPreferences() } answers {
            val data = mutableMapOf<String, Any>("push_enabled" to true)
            serverKinds?.let { data["minor_pushes_on"] = it }
            Response.success(ApiResponse(success = true, data = data.toMap(), error = null))
        }
        val put = slot<Map<String, Any>>()
        coEvery { api.updateNotificationPreferences(capture(put)) } answers {
            puts += put.captured
            @Suppress("UNCHECKED_CAST")
            serverKinds = put.captured["minor_pushes_on"] as List<String>
            Response.success(ApiResponse(success = true, data = Unit, error = null))
        }
    }

    private val rule = VermontRule.parse(File("src/main/assets/${VermontRule.ASSET}").readText())
    private var now = Instant.parse("2027-01-15T17:00:00Z").toEpochMilli() // noon in Vermont

    private val status = VermontStatus(
        prefs = { prefs },
        sessionManager = sessionManager,
        tracksApi = api,
        askRegion = { regionAsks++; region },
        rule = { rule },
        newestFix = { fix },
    ).also { it.clock = { now } }

    private val montpelier = VermontStatus.Fix(44.2601, -72.5754, ageMs = 60_000)
    private val albany = VermontStatus.Fix(42.6526, -73.7562, ageMs = 60_000)

    @Test
    fun `a fresh fix decides, and only a change is sent`() = runTest {
        fix = montpelier
        status.check()
        assertEquals(true, status.lastAnswer())
        assertEquals(listOf(true), patched)
        assertEquals("the network isn't asked while a fix answers", 0, regionAsks)

        status.check()
        assertEquals("no change, nothing sent", listOf(true), patched)

        fix = albany
        status.check()
        assertEquals(false, status.lastAnswer())
        assertEquals(listOf(true, false), patched)
    }

    @Test
    fun `a fix a day old is no answer, and the network is asked at most every 30 minutes`() = runTest {
        fix = montpelier.copy(ageMs = VermontStatus.FIX_MAX_AGE_MS)
        region = true
        status.check()
        assertEquals(1, regionAsks)
        assertEquals(true, status.lastAnswer())

        now += VermontStatus.NETWORK_EVERY_MS - 1
        region = false
        status.check()
        assertEquals("asked again too soon", 1, regionAsks)
        assertEquals(true, status.lastAnswer())

        now += 1
        status.check()
        assertEquals(2, regionAsks)
        assertEquals(false, status.lastAnswer())
        assertEquals(listOf(true, false), patched)
    }

    @Test
    fun `can't tell keeps the last answer, and never known is not in Vermont`() = runTest {
        status.check()
        assertNull("never known", status.lastAnswer())
        assertFalse(status.inVermont())
        assertEquals(false, status.forRegistration())

        fix = montpelier
        status.check()
        fix = null
        now += VermontStatus.NETWORK_EVERY_MS
        region = null
        status.check()
        assertEquals("no fix, no answer: the last one stands", true, status.lastAnswer())
        assertTrue(status.inVermont())
    }

    @Test
    fun `an adult's app never looks, and a minor who turned 18 says false once`() = runTest {
        minor = false
        fix = montpelier
        status.check()
        assertNull(status.lastAnswer())
        assertTrue(patched.isEmpty())
        assertNull("an adult's registration says nothing", status.forRegistration())

        minor = true
        status.check()
        assertEquals(listOf(true), patched)

        minor = false
        status.check()
        status.check()
        assertEquals(listOf(true, false), patched)
        assertFalse(status.inVermont())
    }

    @Test
    fun `a session with no push row is told by its registration`() = runTest {
        fix = montpelier
        patchCode = 404
        status.check()
        status.check()
        coVerify(exactly = 1) { api.patchDeviceBySession(any(), any()) }
        assertEquals("its registration says it", true, status.forRegistration())

        // A registration carried an answer: no PATCH is owed for it.
        session = "22222222-0000-4000-8000-0000000000b2"
        status.registered(true)
        patchCode = 200
        status.check()
        assertTrue(patched.isEmpty())

        // A new session's rows haven't been told.
        session = "33333333-0000-4000-8000-0000000000c3"
        status.check()
        assertEquals(listOf(true), patched)
    }

    @Test
    fun `a refused report isn't sent again with every upload`() = runTest {
        fix = montpelier
        patchCode = 400
        status.check()
        status.check(wait = false)
        coVerify(exactly = 1) { api.patchDeviceBySession(any(), any()) }

        now += VermontStatus.NETWORK_EVERY_MS
        patchCode = 200
        status.check()
        assertEquals(listOf(true), patched)
    }

    @Test
    fun `held at night and by kind, only for a minor in Vermont`() = runTest {
        val night = Instant.parse("2027-01-15T07:00:00Z").toEpochMilli() // 02:00 in Vermont
        assertFalse("not in Vermont: nothing held", status.holds(MinorPushKinds.SOS, night))

        fix = montpelier
        status.check()
        assertTrue("each kind off until turned on", status.holds(MinorPushKinds.PLACE_ALERT, now))
        assertTrue("SOS too: no safety exception", status.holds(MinorPushKinds.SOS, now))

        status.setKind(MinorPushKinds.PLACE_ALERT, true)
        assertFalse(status.holds(MinorPushKinds.PLACE_ALERT, now))
        assertTrue(status.holds(MinorPushKinds.CHECK_IN, now))
        assertTrue("a kind on is held at night", status.holds(MinorPushKinds.PLACE_ALERT, night))

        minor = false
        assertFalse(status.holds(MinorPushKinds.CHECK_IN, night))
    }

    @Test
    fun `a kind is turned on in the list the server holds, nothing else`() = runTest {
        serverKinds = listOf("sos")
        val saved = status.setKind(MinorPushKinds.CHECK_IN, true)
        assertEquals(setOf("sos", "check_in"), saved.getOrNull())
        assertEquals(setOf("sos", "check_in"), (puts.single()["minor_pushes_on"] as List<*>).toSet())
        assertEquals("only the kinds are sent", setOf("minor_pushes_on"), puts.single().keys)
        assertEquals(setOf("sos", "check_in"), status.kindsOn())

        status.setKind(MinorPushKinds.SOS, false)
        assertEquals(setOf("check_in"), status.kindsOn())

        // Another account's kinds are never this one's.
        account = "bbbbbbbb-0000-4000-8000-000000000002"
        assertEquals(emptySet<String>(), status.kindsOn())
    }

    @Test
    fun `a server without the kinds changes nothing`() = runTest {
        serverKinds = null
        assertTrue(status.setKind(MinorPushKinds.CHECK_IN, true).isFailure)
        assertTrue(puts.isEmpty())
        assertNull(status.refreshKinds())
    }

    @Test
    fun `the kinds are read again while in Vermont`() = runTest {
        fix = montpelier
        serverKinds = listOf("member_joined")
        status.check()
        assertEquals(setOf("member_joined"), status.kindsOn())
        coVerify(exactly = 1) { api.getNotificationPreferences() }

        status.check()
        coVerify(exactly = 1) { api.getNotificationPreferences() }
        now += VermontStatus.KINDS_EVERY_MS
        status.check()
        coVerify(exactly = 2) { api.getNotificationPreferences() }
    }

    @Test
    fun `the once-only line, for a kind that is off, once`() = runTest {
        assertFalse("not in Vermont", status.lineDue(MinorPushKinds.PLACE_ALERT))
        fix = montpelier
        status.check()
        assertTrue(status.lineDue(MinorPushKinds.PLACE_ALERT))
        status.lineShown(MinorPushKinds.PLACE_ALERT)
        assertFalse("never again", status.lineDue(MinorPushKinds.PLACE_ALERT))
        assertTrue("another kind's line is its own", status.lineDue(MinorPushKinds.CHECK_IN))
        status.setKind(MinorPushKinds.CHECK_IN, true)
        assertFalse("a kind on needs no line", status.lineDue(MinorPushKinds.CHECK_IN))
    }

    @Test
    fun `a sign-out forgets everything but the lines shown`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val real = context.getSharedPreferences(VermontStatus.PREFS, android.content.Context.MODE_PRIVATE)
        real.edit().putBoolean("answer", true).putBoolean("line_shown_safety_alert", true).commit()
        VermontStatus.forget(context)
        assertFalse(real.contains("answer"))
        assertTrue(real.getBoolean("line_shown_safety_alert", false))
    }
}
