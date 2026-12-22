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

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Pingolin-Language: the screens' language on auth and Track calls, never on anonymous ones or crash reports. */
class PingolinLanguageInterceptorTest {

    private val server = MockWebServer()
    private var language = "fr"
    private val client = OkHttpClient.Builder().addInterceptor(PingolinLanguageInterceptor { language }).build()

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun sent(path: String, vararg headers: Pair<String, String>): okhttp3.mockwebserver.RecordedRequest {
        server.enqueue(MockResponse())
        val request = Request.Builder().url(server.url(path)).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(request).execute().close()
        return server.takeRequest()
    }

    @Test
    fun `an account's call says the language its screens show`() {
        assertEquals("fr", sent("/api/v1/auth/me").getHeader("Pingolin-Language"))
        language = "zh-Hans"
        assertEquals("zh-Hans", sent("/api/v1/circles").getHeader("Pingolin-Language"))
    }

    @Test
    fun `never on an anonymous call or a crash report, never over the caller's value`() {
        assertNull(sent("/api/v1/geocode/token", "X-Pingolin-Anon" to "1").getHeader("Pingolin-Language"))
        assertNull(sent("/api/v1/diagnostics/crash-report").getHeader("Pingolin-Language"))
        assertEquals("de", sent("/api/v1/auth/me", "Pingolin-Language" to "de").getHeader("Pingolin-Language"))
        language = ""
        assertNull(sent("/api/v1/auth/me").getHeader("Pingolin-Language"))
    }
}
