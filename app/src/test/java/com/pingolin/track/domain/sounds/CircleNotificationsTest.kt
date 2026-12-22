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

package com.pingolin.track.domain.sounds

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.TrackApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Whether "Notify my circle" can be heard on this phone, and the channels Track makes
 * for it.
 *
 * Robolectric keeps a channel as the app hands it over, and making it again changes only its name, description and
 * group, or lowers its importance, as Android does. The rest of what Android does is the device's: without Do Not
 * Disturb access it drops the app's own request to ring through, and with access it applies that request to a
 * channel the person has not changed. These tests set the stored channel as Android would leave it; the rest can only
 * be checked on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CircleNotificationsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        NotificationChannelSetup.ensure(context)
    }

    /** The stored alarm channel, as the person's changes and Android's own rules leave it. */
    private fun alarmChannel(importance: Int, sound: Boolean = true, bypass: Boolean = false) {
        manager.getNotificationChannel(CircleNotifications.channelId(context)).apply {
            this.importance = importance
            if (!sound) setSound(null, null)
            setBypassDnd(bypass)
        }
    }

    private fun alarmDescription(): String? = manager.getNotificationChannel(CircleNotifications.channelId(context)).description

    @Test
    fun `the channels Track makes, the alarm's asking to ring through Do Not Disturb`() {
        val alarm = manager.getNotificationChannel(CircleNotifications.channelId(context))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, alarm.importance)
        assertTrue("asked; Android keeps it only with access", alarm.canBypassDnd())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(TrackApplication.ALERTS_CHANNEL_ID).importance)
        assertFalse(manager.getNotificationChannel(TrackApplication.ALERTS_CHANNEL_ID).canBypassDnd())
        val place = manager.getNotificationChannel(TrackApplication.PLACE_ALERTS_LOCAL_CHANNEL_ID)
        assertEquals("Arrivals and departures at your places", place.description)
        assertFalse(place.canBypassDnd())
        assertNull(manager.getNotificationChannel(TrackApplication.LOCATION_CHANNEL_ID).sound)
        assertEquals(SoundChannels.CIRCLE_CHANNEL_ID, CircleNotifications.channelId(context))
    }

    @Test
    fun `heard as Track makes it`() {
        alarmChannel(NotificationManager.IMPORTANCE_HIGH)
        assertEquals(CircleNotifications.Health.OK, CircleNotifications.health(context))
    }

    @Test
    fun `notifications off for Track come first`() {
        alarmChannel(NotificationManager.IMPORTANCE_NONE)
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals(CircleNotifications.Health.NOTIFICATIONS_OFF, CircleNotifications.health(context))
    }

    @Test
    fun `a blocked channel, then a quiet one`() {
        alarmChannel(NotificationManager.IMPORTANCE_NONE)
        assertEquals(CircleNotifications.Health.CHANNEL_OFF, CircleNotifications.health(context))
        alarmChannel(NotificationManager.IMPORTANCE_LOW)
        assertEquals(CircleNotifications.Health.SILENT, CircleNotifications.health(context))
        alarmChannel(NotificationManager.IMPORTANCE_HIGH, sound = false)
        assertEquals(CircleNotifications.Health.SILENT, CircleNotifications.health(context))
    }

    @Test
    fun `with Do Not Disturb on, said only when the channel can't get through`() {
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        alarmChannel(NotificationManager.IMPORTANCE_HIGH, bypass = false)
        assertEquals(CircleNotifications.Health.OK, CircleNotifications.health(context))
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        assertEquals(CircleNotifications.Health.DO_NOT_DISTURB, CircleNotifications.health(context))
        alarmChannel(NotificationManager.IMPORTANCE_HIGH, bypass = true)
        assertEquals(CircleNotifications.Health.OK, CircleNotifications.health(context))
    }

    @Test
    fun `after a grant the channels are made again, and with no access nothing is made`() {
        // Making the channel again sets its description back, which shows here that it was made again.
        val made = context.getString(com.pingolin.track.R.string.notif_channel_circle_desc)
        alarmChannel(NotificationManager.IMPORTANCE_HIGH, bypass = false)
        manager.getNotificationChannel(CircleNotifications.channelId(context)).description = "changed"
        CircleNotifications.afterAccessChange(context)
        assertEquals("no access: nothing made again", "changed", alarmDescription())
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        CircleNotifications.afterAccessChange(context)
        assertEquals("access, and the channel can't get through: made again", made, alarmDescription())
        alarmChannel(NotificationManager.IMPORTANCE_HIGH, bypass = true)
        manager.getNotificationChannel(CircleNotifications.channelId(context)).description = "changed"
        CircleNotifications.afterAccessChange(context)
        assertEquals("it gets through already: nothing made again", "changed", alarmDescription())
    }

    @Test
    fun `the ways to change it are the alarm channel's page, Android's access list and Track's notification page`() {
        val channel = CircleNotifications.channelSettingsIntent(context)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channel.action)
        assertEquals(context.packageName, channel.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(CircleNotifications.channelId(context), channel.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        assertEquals(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, CircleNotifications.accessSettingsIntent().action)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, CircleNotifications.appSettingsIntent(context).action)
    }
}
