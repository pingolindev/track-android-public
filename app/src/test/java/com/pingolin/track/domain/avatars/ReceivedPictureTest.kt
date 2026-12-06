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
import android.graphics.Color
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

/** A picture somebody shared: what is decoded of it, and how small. A member can send anything. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ReceivedPictureTest {

    private fun encoded(width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(format, 85, out)
        return out.toByteArray()
    }

    @Test
    fun `a picture as this app saves it opens, held small`() {
        val held = ReceivedPicture.decode(encoded(512, 512))!!
        assertEquals(256 to 256, held.width to held.height)
        assertTrue(Color.red(held.getPixel(128, 128)) > 240)
    }

    @Test
    fun `at most 1024 each way and 131072 bytes, whole`() {
        assertEquals(1024 to 131_072, ReceivedPicture.MAX_SIDE to ReceivedPicture.MAX_BYTES)
        assertNotNull(ReceivedPicture.decode(encoded(1024, 1024)))
        assertNull(ReceivedPicture.decode(encoded(1025, 512)))
        assertNull(ReceivedPicture.decode(encoded(512, 1025)))
        // By the header read here, before the decoder's word is asked for.
        assertEquals(
            listOf(true, false, false),
            listOf(encoded(1024, 1024), encoded(1025, 512), encoded(512, 1025)).map(ReceivedPicture::mayDecode),
        )
        val fits = encoded(512, 512)
        assertTrue(ReceivedPicture.mayDecode(fits.copyOf(131_072)))
        assertFalse("bytes after the picture's end count too", ReceivedPicture.mayDecode(fits.copyOf(131_073)))
        // What a ciphertext of 131072 bytes is in base64, and no more.
        assertEquals(java.util.Base64.getEncoder().encodeToString(ByteArray(131_072)).length, ReceivedPicture.MAX_BASE64)
    }

    @Test
    fun `a small file that declares a huge picture is never decoded`() {
        // 65535 x 65535 in the frame header of an otherwise real file.
        val bomb = encoded(512, 512)
        val frame = (0 until bomb.size - 1).first { bomb[it] == 0xFF.toByte() && (bomb[it + 1] == 0xC0.toByte() || bomb[it + 1] == 0xC2.toByte()) }
        for (at in frame + 5..frame + 8) bomb[at] = 0xFF.toByte()
        assertEquals(JpegHeader.Size(65535, 65535), JpegHeader.size(bomb))
        assertNull(ReceivedPicture.decode(bomb))
    }

    @Test
    fun `no other kind of picture, and nothing that isn't one`() {
        assertNull(ReceivedPicture.decode(encoded(512, 512, Bitmap.CompressFormat.PNG)))
        assertNull(ReceivedPicture.decode(encoded(512, 512, Bitmap.CompressFormat.WEBP_LOSSY)))
        assertNull(ReceivedPicture.decode("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
        assertNull(ReceivedPicture.decode(ByteArray(0)))
        assertNull("only the start of one", ReceivedPicture.decode(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
    }

    @Test
    fun `held at 256 or more where it has them, and never over 512`() {
        for (side in listOf(1, 100, 255, 256, 400, 511, 512, 513, 700, 1000, 1023, 1024)) {
            val held = ReceivedPicture.decode(encoded(side, side))!!
            assertTrue("$side is held at ${held.width}", held.width <= 512 && held.width >= minOf(side, 256))
        }
        assertEquals(listOf(1, 1, 2, 2, 4), listOf(256, 511, 512, 1023, 1024).map { ReceivedPicture.sampleSize(it, 10) })
    }
}
