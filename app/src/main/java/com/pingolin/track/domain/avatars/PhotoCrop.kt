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

/**
 * The crop screen's arithmetic, as on the web: a square frame over a photo, the photo moved and zoomed
 * under it, never turned. At zoom 1 the photo just covers the frame: its shorter side fills it.
 */
object PhotoCrop {

    const val MIN_ZOOM = 1.0
    const val MAX_ZOOM = 4.0

    data class Size(val width: Int, val height: Int)

    /** What the frame shows: the zoom, and the point of the photo (in its own pixels) at the frame's centre. */
    data class Crop(val zoom: Double, val cx: Double, val cy: Double)

    /** The square the frame covers, in the photo's own pixels. */
    data class Rect(val x: Double, val y: Double, val side: Double)

    private fun shorterSide(size: Size): Double = minOf(size.width, size.height).toDouble()

    /** The frame's side in the photo's pixels, at [zoom]. */
    fun sideAt(size: Size, zoom: Double): Double = shorterSide(size) / zoom

    /** Where a photo starts: zoom 1, centred. */
    fun start(size: Size): Crop = clamp(size, Crop(MIN_ZOOM, size.width / 2.0, size.height / 2.0))

    /** [crop] within its limits: the zoom between 1 and 4, the frame nowhere off the photo. */
    fun clamp(size: Size, crop: Crop): Crop {
        val zoom = if (crop.zoom.isFinite()) crop.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        val half = sideAt(size, zoom) / 2
        fun inside(value: Double, length: Int): Double =
            (if (value.isFinite()) value else length / 2.0).coerceIn(half, maxOf(half, length - half))
        return Crop(zoom, inside(crop.cx, size.width), inside(crop.cy, size.height))
    }

    /** What to cut out of the photo. */
    fun rect(size: Size, crop: Crop): Rect {
        val (zoom, cx, cy) = clamp(size, crop)
        val side = sideAt(size, zoom)
        return Rect(
            x = (cx - side / 2).coerceIn(0.0, maxOf(0.0, size.width - side)),
            y = (cy - side / 2).coerceIn(0.0, maxOf(0.0, size.height - side)),
            side = side,
        )
    }

    /** The photo moved by ([dx], [dy]) on screen, under a frame [frame] wide there. */
    fun move(size: Size, crop: Crop, dx: Double, dy: Double, frame: Double): Crop {
        val now = clamp(size, crop)
        val perPixel = if (frame > 0) sideAt(size, now.zoom) / frame else 0.0
        return clamp(size, now.copy(cx = now.cx - dx * perPixel, cy = now.cy - dy * perPixel))
    }

    /** Zoomed to [zoom], the point of the photo under ([atX], [atY]), from the frame's top left, staying there. */
    fun zoom(size: Size, crop: Crop, zoom: Double, frame: Double, atX: Double = frame / 2, atY: Double = frame / 2): Crop {
        val now = clamp(size, crop)
        val to = clamp(size, now.copy(zoom = zoom)).zoom
        if (frame <= 0) return clamp(size, now.copy(zoom = to))
        // The point's distance from the centre, as a part of the frame, shrinks with the frame's side.
        val shrink = sideAt(size, now.zoom) - sideAt(size, to)
        return clamp(size, Crop(to, now.cx + (atX / frame - 0.5) * shrink, now.cy + (atY / frame - 0.5) * shrink))
    }
}
