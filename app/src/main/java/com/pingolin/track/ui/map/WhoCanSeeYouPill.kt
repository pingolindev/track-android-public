/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.ui.map

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.pingolin.track.R
import com.pingolin.track.domain.whocansee.SignState

/**
 * The map's sign (who can see you) as one of its looks: lit while anyone gets this account's location (a
 * shield instead of the dot while it goes as a privacy zone's center), grey while paused, amber while the phone
 * can't send or sends only while Track runs, outlined with nobody else. Its words say the count; its description
 * says the rest.
 */
internal object WhoCanSeeYouPill {

    /**
     * [notificationsOff]: a known minor whose notifications are off. "Notifications off" goes under the state, on a
     * smaller second line, and first in what is read out: their phone shows no notice of sharing meanwhile.
     */
    fun show(button: MaterialButton, state: SignState, notificationsOff: Boolean = false) {
        showState(button, state)
        if (notificationsOff) {
            val off = button.context.getString(R.string.sign_notifications_off)
            button.text = android.text.SpannableStringBuilder(button.text)
                .append("\n")
                .append(off, android.text.style.RelativeSizeSpan(NOTIFICATIONS_OFF_SIZE), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            button.contentDescription = listOf(off, button.contentDescription).joinToString(". ")
        }
    }

    /** The second line's size against the pill's 14sp. */
    internal const val NOTIFICATIONS_OFF_SIZE = 0.86f

    private fun showState(button: MaterialButton, state: SignState) {
        val context = button.context
        val res = context.resources
        fun color(id: Int) = ContextCompat.getColor(context, id)
        when (state) {
            is SignState.Sharing -> {
                val zone = state.zoneName != null
                button.text = res.getQuantityString(R.plurals.sign_count, state.count, state.count)
                button.contentDescription = res.getQuantityString(
                    if (zone) R.plurals.sign_cd_zone else R.plurals.sign_cd_sharing, state.count, state.count,
                )
                paint(
                    button, background = color(R.color.primary), text = Color.WHITE, stroke = null,
                    icon = if (zone) R.drawable.ic_sign_shield else R.drawable.ic_sign_dot,
                    // The dot keeps its own white and halo; the shield takes the text's white.
                    iconTint = if (zone) Color.WHITE else null,
                )
            }
            is SignState.Limited -> {
                // The count, in Not sending's amber look: it reaches them only while Track runs.
                button.text = res.getQuantityString(R.plurals.sign_count, state.count, state.count)
                button.contentDescription = res.getQuantityString(R.plurals.sign_cd_limited, state.count, state.count)
                val text = color(R.color.sign_alert_text)
                paint(
                    button, background = color(R.color.sign_alert_bg), text = text, stroke = color(R.color.sign_alert_stroke),
                    icon = R.drawable.ic_warning, iconTint = text,
                )
            }
            SignState.Paused -> {
                button.setText(R.string.sign_paused)
                button.contentDescription = context.getString(R.string.sign_cd_paused)
                val text = color(R.color.sign_dark_text)
                paint(button, background = color(R.color.sign_paused_bg), text = text, stroke = null, icon = R.drawable.ic_sign_pause, iconTint = text)
            }
            SignState.NotSending -> {
                button.setText(R.string.sign_not_sending)
                button.contentDescription = context.getString(R.string.sign_cd_not_sending)
                val text = color(R.color.sign_alert_text)
                paint(
                    button, background = color(R.color.sign_alert_bg), text = text, stroke = color(R.color.sign_alert_stroke),
                    icon = R.drawable.ic_warning, iconTint = text,
                )
            }
            SignState.OnlyYou -> {
                button.setText(R.string.sign_only_you)
                button.contentDescription = context.getString(R.string.sign_cd_only_you)
                paint(button, background = Color.WHITE, text = color(R.color.sign_dark_text), stroke = color(R.color.sign_none_stroke), icon = null, iconTint = null)
            }
        }
        button.visibility = View.VISIBLE
    }

    private fun paint(
        button: MaterialButton,
        @ColorInt background: Int,
        @ColorInt text: Int,
        @ColorInt stroke: Int?,
        @DrawableRes icon: Int?,
        @ColorInt iconTint: Int?,
    ) {
        button.backgroundTintList = ColorStateList.valueOf(background)
        button.setTextColor(text)
        button.strokeWidth = if (stroke == null) 0 else (button.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        if (stroke != null) button.strokeColor = ColorStateList.valueOf(stroke)
        button.icon = icon?.let { ContextCompat.getDrawable(button.context, it) }
        button.iconTint = iconTint?.let { ColorStateList.valueOf(it) }
    }
}
