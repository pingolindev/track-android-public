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

import com.pingolin.track.BuildConfig
import com.pingolin.track.di.AppModule
import io.mockk.every
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A crash report from a signed-in phone goes out as anonymous as one from a signed-out phone: through the shared
 * client, with no Authorization and the generic User-Agent, never the phone's model or the account's token.
 */
class CrashReportAnonymousTest {

    @Test
    fun `a crash report carries no token and no model`() {
        val session = mockk<SessionManager>(relaxed = true)
        every { session.getAccessToken() } returns "a-signed-in-token"
        val client = AppModule.provideOkHttpClient(
            session, mockk(relaxed = true), RateLimitInterceptor(), CircuitBreakerInterceptor(), okhttp3.ConnectionPool(),
            com.pingolin.track.testutil.plainTrust(), context = mockk(relaxed = true),
        )
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse())
            client.newCall(CrashReporter.reportRequest("{}", server.url("").toString().trimEnd('/'))).execute().close()
            val sent = server.takeRequest()
            assertEquals("/api/v1/diagnostics/crash-report", sent.path)
            assertNull(sent.getHeader("Authorization"))
            assertNull(sent.getHeader("X-Pingolin-Anon"))
            assertNull(sent.getHeader("Pingolin-Language"))
            assertEquals("Track/${BuildConfig.VERSION_NAME} okhttp", sent.getHeader("User-Agent"))
        } finally {
            server.shutdown()
        }
    }
}
