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

package com.pingolin.track.ui.vermont

import android.content.DialogInterface
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.track.R
import com.pingolin.track.domain.vermont.MinorPushGate
import com.pingolin.track.ui.main.MainActivity
import kotlinx.coroutines.launch

/**
 * The once-only line: a minor whose phone is in Vermont has just set up a feature
 * that needs a kind of notification they have off (a place alert, an alert rule, a check-in rule). Said once, there:
 * "Alerts need notifications on.", with "Turn on" for that kind only. Declined or dismissed, the rule stays and it is
 * never said again for that kind on this phone. Nothing else in the app asks them to turn a kind on.
 */
object AlertsNeedNotifications {

    fun offer(fragment: Fragment, kind: String) {
        val activity = fragment.activity ?: return
        val status = MinorPushGate.status(activity) ?: return
        if (!status.lineDue(kind)) return
        status.lineShown(kind)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.vermont_alerts_need_notifications)
            .setPositiveButton(R.string.vermont_turn_on, null)
            .setNegativeButton(R.string.vermont_not_now, null)
            .show()
        // Closed only once the kind is on: a failure says so in place, and "Turn on" can be tapped again.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { button ->
            button.isEnabled = false
            activity.lifecycleScope.launch {
                status.setKind(kind, true)
                    .onSuccess {
                        dialog.dismiss()
                        (activity as? MainActivity)?.askSystemForNotifications()
                    }
                    .onFailure {
                        button.isEnabled = true
                        dialog.setMessage(activity.getString(R.string.went_wrong_try_again))
                    }
            }
        }
    }
}
