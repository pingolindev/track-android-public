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

package com.pingolin.track.service

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A `wake_location` push, FCM and UnifiedPush alike: a running service checks in, a
 * dead one is started where location is allowed all the time, and left alone where it isn't.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WakeCheckInTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LocationTrackingService.isRunning = false
    }

    @After
    fun tearDown() {
        LocationTrackingService.isRunning = false
    }

    private fun started(): List<String?> =
        generateSequence { shadowOf(context as Application).nextStartedService }.map { it.action }.toList()

    @Test
    fun `a dead service with location all the time is started`() {
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        assertEquals(PushSignals.WakeOutcome.STARTED, PushSignals.wake(context, "test"))
        assertEquals(listOf(LocationTrackingService.ACTION_START), started())
    }

    @Test
    fun `a dead service without all the time is left alone`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(PushSignals.WakeOutcome.LEFT_ALONE, PushSignals.wake(context, "test"))
        assertNull("nothing started from the background", shadowOf(context as Application).nextStartedService)
    }

    @Test
    fun `a running service checks in, and is started again where it may be`() {
        LocationTrackingService.isRunning = true
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(PushSignals.WakeOutcome.CHECKED_IN, PushSignals.wake(context, "test"))
        assertNull("only while using: asked to check in, nothing started", shadowOf(context as Application).nextStartedService)

        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertEquals(PushSignals.WakeOutcome.CHECKED_IN, PushSignals.wake(context, "test"))
        assertEquals(listOf(LocationTrackingService.ACTION_START), started())
    }
}
