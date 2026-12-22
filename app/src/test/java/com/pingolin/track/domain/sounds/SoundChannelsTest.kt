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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.R
import com.pingolin.track.TrackApplication
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The channels that carry the sounds. Robolectric keeps what the app hands
 * over and, making a channel again, changes only its name, description and group or lowers its importance, as Android
 * does; Android's own rules about Do Not Disturb can only be checked on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SoundChannelsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-")

    private fun channel(id: String): NotificationChannel? = manager.getNotificationChannel(id)

    @Test
    fun `a new phone gets the kinds' channels, Other notifications and the Circle channel with its sound`() {
        NotificationChannelSetup.ensure(context)
        for (id in listOf(SoundChannels.CHECK_INS, SoundChannels.ALERT_RULES, SoundChannels.DESTINATIONS, SoundChannels.CIRCLE_INVITES, SoundChannels.MEMBER_JOINED)) {
            assertEquals(id, NotificationManager.IMPORTANCE_HIGH, channel(id)!!.importance)
        }
        assertEquals(context.getString(R.string.vermont_kind_check_in), channel(SoundChannels.CHECK_INS)!!.name)
        assertEquals(context.getString(R.string.notif_channel_other_name), channel(TrackApplication.ALERTS_CHANNEL_ID)!!.name)
        assertEquals(context.getString(R.string.notif_channel_other_desc), channel(TrackApplication.ALERTS_CHANNEL_ID)!!.description)
        val circle = channel(SoundChannels.CIRCLE_CHANNEL_ID)!!
        assertEquals(SoundChannels.soundUri(context, SoundRule.CIRCLE), circle.sound)
        assertArrayEquals(SoundChannels.VIBRATION.getValue(SoundRule.CIRCLE), circle.vibrationPattern)
        assertTrue(circle.canBypassDnd())
        assertNull("no old alarm channel on a new phone", channel(TrackApplication.SOS_CHANNEL_ID))
        assertEquals(SoundChannels.CIRCLE_CHANNEL_ID, CircleNotifications.channelId(context))
    }

    @Test
    fun `the kinds' channels start as the person's alerts channel, blocked when it was`() {
        val custom = Uri.parse("content://media/internal/audio/media/42")
        manager.createNotificationChannel(NotificationChannel(TrackApplication.ALERTS_CHANNEL_ID, "Alerts", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(custom, Notification.AUDIO_ATTRIBUTES_DEFAULT)
            enableVibration(false)
            setShowBadge(false)
        })
        NotificationChannelSetup.ensure(context)
        val checkIns = channel(SoundChannels.CHECK_INS)!!
        assertEquals(NotificationManager.IMPORTANCE_LOW, checkIns.importance)
        assertEquals(custom, checkIns.sound)
        assertFalse(checkIns.shouldVibrate())
        assertFalse(checkIns.canShowBadge())
        assertEquals("the person's alerts channel keeps its own settings", NotificationManager.IMPORTANCE_LOW, channel(TrackApplication.ALERTS_CHANNEL_ID)!!.importance)
    }

    @Test
    fun `a blocked alerts channel gives blocked kinds' channels, and making them again lowers nothing`() {
        manager.createNotificationChannel(NotificationChannel(TrackApplication.ALERTS_CHANNEL_ID, "Alerts", NotificationManager.IMPORTANCE_NONE))
        NotificationChannelSetup.ensure(context)
        assertEquals(NotificationManager.IMPORTANCE_NONE, channel(SoundChannels.DESTINATIONS)!!.importance)
        // The person turns Destinations on, and blocks alerts' successor; the next start keeps their choice.
        channel(SoundChannels.DESTINATIONS)!!.importance = NotificationManager.IMPORTANCE_HIGH
        NotificationChannelSetup.ensure(context)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel(SoundChannels.DESTINATIONS)!!.importance)
    }

    @Test
    fun `a sound's channel is made when first picked, in Track sounds, named after the sound`() {
        NotificationChannelSetup.ensure(context)
        assertNull(channel(SoundChannels.presetId("bell")))
        assertEquals("sound_bell", SoundChannels.ensurePreset(context, "bell"))
        val bell = channel("sound_bell")!!
        assertEquals(SoundChannels.GROUP_ID, bell.group)
        assertEquals(context.getString(R.string.sound_name_bell), bell.name)
        assertEquals(Uri.parse("android.resource://${context.packageName}/raw/track_sound_bell"), bell.sound)
        assertArrayEquals(SoundChannels.VIBRATION.getValue("bell"), bell.vibrationPattern)
        assertFalse(bell.canBypassDnd())
        assertNull("the circle sound is Notify my circle's alone", SoundChannels.ensurePreset(context, SoundRule.CIRCLE))
        assertNull(SoundChannels.ensurePreset(context, "siren"))
    }

    @Test
    fun `no channel says who or which circle`() {
        NotificationChannelSetup.ensure(context)
        SoundRule.ROUTINE.forEach { SoundChannels.ensurePreset(context, it) }
        for (c in manager.notificationChannels) {
            for (text in listOf(c.id, c.name.toString(), c.description.orEmpty())) assertFalse(text, uuid.containsMatchIn(text))
        }
        assertEquals(SoundRule.ROUTINE.map { "sound_$it" }.toSet(), manager.notificationChannels.map { it.id }.filter { it.startsWith("sound_") }.toSet())
    }

    /** sos_emergency as Track made it before it had sounds of its own. */
    private fun oldAlarmChannel(): NotificationChannel =
        NotificationChannel(TrackApplication.SOS_CHANNEL_ID, "Circle notifications", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            setBypassDnd(true)
        }.also { manager.createNotificationChannel(it) }

    @Test
    fun `an untouched alarm channel with nothing on it moves to its own sound`() {
        oldAlarmChannel().setBypassDnd(false) // what Android leaves without Do Not Disturb access
        NotificationChannelSetup.ensure(context)
        assertNotNull(channel(SoundChannels.CIRCLE_CHANNEL_ID))
        assertTrue(shadowOf(manager).isChannelDeleted(TrackApplication.SOS_CHANNEL_ID))
        assertEquals(SoundChannels.CIRCLE_CHANNEL_ID, CircleNotifications.channelId(context))
    }

    @Test
    fun `an alarm channel the person changed, or with an alarm on it, stays`() {
        oldAlarmChannel().apply { setBypassDnd(false); lockscreenVisibility = Notification.VISIBILITY_SECRET }
        NotificationChannelSetup.ensure(context)
        assertNull(channel(SoundChannels.CIRCLE_CHANNEL_ID))
        assertEquals(TrackApplication.SOS_CHANNEL_ID, CircleNotifications.channelId(context))
    }

    @Test
    fun `an alarm still on the old channel keeps it there`() {
        oldAlarmChannel().setBypassDnd(false)
        manager.notify(7, Notification.Builder(context, TrackApplication.SOS_CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_alert).build())
        NotificationChannelSetup.ensure(context)
        assertNull(channel(SoundChannels.CIRCLE_CHANNEL_ID))
        assertFalse(shadowOf(manager).isChannelDeleted(TrackApplication.SOS_CHANNEL_ID))
    }

    @Test
    fun `without Do Not Disturb access, an alarm channel that rings through it is the person's and stays`() {
        oldAlarmChannel()
        NotificationChannelSetup.ensure(context)
        assertNull(channel(SoundChannels.CIRCLE_CHANNEL_ID))
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        NotificationChannelSetup.ensure(context)
        assertNotNull("with access, ringing through is as Track made it", channel(SoundChannels.CIRCLE_CHANNEL_ID))
    }

    @Test
    @Config(sdk = [29])
    fun `before Android 11 the alarm channel never moves`() {
        oldAlarmChannel().setBypassDnd(false)
        NotificationChannelSetup.ensure(context)
        assertNull(channel(SoundChannels.CIRCLE_CHANNEL_ID))
    }
}
