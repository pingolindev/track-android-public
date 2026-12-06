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

import com.pingolin.track.domain.avatars.PhotoCrop.Crop
import com.pingolin.track.domain.avatars.PhotoCrop.Rect
import com.pingolin.track.domain.avatars.PhotoCrop.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The crop screen's arithmetic: whatever is dragged or pinched, the frame stays on the photo, between 1x (its
 * shorter side fills the frame) and 4x. The same numbers as the web's.
 */
class PhotoCropTest {

    private val wide = Size(2048, 1536)
    private val tall = Size(1200, 2048)
    private val square = Size(900, 900)
    private val tiny = Size(1, 1)
    private val strip = Size(2048, 3)
    private val sizes = listOf(wide, tall, square, tiny, strip)
    private val frame = 280.0

    private fun close(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-6)

    private fun assertInside(size: Size, crop: Crop) {
        val r = PhotoCrop.rect(size, crop)
        assertTrue("$size $crop $r", r.side > 0 && r.x >= 0 && r.y >= 0 && r.x + r.side <= size.width + 1e-9 && r.y + r.side <= size.height + 1e-9)
    }

    /** The point of the photo under a point of the frame. */
    private fun under(size: Size, crop: Crop, x: Double, y: Double): Pair<Double, Double> {
        val r = PhotoCrop.rect(size, crop)
        return (r.x + x / frame * r.side) to (r.y + y / frame * r.side)
    }

    private fun assertSamePoint(expected: Pair<Double, Double>, actual: Pair<Double, Double>) {
        close(expected.first, actual.first)
        close(expected.second, actual.second)
    }

    @Test
    fun `a photo starts at 1x, centred - the largest square in the middle`() {
        assertEquals(Rect(256.0, 0.0, 1536.0), PhotoCrop.rect(wide, PhotoCrop.start(wide)))
        assertEquals(Rect(0.0, 424.0, 1200.0), PhotoCrop.rect(tall, PhotoCrop.start(tall)))
        assertEquals(Rect(0.0, 0.0, 900.0), PhotoCrop.rect(square, PhotoCrop.start(square)))
        assertEquals(Rect(0.0, 0.0, 1.0), PhotoCrop.rect(tiny, PhotoCrop.start(tiny)))
        assertEquals(Rect(1022.5, 0.0, 3.0), PhotoCrop.rect(strip, PhotoCrop.start(strip)))
    }

    @Test
    fun `a crop from anywhere is brought onto the photo, and between 1x and 4x`() {
        val far = listOf(-1e6, 0.0, 1e6, Double.NaN, Double.POSITIVE_INFINITY)
        for (size in sizes) for (zoom in listOf(-5.0, 0.0, 0.5, 1.0, 2.5, 4.0, 40.0, Double.POSITIVE_INFINITY, Double.NaN)) {
            for (cx in far + size.width / 2.0) for (cy in far + size.height / 2.0) {
                val crop = PhotoCrop.clamp(size, Crop(zoom, cx, cy))
                assertTrue(crop.zoom in PhotoCrop.MIN_ZOOM..PhotoCrop.MAX_ZOOM)
                assertInside(size, crop)
                assertEquals("already within them, it stays as it is", crop, PhotoCrop.clamp(size, crop))
            }
        }
    }

    @Test
    fun `1x covers the frame, and 4x shows a quarter of the shorter side`() {
        assertEquals(1.0 to 4.0, PhotoCrop.MIN_ZOOM to PhotoCrop.MAX_ZOOM)
        assertEquals(1536.0, PhotoCrop.rect(wide, PhotoCrop.start(wide).copy(zoom = 0.2)).side, 0.0)
        assertEquals(384.0, PhotoCrop.rect(wide, PhotoCrop.start(wide).copy(zoom = 9.0)).side, 0.0)
    }

    @Test
    fun `dragging moves the photo with the finger, by as much as the frame shows`() {
        // At 1x the 280 px frame shows 1536 of the photo's pixels.
        val crop = PhotoCrop.move(wide, PhotoCrop.start(wide), 10.0, 0.0, frame)
        close(1024 - 10 * 1536 / 280.0, crop.cx)
        close(768.0, crop.cy)
        // Zoomed in, the same drag is fewer of them.
        val near = PhotoCrop.move(wide, PhotoCrop.start(wide).copy(zoom = 4.0), 10.0, -20.0, frame)
        close(1024 - 10 * 384 / 280.0, near.cx)
        close(768 + 20 * 384 / 280.0, near.cy)
        // The same point of the photo stays under the finger.
        val from = Crop(2.0, 1000.0, 700.0)
        assertSamePoint(under(wide, from, 100.0, 120.0), under(wide, PhotoCrop.move(wide, from, 30.0, -25.0, frame), 130.0, 95.0))
    }

    @Test
    fun `dragging stops at the photo's edges, whole, and with no frame on screen moves nothing`() {
        assertEquals(Rect(0.0, 0.0, 1536.0), PhotoCrop.rect(wide, PhotoCrop.move(wide, PhotoCrop.start(wide), 1e5, 1e5, frame)))
        assertEquals(Rect(512.0, 0.0, 1536.0), PhotoCrop.rect(wide, PhotoCrop.move(wide, PhotoCrop.start(wide), -1e5, -1e5, frame)))
        for (size in sizes) for (zoom in listOf(1.0, 2.2, 4.0)) assertInside(size, PhotoCrop.move(size, Crop(zoom, 0.0, 0.0), -77.0, 991.0, frame))
        assertEquals(PhotoCrop.start(wide), PhotoCrop.move(wide, PhotoCrop.start(wide), 50.0, 50.0, 0.0))
        // Dragged far past an edge, it comes back with the next drag: nothing is owed first.
        val past = PhotoCrop.move(wide, PhotoCrop.start(wide), 1e5, 1e5, frame)
        assertEquals(Crop(1.0, 768.0, 768.0), past)
        close(10 * 1536 / 280.0, PhotoCrop.rect(wide, PhotoCrop.move(wide, past, -10.0, 0.0, frame)).x)
    }

    @Test
    fun `zooming is about the middle when no point is given, and keeps the point under the fingers, in and out`() {
        assertEquals(Crop(2.0, 1024.0, 768.0), PhotoCrop.zoom(wide, PhotoCrop.start(wide), 2.0, frame))
        var crop = Crop(1.5, 1100.0, 800.0)
        for (zoom in listOf(2.0, 3.5, 4.0, 2.5)) {
            val before = under(wide, crop, 210.0, 70.0)
            crop = PhotoCrop.zoom(wide, crop, zoom, frame, 210.0, 70.0)
            assertEquals(zoom, crop.zoom, 0.0)
            assertSamePoint(before, under(wide, crop, 210.0, 70.0))
        }
    }

    @Test
    fun `zooming out to 1x from a corner, the frame stays on the photo, and past a limit it stops there`() {
        var crop = PhotoCrop.zoom(wide, PhotoCrop.start(wide), 4.0, frame, 0.0, 0.0)
        assertInside(wide, crop)
        crop = PhotoCrop.zoom(wide, crop, 1.0, frame, 280.0, 280.0)
        assertInside(wide, crop)
        assertEquals(1.0, crop.zoom, 0.0)
        val from = Crop(3.0, 1024.0, 768.0)
        val after = PhotoCrop.zoom(wide, from, 99.0, frame, 60.0, 200.0)
        assertEquals(4.0, after.zoom, 0.0)
        assertSamePoint(under(wide, from, 60.0, 200.0), under(wide, after, 60.0, 200.0))
    }
}
