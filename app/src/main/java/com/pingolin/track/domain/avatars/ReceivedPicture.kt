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

/** A picture somebody shared, opened here: what is decoded, and how small. Anything else shows their initials. */
internal object ReceivedPicture {

    /** The most a sealed picture may be, and so the most an opened one is. */
    const val MAX_BYTES = 131_072

    /** [MAX_BYTES] in base64: a longer ciphertext is refused before it is read. */
    const val MAX_BASE64 = (MAX_BYTES + 2) / 3 * 4

    const val MAX_SIDE = 1024

    /** Held no smaller than this where the picture has it, and under twice that: the largest round it is drawn in. */
    const val HELD_SIDE = 256

    /** Whether [bytes] may be decoded: a JPEG whose declared size is within the limits. */
    fun mayDecode(bytes: ByteArray): Boolean {
        if (bytes.size > MAX_BYTES) return false
        val size = JpegHeader.size(bytes) ?: return false
        return size.width <= MAX_SIDE && size.height <= MAX_SIDE
    }

    /** The power of two to decode a [width] by [height] picture reduced by. */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= HELD_SIDE) sample *= 2
        return sample
    }

    /** [bytes] as a small bitmap; null for anything that isn't a picture this app shows. */
    fun decode(bytes: ByteArray): Bitmap? {
        if (!mayDecode(bytes)) return null
        // The decoder's own word too: it is what decodes it.
        val read = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, read)
        if (read.outMimeType != "image/jpeg" || read.outWidth !in 1..MAX_SIDE || read.outHeight !in 1..MAX_SIDE) return null
        val reduced = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(read.outWidth, read.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, reduced)
    }
}
