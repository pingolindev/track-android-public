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

import android.content.Intent
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.pingolin.track.R
import com.pingolin.track.databinding.ViewCircleNotificationsWarningBinding
import com.pingolin.track.domain.sounds.CircleNotifications

/**
 * The card that says when this phone would keep "Notify my circle" quiet, and the way to change it: on the Alerts
 * tab and in Sounds. The server's promise ("Circle notifications can't be turned
 * off") holds for delivery; this covers the phone. Hidden when nothing is in the way. The Do Not Disturb line shows
 * only while Do Not Disturb is on.
 */
object CircleNotificationsWarning {

    fun bind(warning: ViewCircleNotificationsWarningBinding, fragment: Fragment, onChanged: () -> Unit = {}) {
        val context = fragment.context ?: return
        val health = CircleNotifications.health(context)
        val words = when (health) {
            CircleNotifications.Health.OK -> null
            CircleNotifications.Health.NOTIFICATIONS_OFF -> R.string.sounds_warn_notifications_off
            CircleNotifications.Health.CHANNEL_OFF -> R.string.sounds_warn_circle_off
            CircleNotifications.Health.SILENT -> R.string.sounds_warn_circle_silent
            CircleNotifications.Health.DO_NOT_DISTURB -> R.string.sounds_warn_dnd
        }
        warning.root.isVisible = words != null
        if (words == null) return
        warning.tvCircleNotificationsWarning.setText(words)
        warning.btnCircleNotificationsWarning.setOnClickListener {
            val activity = fragment.activity ?: return@setOnClickListener
            when {
                health == CircleNotifications.Health.NOTIFICATIONS_OFF -> open(fragment, CircleNotifications.appSettingsIntent(activity))
                health == CircleNotifications.Health.DO_NOT_DISTURB && !CircleNotifications.hasDoNotDisturbAccess(activity) ->
                    DoNotDisturbQuestion.show(activity, onChanged)
                else -> open(fragment, CircleNotifications.channelSettingsIntent(activity))
            }
        }
    }

    private fun open(fragment: Fragment, intent: Intent) {
        runCatching { fragment.startActivity(intent) }
    }
}
