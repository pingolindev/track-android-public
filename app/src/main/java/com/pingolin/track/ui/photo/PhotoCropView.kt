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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import com.pingolin.track.domain.avatars.PhotoCrop

/**
 * The crop screen's photo under a square frame, with the round the others will see in it: dragged to move,
 * pinched to zoom (PhotoCrop). What it shows is kept by whoever set it ([onCrop]).
 */
class PhotoCropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** The photo was moved or zoomed. */
    var onCrop: ((PhotoCrop.Crop) -> Unit)? = null

    private var photo: Bitmap? = null
    private var crop: PhotoCrop.Crop? = null

    private val frame = RectF()
    private val shade = Path()

    /** What the round leaves out, inside the frame. */
    private val corners = Path()
    private val toScreen = Matrix()

    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadePaint = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * resources.displayMetrics.density
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(115, 0, 0, 0) }
    private val roundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }

    fun show(photo: Bitmap, crop: PhotoCrop.Crop) {
        if (this.photo === photo && this.crop == crop) return
        this.photo = photo
        this.crop = crop
        invalidate()
    }

    private fun size(photo: Bitmap) = PhotoCrop.Size(photo.width, photo.height)

    private fun change(to: (PhotoCrop.Size, PhotoCrop.Crop) -> PhotoCrop.Crop) {
        // While it saves, the photo stays where it was when Save was pressed.
        if (!isEnabled) return
        val photo = photo ?: return
        val now = crop ?: return
        val next = to(size(photo), now)
        if (next == now) return
        crop = next
        invalidate()
        onCrop?.invoke(next)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val margin = 16 * resources.displayMetrics.density
        val side = maxOf(0f, minOf(w, h) - 2 * margin)
        frame.set((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2)
        shade.reset()
        shade.fillType = Path.FillType.EVEN_ODD
        shade.addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
        shade.addRect(frame, Path.Direction.CW)
        corners.reset()
        corners.fillType = Path.FillType.EVEN_ODD
        corners.addRect(frame, Path.Direction.CW)
        corners.addOval(frame, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val photo = photo ?: return
        val crop = crop ?: return
        if (frame.isEmpty) return
        val rect = PhotoCrop.rect(size(photo), crop)
        val scale = (frame.width() / rect.side).toFloat()
        toScreen.setTranslate(-rect.x.toFloat(), -rect.y.toFloat())
        toScreen.postScale(scale, scale)
        toScreen.postTranslate(frame.left, frame.top)
        canvas.drawBitmap(photo, toScreen, photoPaint)
        canvas.drawPath(shade, shadePaint)
        canvas.drawPath(corners, cornerPaint)
        canvas.drawOval(frame, roundPaint)
        canvas.drawRect(frame, framePaint)
    }

    private val pinch = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                change { size, now ->
                    PhotoCrop.zoom(
                        size, now, now.zoom * detector.scaleFactor, frame.width().toDouble(),
                        (detector.focusX - frame.left).toDouble(), (detector.focusY - frame.top).toDouble(),
                    )
                }
                return true
            }
        },
    ).apply { isQuickScaleEnabled = false }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        // The photo follows the middle of the fingers that stay.
        val leaving = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val staying = (0 until event.pointerCount).filter { it != leaving }
        val x = staying.map { event.getX(it) }.average().toFloat()
        val y = staying.map { event.getY(it) }.average().toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = x
                downY = y
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> moved = true
            MotionEvent.ACTION_MOVE -> {
                if (!moved && Math.hypot((x - downX).toDouble(), (y - downY).toDouble()) > slop) {
                    moved = true
                } else if (moved) {
                    change { size, now -> PhotoCrop.move(size, now, (x - lastX).toDouble(), (y - lastY).toDouble(), frame.width().toDouble()) }
                }
            }
            MotionEvent.ACTION_UP -> if (!moved) performClick()
        }
        lastX = x
        lastY = y
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
