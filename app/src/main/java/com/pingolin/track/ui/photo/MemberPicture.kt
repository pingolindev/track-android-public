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
package com.pingolin.track.ui.photo

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.TextView
import com.pingolin.track.R
import com.pingolin.track.domain.repository.AvatarRepository
import com.pingolin.track.util.A11yInk

/**
 * A person's picture, round, in place of their initials, in a ring of the colour their initials stand on.
 * Someone who isn't live is drawn grey, so a picture never hides it: the ring, and the picture without colour
 * and faded into it.
 */
object MemberPicture {

    /** The fill of someone who isn't live. */
    const val NOT_LIVE = 0xFF9E9E9E.toInt()

    /** 60%. */
    private const val FADED = 153

    /** The ring inside a map marker's white border, whose inner edge lies half a border inside the disc's. */
    fun markerRadius(discRadius: Float, border: Float, density: Float): Float = discRadius - border / 2 - 3 * density

    /** Draw [picture] round, filling a circle of [radius] at ([cx], [cy]). */
    fun draw(canvas: Canvas, picture: Bitmap, cx: Float, cy: Float, radius: Float, live: Boolean) {
        val scale = 2 * radius / minOf(picture.width, picture.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(cx - picture.width * scale / 2, cy - picture.height * scale / 2)
                    },
                )
            }
            if (!live) {
                colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                alpha = FADED
            }
        }
        canvas.drawCircle(cx, cy, radius, paint)
    }

    /**
     * [view] as a person's round: [picture] in a ring of [ringDp], or [initials] on [color]. The initials keep
     * their colour whether the person is [live] or not.
     */
    fun bind(view: TextView, initials: String, color: Int, picture: AvatarRepository.HeldPicture?, live: Boolean, ringDp: Float) {
        if (picture == null) {
            view.text = initials
            view.setBackgroundResource(R.drawable.bg_member_avatar)
            view.backgroundTintList = ColorStateList.valueOf(color)
            view.setTextColor(A11yInk.ink(color))
        } else {
            view.text = ""
            view.backgroundTintList = null
            view.background = Round(picture.bitmap, if (live) color else NOT_LIVE, ringDp * view.resources.displayMetrics.density, live)
        }
    }

    private class Round(
        private val picture: Bitmap,
        ring: Int,
        private val ringPx: Float,
        private val live: Boolean,
    ) : Drawable() {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring }

        override fun draw(canvas: Canvas) {
            val cx = bounds.exactCenterX()
            val cy = bounds.exactCenterY()
            val radius = minOf(bounds.width(), bounds.height()) / 2f
            canvas.drawCircle(cx, cy, radius, ringPaint)
            MemberPicture.draw(canvas, picture, cx, cy, radius - ringPx, live)
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

/** A name as one or two initials: "Alice Smith" is "AS", "Bob" is "B", "" is "?". */
fun initialsOf(name: String): String =
    name.trim().split(Regex("\\s+")).mapNotNull { it.firstOrNull()?.uppercaseChar() }.take(2).joinToString("").ifEmpty { "?" }
