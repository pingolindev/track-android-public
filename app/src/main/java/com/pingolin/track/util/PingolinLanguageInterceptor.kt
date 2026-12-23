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

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Tells auth and Track which language this app's screens show (`Pingolin-Language`, R.string.ui_language), so the
 * emails sent for this account, and the invitations it sends, are in that language. Auth records the language only
 * from this header. Never over a value the caller set.
 */
class PingolinLanguageInterceptor(private val language: () -> String) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header(HEADER) != null) return chain.proceed(request)
        val tag = runCatching(language).getOrNull()?.takeIf { it.isNotBlank() } ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(HEADER, tag).build())
    }

    companion object {
        const val HEADER = "Pingolin-Language"
    }
}
