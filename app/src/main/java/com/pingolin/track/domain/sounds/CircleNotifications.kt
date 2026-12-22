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
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.pingolin.track.TrackApplication

/**
 * "Notify my circle" on this phone: whether it can be heard,
 * and what it takes to get it through Do Not Disturb.
 *
 * Android lets a channel ring through Do Not Disturb only when the person allows it: an app's own
 * `setBypassDnd(true)` takes effect only once the person has given the app Do Not Disturb access, and only on a
 * channel they have not changed. Track asks once (DoNotDisturbQuestion), makes the channel again after a grant
 * (afterAccessChange), and says so where it matters when the phone would keep the alarm quiet (health). Track never
 * changes Do Not Disturb itself (NeverChangesDoNotDisturbTest).
 */
object CircleNotifications {

    /** Why the alarm would not be heard on this phone, the first that holds; OK when it would. */
    enum class Health { OK, NOTIFICATIONS_OFF, CHANNEL_OFF, SILENT, DO_NOT_DISTURB }

    /** The channel "Notify my circle" posts on: its own once made (SoundChannels.ensureCircleChannel), else the first. */
    fun channelId(context: Context): String =
        if (context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(SoundChannels.CIRCLE_CHANNEL_ID) != null) {
            SoundChannels.CIRCLE_CHANNEL_ID
        } else {
            TrackApplication.SOS_CHANNEL_ID
        }

    fun health(context: Context): Health {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return Health.NOTIFICATIONS_OFF
        val manager = context.getSystemService(NotificationManager::class.java) ?: return Health.OK
        val channel = manager.getNotificationChannel(channelId(context)) ?: return Health.OK
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return Health.CHANNEL_OFF
        if (channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null) return Health.SILENT
        if (manager.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL && !channel.canBypassDnd()) {
            return Health.DO_NOT_DISTURB
        }
        return Health.OK
    }

    /** Whether the alarm's channel may ring through Do Not Disturb (its priority mode). */
    fun passesDoNotDisturb(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channelId(context))?.canBypassDnd() == true

    fun hasDoNotDisturbAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    /**
     * After the person gave or took back Do Not Disturb access: make the channels again, so a grant reaches the
     * alarm's channel (Android applies it to a channel the person has not changed). Cheap, and safe to call on every
     * resume: nothing changes when nothing is due.
     */
    fun afterAccessChange(context: Context) {
        if (hasDoNotDisturbAccess(context) && !passesDoNotDisturb(context)) NotificationChannelSetup.ensure(context)
    }

    /** Android's list of apps with Do Not Disturb access, where the person allows Track. */
    fun accessSettingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    /** The alarm channel's own page in the phone's settings: its sound, and on some phones its Do Not Disturb switch. */
    fun channelSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId(context))

    /** This app's notification page in the phone's settings. */
    fun appSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
}
