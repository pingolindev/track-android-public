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

package com.pingolin.track.testutil

/**
 * How long a test waits for work the code under test does in the background (a coroutine on IO, a thread) before it
 * calls the work missing. Every wait that uses it ends as soon as the work shows, so it only bounds a failing run.
 * 2 and 5 seconds were too short on a loaded build host: the work came late and the test failed.
 */
const val BACKGROUND_WAIT_MS = 10_000L
