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

package com.pingolin.track.ui.alerts.history

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pingolin.track.R
import com.pingolin.track.databinding.ItemAlertEventBinding
import com.pingolin.track.ui.checkin.CheckInChoices
import com.pingolin.track.util.AlertHandler
import com.pingolin.track.util.missedCheckInByWords
import com.pingolin.track.util.missedCheckInWords
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date

data class AlertEventItem(
    val id: String,
    val type: String, // "low_battery", "offline", "inactivity"
    val message: String,
    val dayBucket: Int,
    val isAcknowledged: Boolean,
    val circleName: String? = null,
    /** A firing this phone saw end: "Resolved", in place of Triggered/Acknowledged. */
    val resolved: Boolean = false,
    /** Exact firing time (epoch millis) when known (local events); null → use [dayBucket]. */
    val timestampMillis: Long? = null,
    /**
     * A missed check-in recorded here: whom it was about and the rule's limit, for its
     * notification's words (missedCheckInWords), said with this phone's language; a scheduled
     * rule's by its time as set ([dueMinute], missedCheckInByWords). An inactivity firing's the
     * same way: whom (none on one the server recorded) and the rule's hours.
     */
    val memberName: String? = null,
    val timeoutHours: Int? = null,
    val dueMinute: Int? = null,
    /** A past check-in ([type] "check_in", HistoryCheckIns): its type, and whether it is this account's. */
    val checkInType: String? = null,
    val ownCheckIn: Boolean = false,
)

class AlertEventAdapter() : ListAdapter<AlertEventItem, AlertEventAdapter.AlertEventViewHolder>(AlertEventDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlertEventViewHolder {
        val binding = ItemAlertEventBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AlertEventViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AlertEventViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AlertEventViewHolder(
        private val binding: ItemAlertEventBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(event: AlertEventItem) {
            if (event.type == AlertHandler.TYPE_CHECK_IN) return bindCheckIn(event)
            binding.tvStatus.visibility = View.VISIBLE
            val context = binding.root.context
            // Icon based on type
            val icon = when (event.type) {
                "low_battery" -> "🔋"
                "offline" -> "📡"
                "inactivity", AlertHandler.TYPE_MISSED_CHECK_IN -> "⏰"
                else -> "⚠️"
            }
            binding.tvIcon.text = icon

            // Title based on type
            binding.tvTitle.setText(
                when (event.type) {
                    "low_battery" -> R.string.alerts_history_low_battery
                    "offline" -> R.string.alerts_history_offline
                    "inactivity" -> R.string.alerts_history_inactivity
                    AlertHandler.TYPE_MISSED_CHECK_IN -> R.string.missed_check_in_title
                    else -> R.string.alerts_alert
                }
            )

            // An inactivity firing, and a missed check-in recorded here, say their words in this
            // phone's language.
            val message = when {
                event.type == "inactivity" && event.timeoutHours != null -> inactivityWords(context, event, event.timeoutHours)
                event.memberName != null && event.dueMinute != null -> missedCheckInByWords(context, event.memberName, event.dueMinute)
                event.memberName != null && event.timeoutHours != null -> missedCheckInWords(context, event.memberName, event.timeoutHours)
                else -> event.message
            }
            // Message (append the circle name to disambiguate across circles); a firing whose
            // words are sealed has none, and shows its circle alone.
            binding.tvMessage.text = listOfNotNull(message.takeIf { it.isNotBlank() }, event.circleName).joinToString(" · ")

            // Status
            binding.tvStatus.setText(
                when {
                    event.resolved -> R.string.alerts_history_resolved
                    event.isAcknowledged -> R.string.alerts_history_acknowledged
                    else -> R.string.alerts_history_triggered
                }
            )
            binding.tvStatus.alpha = if (event.isAcknowledged) 0.6f else 1.0f

            // When it fired: exact local time when we have it (local events), else the day label.
            binding.tvTime.text = formatWhen(context, event)

        }

        /**
         * An inactivity firing: "Ana: no location for 6h", or "Ana: was silent 6h, now active" once
         * they shared again; one the server recorded names nobody.
         */
        private fun inactivityWords(context: Context, event: AlertEventItem, hours: Int): String = when {
            event.memberName == null ->
                context.resources.getQuantityString(R.plurals.alerts_history_inactivity_detected, hours, hours)
            event.resolved -> context.getString(R.string.alerts_history_silent_now_active, event.memberName, hours)
            else -> context.getString(R.string.alerts_history_no_location, event.memberName, hours)
        }

        /**
         * A past check-in of someone a check-in rule is about (HistoryCheckIns): "{name} checked in"
         * or "You checked in", with the check-in screen's icon for its type, the type's name when it
         * isn't the plain one, its circle and its time. No status: nothing was triggered.
         */
        private fun bindCheckIn(event: AlertEventItem) {
            val context = binding.root.context
            val type = event.checkInType.orEmpty()
            val (icon, label) = CheckInChoices.label(context, type)
            binding.tvIcon.text = icon
            val name = event.memberName?.takeIf { it.isNotBlank() }
            binding.tvTitle.text = when {
                event.ownCheckIn -> context.getString(R.string.history_you_checked_in)
                name != null -> context.getString(R.string.history_checked_in, name)
                // No name to put in the line: its own whole line.
                else -> context.getString(R.string.alerts_history_member_checked_in)
            }
            binding.tvMessage.text = listOfNotNull(label.takeIf { type in HistoryCheckIns.NAMED_TYPES }, event.circleName).joinToString(" · ")
            binding.tvStatus.visibility = View.GONE
            binding.tvStatus.alpha = 1.0f
            binding.tvTime.text = formatWhen(context, event)
        }
    }

    companion object {
        /**
         * "Today · 2:14 PM" when an exact time is known (local events), else a day-bucket label. The
         * time in this phone's language and its 12- or 24-hour setting.
         */
        private fun formatWhen(context: Context, event: AlertEventItem): String {
            val millis = event.timestampMillis
            return if (millis != null) {
                val zone = ZoneId.systemDefault()
                val daysAgo = ChronoUnit.DAYS.between(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate(), LocalDate.now(zone))
                val time = android.text.format.DateFormat.getTimeFormat(context).format(Date(millis))
                "${dayLabel(context, daysAgo.toInt())} · $time"
            } else {
                dayLabel(context, (System.currentTimeMillis() / 86_400_000L).toInt() - event.dayBucket)
            }
        }

        /**
         * A day [daysAgo] as the bell says it: by the phone's calendar for an exact time, else from a
         * UTC day bucket (the bell's day-bucket fallback).
         */
        private fun dayLabel(context: Context, daysAgo: Int): String {
            val res = context.resources
            return when {
                // Also a time slightly ahead (clock skew): today, never a negative count.
                daysAgo <= 0 -> context.getString(R.string.alerts_history_today)
                daysAgo == 1 -> context.getString(R.string.alerts_history_yesterday)
                daysAgo < 7 -> res.getQuantityString(R.plurals.alerts_history_days_ago, daysAgo, daysAgo)
                daysAgo < 30 -> res.getQuantityString(R.plurals.alerts_history_weeks_ago, daysAgo / 7, daysAgo / 7)
                else -> res.getQuantityString(R.plurals.alerts_history_months_ago, daysAgo / 30, daysAgo / 30)
            }
        }
    }

    class AlertEventDiffCallback : DiffUtil.ItemCallback<AlertEventItem>() {
        override fun areItemsTheSame(oldItem: AlertEventItem, newItem: AlertEventItem): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: AlertEventItem, newItem: AlertEventItem): Boolean {
            return oldItem == newItem
        }
    }
}
