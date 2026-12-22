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

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.pingolin.track.R
import com.pingolin.track.TrackApplication

/**
 * The notification channels Track makes at every start (TrackApplication.onCreate), and again when Android grants
 * Track Do Not Disturb access (CircleNotifications.afterAccessChange). Made again at each start, so the names follow
 * the phone's language.
 *
 * A channel's sound, vibration and importance are the person's once it exists ("After you create a notification
 * channel, you can't change the notification behaviors", Android's channels guide): making it again changes only
 * its name and description, and lowers nothing. One field is the exception, for an app with Do Not Disturb access:
 * `setBypassDnd(true)` on the Circle notifications channel takes effect then, as long as the person has not changed
 * the channel (AOSP PreferencesHelper.createNotificationChannel). Without that access Android sets it back to false,
 * whatever this code asks.
 */
object NotificationChannelSetup {

    fun ensure(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return

        // IMPORTANCE_LOW: notification stays in the shade, no heads-up
        // popup, no sound or vibration. Matches the standard pattern
        // for foreground-service "process is running" notifications.
        // Note: existing installs that already have this channel keep
        // whatever importance the OS recorded (channel settings are
        // sticky). Clear app data or set it manually to re-pick this.
        val locationChannel = NotificationChannel(
            TrackApplication.LOCATION_CHANNEL_ID,
            context.getString(R.string.notif_channel_location),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_location_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }

        // What has no kind of its own (SoundRule): circle changes, account notices and the like. Each kind of alert
        // has its own channel now (SoundChannels), so this one is "Other notifications". Its id stays: the person's
        // settings for it stay with it, and the kinds' channels start as copies of it.
        val alertsChannel = NotificationChannel(
            TrackApplication.ALERTS_CHANNEL_ID,
            context.getString(R.string.notif_channel_other_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_other_desc)
            enableVibration(true)
        }

        // Place crossings, whichever path found them: a server push and the copy this device names from its own
        // evaluation (PlaceAlertEvaluator) share it, so the sound a person picks for place alerts is the one they
        // hear first. Which path posted is in the notification's extras (AlertHandler.EXTRA_LOCAL_EVALUATED).
        val placeAlertsLocalChannel = NotificationChannel(
            TrackApplication.PLACE_ALERTS_LOCAL_CHANNEL_ID,
            context.getString(R.string.notification_channel_places),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_place_desc)
            enableVibration(true)
        }

        notificationManager.createNotificationChannels(
            listOf(locationChannel, alertsChannel, placeAlertsLocalChannel)
        )
        // After "alerts", which the kinds' channels copy the first time. Then "Notify my circle"'s channel: its id
        // and the person's settings for it are SoundChannels.ensureCircleChannel's to keep or move.
        SoundChannels.ensure(context, notificationManager)
        SoundChannels.ensureCircleChannel(context, notificationManager)
    }
}
