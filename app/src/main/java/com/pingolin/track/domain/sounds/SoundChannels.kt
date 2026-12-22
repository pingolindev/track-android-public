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
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import com.pingolin.track.R
import com.pingolin.track.TrackApplication

/**
 * The channels that carry Track's sounds.
 *
 * - One channel per kind of alert, so each has its own switch and sound in the phone's settings. The new ones copy
 *   the person's `alerts` channel the first time they are made, and `alerts` stays for everything else, renamed
 *   "Other notifications".
 * - One channel per Track sound (`sound_<id>`, group "Track sounds"), made the first time someone picks that sound and
 *   never deleted. A channel is named after its sound, never after a person or a circle: Android backs channels up,
 *   and names and ids would show who someone watches.
 * - "Notify my circle" moves to `circle_notifications`, which has Track's circle sound, but only from a channel the
 *   person never changed, on Android 11 and later, with nothing posted on it. A channel they changed stays theirs.
 *
 * A channel's sound is fixed once it exists. Files are named by resource name in the URI
 * (`android.resource://<package>/raw/track_sound_<id>`), which an app update keeps, so a shipped file is never
 * renamed or removed.
 */
object SoundChannels {

    /** A channel's lock screen setting when nobody set one: NotificationManager.VISIBILITY_NO_OVERRIDE, hidden from apps. */
    private const val NO_LOCKSCREEN_OVERRIDE = -1000

    const val CIRCLE_CHANNEL_ID = "circle_notifications"
    const val CHECK_INS = "check_ins"
    const val ALERT_RULES = "alert_rules"
    const val DESTINATIONS = "destinations"
    const val CIRCLE_INVITES = "circle_invites"
    const val MEMBER_JOINED = "member_joined"
    const val GROUP_ID = "track_sounds"

    fun presetId(sound: String): String = "sound_$sound"

    /** The channel a kind posts on when its choice is "default" or "silent"; null for a kind with none. */
    fun kindChannel(kind: String): String? = when (kind) {
        SoundRule.PLACE_ALERT -> TrackApplication.PLACE_ALERTS_LOCAL_CHANNEL_ID
        SoundRule.CHECK_IN -> CHECK_INS
        SoundRule.SAFETY_ALERT -> ALERT_RULES
        SoundRule.DESTINATION -> DESTINATIONS
        SoundRule.CIRCLE_INVITE -> CIRCLE_INVITES
        SoundRule.MEMBER_JOINED -> MEMBER_JOINED
        else -> null
    }

    /** Each sound's vibration, so a sound can be told apart on silent too. */
    val VIBRATION: Map<String, LongArray> = mapOf(
        "chime" to longArrayOf(0, 120, 80, 120),
        "bell" to longArrayOf(0, 300),
        "pulse" to longArrayOf(0, 80, 80, 80, 80, 80),
        "drop" to longArrayOf(0, 60, 140, 140),
        "knock" to longArrayOf(0, 50, 90, 50, 90, 50),
        "rise" to longArrayOf(0, 80, 60, 120, 60, 200),
        SoundRule.CIRCLE to longArrayOf(0, 500, 200, 500, 200, 500),
    )

    fun soundUri(context: Context, sound: String): Uri =
        Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/raw/track_sound_$sound")

    /** Which Track sound [uri] is, or null for another. */
    fun soundOf(context: Context, uri: Uri): String? = SoundRule.SOUNDS.firstOrNull { soundUri(context, it) == uri }

    private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    /** The type channels, and the presets already made (NotificationChannelSetup, at every start). */
    fun ensure(context: Context, manager: NotificationManager) {
        val alerts = manager.getNotificationChannel(TrackApplication.ALERTS_CHANNEL_ID)
        val types = listOf(
            Triple(CHECK_INS, R.string.vermont_kind_check_in, R.string.notif_channel_check_ins_desc),
            Triple(ALERT_RULES, R.string.vermont_kind_safety_alert, R.string.notif_channel_alert_rules_desc),
            Triple(DESTINATIONS, R.string.vermont_kind_destination, R.string.notif_channel_destinations_desc),
            Triple(CIRCLE_INVITES, R.string.vermont_kind_circle_invite, R.string.notif_channel_invites_desc),
            Triple(MEMBER_JOINED, R.string.vermont_kind_member_joined, R.string.notif_channel_member_joined_desc),
        )
        manager.createNotificationChannels(types.map { (id, name, description) ->
            typeChannel(manager.getNotificationChannel(id), alerts, id, context.getString(name), context.getString(description))
        })
        // Presets already made, and their group: their names follow the phone's language. No group before the first.
        val made = SoundRule.ROUTINE.filter { manager.getNotificationChannel(presetId(it)) != null }
        if (made.isNotEmpty()) {
            manager.createNotificationChannelGroup(NotificationChannelGroup(GROUP_ID, context.getString(R.string.notif_channel_sounds_group)))
            made.forEach { manager.createNotificationChannel(preset(context, it)) }
        }
    }

    /**
     * A type channel: the first time, a copy of the person's `alerts` channel as it is (blocked if they blocked it),
     * then only its name and description, at the importance it has, so making it again never lowers it.
     */
    internal fun typeChannel(existing: NotificationChannel?, alerts: NotificationChannel?, id: String, name: String, description: String): NotificationChannel {
        val from = existing ?: alerts
        val channel = NotificationChannel(id, name, from?.importance ?: NotificationManager.IMPORTANCE_HIGH)
        channel.description = description
        if (existing == null && alerts != null) {
            channel.setSound(alerts.sound, alerts.audioAttributes)
            channel.enableVibration(alerts.shouldVibrate())
            channel.vibrationPattern = alerts.vibrationPattern
            channel.enableLights(alerts.shouldShowLights())
            channel.setShowBadge(alerts.canShowBadge())
            channel.lockscreenVisibility = alerts.lockscreenVisibility
        } else if (existing == null) {
            channel.enableVibration(true)
        }
        return channel
    }

    /** The preset channel for routine [sound], made now if it isn't yet; null for a sound that has none. */
    fun ensurePreset(context: Context, sound: String): String? {
        if (sound !in SoundRule.ROUTINE) return null
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        if (manager.getNotificationChannel(presetId(sound)) == null) {
            manager.createNotificationChannelGroup(NotificationChannelGroup(GROUP_ID, context.getString(R.string.notif_channel_sounds_group)))
            manager.createNotificationChannel(preset(context, sound))
        }
        return presetId(sound)
    }

    private fun preset(context: Context, sound: String): NotificationChannel =
        NotificationChannel(presetId(sound), soundName(context, sound), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.notif_channel_sound_desc)
            group = GROUP_ID
            setSound(soundUri(context, sound), ATTRIBUTES)
            enableVibration(true)
            vibrationPattern = VIBRATION.getValue(sound)
        }

    /** A Track sound's name, as the pickers show it. */
    fun soundName(context: Context, sound: String): String = context.getString(
        when (sound) {
            "chime" -> R.string.sound_name_chime
            "bell" -> R.string.sound_name_bell
            "pulse" -> R.string.sound_name_pulse
            "drop" -> R.string.sound_name_drop
            "knock" -> R.string.sound_name_knock
            "rise" -> R.string.sound_name_rise
            else -> R.string.sound_name_circle
        },
    )

    /**
     * The Circle channel "Notify my circle" posts on: `circle_notifications` once it
     * exists; before that `sos_emergency`, moved over only when nothing about it is the
     * person's own and nothing is posted on it. Made again each time, so its name follows the phone's language and a
     * Do Not Disturb grant reaches it.
     */
    fun ensureCircleChannel(context: Context, manager: NotificationManager) {
        val old = manager.getNotificationChannel(TrackApplication.SOS_CHANNEL_ID)
        val current = manager.getNotificationChannel(CIRCLE_CHANNEL_ID)
        when {
            current != null || old == null -> manager.createNotificationChannel(circleChannel(context))
            mayMove(old, manager, CircleNotifications.hasDoNotDisturbAccess(context)) -> {
                manager.createNotificationChannel(circleChannel(context))
                manager.deleteNotificationChannel(TrackApplication.SOS_CHANNEL_ID)
            }
            else -> manager.createNotificationChannel(oldCircleChannel(context))
        }
    }

    private fun circleChannel(context: Context): NotificationChannel =
        NotificationChannel(CIRCLE_CHANNEL_ID, context.getString(R.string.notif_circle_notifications), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.notif_channel_circle_desc)
            setSound(soundUri(context, SoundRule.CIRCLE), ATTRIBUTES)
            enableVibration(true)
            vibrationPattern = VIBRATION.getValue(SoundRule.CIRCLE)
            // Takes effect only with Do Not Disturb access, which Track asks for once (DoNotDisturbQuestion).
            setBypassDnd(true)
        }

    /** `sos_emergency` as Track has always made it: kept for a person who changed it. */
    private fun oldCircleChannel(context: Context): NotificationChannel =
        NotificationChannel(TrackApplication.SOS_CHANNEL_ID, context.getString(R.string.notif_circle_notifications), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.notif_channel_circle_desc)
            enableVibration(true)
            setBypassDnd(true)
        }

    /**
     * Whether `sos_emergency` is still as Track made it, so moving it takes nothing of the person's: Android 11 or later
     * (it says whether the sound was changed), importance and sound never set by the person, vibration, Do Not Disturb,
     * lock screen and badge as made, and nothing posted on it. Ringing through Do Not Disturb is as made either way
     * with access (the new channel gets it too); without access it can only be the person's own.
     */
    internal fun mayMove(old: NotificationChannel, manager: NotificationManager, hasAccess: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (old.hasUserSetImportance() || old.hasUserSetSound()) return false
        if (old.importance != NotificationManager.IMPORTANCE_HIGH) return false
        if (!old.shouldVibrate() || old.vibrationPattern != null) return false
        if (old.canBypassDnd() && !hasAccess) return false
        if (old.lockscreenVisibility != NO_LOCKSCREEN_OVERRIDE) return false
        if (!old.canShowBadge()) return false
        val posted = runCatching { manager.activeNotifications.any { it.notification.channelId == TrackApplication.SOS_CHANNEL_ID } }
            .getOrDefault(true)
        return !posted
    }

    /** How a sound plays: as a notification's, so a picker's sample follows the same volume and Silent mode. */
    fun attributes(): AudioAttributes = ATTRIBUTES
}
