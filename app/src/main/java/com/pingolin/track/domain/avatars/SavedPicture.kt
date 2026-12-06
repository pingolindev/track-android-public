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
package com.pingolin.track.domain.avatars

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import java.io.ByteArrayOutputStream

/** The picture that is saved: a 512 px JPEG of at most 96 KB, with nothing in it but pixels. */
internal object SavedPicture {

    const val SIDE = 512
    const val MAX_BYTES = 96 * 1024

    /** Tried in this order, until the JPEG is small enough. */
    val QUALITIES = listOf(85, 80, 70, 60, 50, 40, 30)

    /** The square [rect] of [photo] as that JPEG; null when it can't be made. */
    fun cut(photo: Bitmap, rect: PhotoCrop.Rect): ByteArray? {
        val square = square(photo, rect)
        return fit { quality ->
            val out = ByteArrayOutputStream()
            if (square.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
        }
    }

    /** What [encode] makes at the first quality that is small enough, without metadata; null when none is. */
    fun fit(encode: (quality: Int) -> ByteArray?): ByteArray? {
        for (quality in QUALITIES) {
            val jpeg = encode(quality)?.let { JpegHeader.withoutMetadata(it) } ?: return null
            if (jpeg.size <= MAX_BYTES) return jpeg.takeIf { JpegHeader.size(it) == JpegHeader.Size(SIDE, SIDE) }
        }
        return null
    }

    /**
     * [rect] of [photo], [SIDE] px wide and high, on white (a JPEG has no transparency). Reduced by halves,
     * so no pixel of a large photo is skipped.
     */
    private fun square(photo: Bitmap, rect: PhotoCrop.Rect): Bitmap {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        var from = photo
        var left = rect.x
        var top = rect.y
        var side = rect.side
        while (true) {
            val next = if (side / 2 >= SIDE) (side / 2).toInt() else SIDE
            val scale = (next / side).toFloat()
            val to = Bitmap.createBitmap(next, next, Bitmap.Config.ARGB_8888)
            Canvas(to).apply {
                drawColor(Color.WHITE)
                drawBitmap(from, Matrix().apply { setTranslate(-left.toFloat(), -top.toFloat()); postScale(scale, scale) }, paint)
            }
            if (from !== photo) from.recycle()
            if (next == SIDE) return to
            from = to
            left = 0.0
            top = 0.0
            side = next.toDouble()
        }
    }
}
