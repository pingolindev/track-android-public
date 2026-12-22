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
import com.google.gson.JsonObject

/**
 * What an alert is about, for its sound: its type, and the circle and person it concerns when this
 * phone knows them. A person id comes only from this phone's own reading of the alert, never from a
 * key the server could write into a push.
 */
data class SoundTarget(val alertType: String, val circleId: String? = null, val personId: String? = null)

/**
 * Where a notification is posted and whether it makes a sound.
 *
 * | The rule says | Posted on | Silent |
 * |---|---|---|
 * | unchanged (no kind) | the channel the code names | as the code says |
 * | "Notify my circle" | the Circle channel | as the code says |
 * | default | the kind's channel | as the code says |
 * | silent | the kind's channel | yes |
 * | a sound | that sound's channel | as the code says |
 *
 * The kind's channel stays the person's on/off switch: when they turned it off, nothing is posted, whatever was
 * picked. A sound's channel they turned off sends the post to the kind's channel instead.
 */
object SoundRouter {

    /** [channelId] null: posted nowhere. */
    data class Route(val channelId: String?, val silent: Boolean)

    fun route(
        context: Context,
        target: SoundTarget,
        settings: JsonObject?,
        me: String?,
        channelToday: String,
        silentToday: Boolean,
    ): Route {
        val choice = SoundRule.resolve(target.alertType, settings, target.circleId, target.personId, me)
        if (choice == SoundRule.UNCHANGED) return Route(channelToday, silentToday)
        val kind = SoundRule.kindOf(target.alertType) ?: return Route(channelToday, silentToday)
        if (kind == SoundRule.SOS) return Route(CircleNotifications.channelId(context), silentToday)
        val manager = context.getSystemService(NotificationManager::class.java)
        // The kind's channel, made at start (NotificationChannelSetup); where it isn't there, the one the code names.
        val kindChannel = SoundChannels.kindChannel(kind)?.takeIf { manager?.getNotificationChannel(it) != null } ?: channelToday
        fun off(id: String) = manager?.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE
        if (off(kindChannel)) return Route(null, silentToday)
        return when (choice) {
            SoundRule.DEFAULT -> Route(kindChannel, silentToday)
            SoundRule.SILENT -> Route(kindChannel, true)
            else -> {
                val preset = SoundChannels.ensurePreset(context, choice)
                Route(if (preset != null && !off(preset)) preset else kindChannel, silentToday)
            }
        }
    }
}
