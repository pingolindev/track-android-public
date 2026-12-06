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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pingolin suspended this account's Track access after a report: every Track call answers 403
 * `track_suspended`, except its data export and its notifications. The app then shows
 * TrackSuspendedActivity in place of the map. Track answering anything else again lifts it.
 */
object TrackSuspension {
    private val _suspended = MutableStateFlow(false)
    val suspended: StateFlow<Boolean> = _suspended.asStateFlow()

    const val CODE = "track_suspended"

    /** The two reads a suspended account still gets: they say nothing about the suspension. */
    fun stillAllowed(path: String): Boolean =
        path.trimEnd('/').let { it.endsWith("/api/v1/export") || it.endsWith("/api/v1/notifications") }

    /** What one Track answer says: suspended, lifted, or nothing. */
    fun seen(path: String, status: Int, body: String?) {
        when {
            status == 403 && body?.contains("\"$CODE\"") == true -> _suspended.value = true
            status in 200..299 && !stillAllowed(path) -> _suspended.value = false
        }
    }

    /** Signed out: nothing carries over to the next account. */
    fun clear() {
        _suspended.value = false
    }
}

/** Reads Track's answers for [TrackSuspension]; passes every answer on untouched. */
@Singleton
class TrackSuspensionInterceptor @Inject constructor() : Interceptor {

    /** Track's own host: auth and the others never speak for Track. */
    internal var trackHost: () -> String? = { com.pingolin.track.BuildConfig.API_BASE_URL.toHttpUrlOrNull()?.host }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.url.host == trackHost()) {
            val body = if (response.code == 403) runCatching { response.peekBody(4096).string() }.getOrNull() else null
            TrackSuspension.seen(request.url.encodedPath, response.code, body)
        }
        return response
    }
}
