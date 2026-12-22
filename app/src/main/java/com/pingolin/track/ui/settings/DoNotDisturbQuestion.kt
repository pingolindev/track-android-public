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

package com.pingolin.track.ui.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import android.os.UserManager
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.track.R
import com.pingolin.track.domain.sounds.CircleNotifications
import kotlinx.coroutines.launch

/**
 * The one question about letting "Notify my circle" ring through Do Not Disturb. Asked
 * once per install, at the end of the startup chain, and only where it can help:
 * notifications on, no access yet, not a work profile (Android: "Managed profiles
 * cannot grant Notification Policy access"), the account in a circle with someone else, and no other question in
 * the same launch. The Sounds screen's row asks again on request.
 *
 * Marked as asked when the person answers, never when it shows: MainActivity is recreated on rotation and a plain
 * dialog dies with it. The mark is the device's (a sign-out keeps it), as Android's access is.
 */
object DoNotDisturbQuestion {

    private const val PREFS = "notification_sounds_device"
    private const val ASKED = "dnd_access_asked"

    fun asked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    private fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
    }

    /** Whether the question may be put now, the circle aside. */
    fun mayAsk(context: Context): Boolean {
        if (asked(context)) return false
        if (CircleNotifications.hasDoNotDisturbAccess(context) || CircleNotifications.passesDoNotDisturb(context)) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.getSystemService(UserManager::class.java)?.isManagedProfile == true
        ) return false
        return true
    }

    /** The startup ask: once, and only when someone else could ask this phone's person to check on them. */
    fun askOnceAtStart(activity: Activity, scope: LifecycleCoroutineScope, hasSomeoneElse: suspend () -> Boolean) {
        if (!mayAsk(activity)) return
        scope.launch {
            if (!runCatching { hasSomeoneElse() }.getOrDefault(false)) return@launch
            if (activity.isFinishing || activity.isDestroyed || !mayAsk(activity)) return@launch
            show(activity)
        }
    }

    /** The question. "Continue" opens Android's Do Not Disturb access list, where the person allows Track. */
    fun show(activity: Activity, onAnswered: () -> Unit = {}) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.sounds_dnd_ask_title)
            .setMessage(R.string.sounds_dnd_ask_body)
            .setPositiveButton(R.string.sounds_dnd_ask_continue) { _, _ ->
                markAsked(activity)
                open(activity)
                onAnswered()
            }
            .setNegativeButton(R.string.sounds_dnd_ask_not_now) { _, _ ->
                markAsked(activity)
                onAnswered()
            }
            .setOnCancelListener {
                markAsked(activity)
                onAnswered()
            }
            .show()
    }

    /** Android's access list; where a phone has none, the channel's own page, which may hold the same switch. */
    private fun open(activity: Activity) {
        try {
            activity.startActivity(CircleNotifications.accessSettingsIntent())
        } catch (_: ActivityNotFoundException) {
            runCatching { activity.startActivity(CircleNotifications.channelSettingsIntent(activity)) }
        }
    }
}
