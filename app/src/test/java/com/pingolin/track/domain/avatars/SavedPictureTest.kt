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
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** The picture that is saved: a 512 px JPEG of at most 96 KB with nothing in it but pixels. The real encoder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class SavedPictureTest {

    private fun jpegOf(width: Int, height: Int, quality: Int = 80): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    /** Each pixel its own colour: as hard to compress as a photo gets. */
    private fun noise(width: Int, height: Int): Bitmap {
        val random = java.util.Random(11)
        val pixels = IntArray(width * height) { Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun near(expected: Int, actual: Int, by: Int = 12) = assertTrue(
        "expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
        abs(Color.red(expected) - Color.red(actual)) <= by && abs(Color.green(expected) - Color.green(actual)) <= by &&
            abs(Color.blue(expected) - Color.blue(actual)) <= by,
    )

    @Test
    fun `the square the frame shows, 512 by 512, whatever the photo's size`() {
        // Red on the left half, blue on the right.
        fun halves(width: Int, height: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = Color.RED })
        }
        for ((width, height) in listOf(2048 to 1536, 700 to 1100, 512 to 512, 40 to 40, 1400 to 900)) {
            val size = PhotoCrop.Size(width, height)
            val photo = halves(width, height)
            val jpeg = SavedPicture.cut(photo, PhotoCrop.rect(size, PhotoCrop.start(size)))!!
            assertEquals(JpegHeader.Size(512, 512), JpegHeader.size(jpeg))
            val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            near(Color.RED, picture.getPixel(60, 256))
            near(Color.BLUE, picture.getPixel(452, 256))
            assertFalse("the photo itself is left as it was", photo.isRecycled)
        }
    }

    @Test
    fun `the part under the frame, not the rest`() {
        val photo = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.GREEN)
            Canvas(it).drawRect(400f, 0f, 800f, 400f, Paint().apply { color = Color.MAGENTA })
        }
        val jpeg = SavedPicture.cut(photo, PhotoCrop.Rect(400.0, 0.0, 400.0))!!
        val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        for ((x, y) in listOf(8 to 8, 504 to 8, 256 to 256, 8 to 504, 504 to 504)) near(Color.MAGENTA, picture.getPixel(x, y))
    }

    @Test
    fun `a large photo is averaged down, no pixel of it skipped`() {
        // Black and white lines one pixel wide: picked one in four they would be all black or all white.
        val lines = IntArray(2048 * 2048) { if ((it % 2048) % 2 == 0) Color.BLACK else Color.WHITE }
        val photo = Bitmap.createBitmap(lines, 2048, 2048, Bitmap.Config.ARGB_8888)
        val jpeg = SavedPicture.cut(photo, PhotoCrop.Rect(0.0, 0.0, 2048.0))!!
        val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        for (x in listOf(100, 257, 400)) near(Color.rgb(128, 128, 128), picture.getPixel(x, 256), by = 40)
    }

    @Test
    fun `what is see-through is white - a JPEG has no transparency`() {
        val photo = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        val jpeg = SavedPicture.cut(photo, PhotoCrop.Rect(0.0, 0.0, 600.0))!!
        near(Color.WHITE, BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size).getPixel(256, 256))
    }

    @Test
    fun `at most 96 KB, by a lower quality where it takes one`() {
        assertEquals(98_304, SavedPicture.MAX_BYTES)
        val jpeg = SavedPicture.cut(noise(512, 512), PhotoCrop.Rect(0.0, 0.0, 512.0))
        assertNotNull(jpeg)
        assertTrue("${jpeg!!.size}", jpeg.size <= SavedPicture.MAX_BYTES)
        assertEquals(JpegHeader.Size(512, 512), JpegHeader.size(jpeg))
    }

    @Test
    fun `nothing in it but pixels - no Exif, no profile, no comment`() {
        val jpeg = SavedPicture.cut(noise(600, 600), PhotoCrop.Rect(0.0, 0.0, 600.0))!!
        // Every segment up to the first scan.
        val markers = mutableListOf<Int>()
        var at = 2
        while (true) {
            val marker = jpeg[at + 1].toInt() and 0xFF
            markers += marker
            if (marker == 0xDA) break
            at += 2 + (((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF))
        }
        assertTrue(markers.toString(), markers.none { it in 0xE1..0xED || it == 0xEF || it == 0xFE })
    }

    @Test
    fun `the first quality that fits - stepped down from 85, and none when none fits`() {
        assertEquals(85, SavedPicture.QUALITIES.first())
        assertEquals(SavedPicture.QUALITIES.sortedDescending(), SavedPicture.QUALITIES)
        val fits = jpegOf(512, 512)
        // Too large still, once what isn't pixels is out of it.
        val over = ByteArray(SavedPicture.MAX_BYTES + fits.size).also { fits.copyInto(it) }
        val tried = mutableListOf<Int>()
        assertArrayEquals(JpegHeader.withoutMetadata(fits), SavedPicture.fit { q -> tried += q; if (q <= 60) fits else over })
        assertEquals(listOf(85, 80, 70, 60), tried)
        assertNull("none fits", SavedPicture.fit { over })
        assertNull("the encoder failed", SavedPicture.fit { null })
        assertNull("not a JPEG", SavedPicture.fit { byteArrayOf(1, 2, 3) })
        assertNull("not its size", SavedPicture.fit { jpegOf(511, 512) })
    }
}
