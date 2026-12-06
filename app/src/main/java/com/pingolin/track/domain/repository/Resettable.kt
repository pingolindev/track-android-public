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

package com.pingolin.track.domain.repository

/**
 * One SDK object, made on first use and dropped at a sign-out, so the next use makes a new one: the next account
 * starts from nothing, not from what the previous one had opened.
 */
internal class Resettable<T : AutoCloseable>(private val make: () -> T) {
    @Volatile
    private var value: T? = null

    fun get(): T = value ?: synchronized(this) { value ?: make().also { value = it } }

    /**
     * Forget the current object and close it. A call already inside it finishes first: a UniFFI object counts its
     * calls and frees itself after the last one, and a later call on it fails as a closed object's would.
     */
    fun reset() {
        val old = synchronized(this) { value.also { value = null } }
        runCatching { old?.close() }
    }
}
