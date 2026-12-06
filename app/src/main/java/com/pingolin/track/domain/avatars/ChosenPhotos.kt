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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import javax.inject.Inject

/**
 * A photo somebody chose, opened on this phone: refused by its size before it is decoded, decoded reduced
 * and upright, and cut to the picture that is saved. Nothing of the file but its pixels goes on, and nothing
 * is written to the phone.
 */
class ChosenPhotos @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    sealed interface Opened {
        class Photo(val bitmap: Bitmap) : Opened

        /** Over [MAX_FILE_BYTES]. */
        data object TooLarge : Opened

        /** Not a picture, one this phone doesn't open, or one of over [MAX_PIXELS]. */
        data object Unusable : Opened
    }

    /** The photo at [uri], its longer side at most [MAX_SIDE]. */
    suspend fun open(uri: Uri): Opened = withContext(Dispatchers.IO) {
        try {
            val reported = reportedSize(uri)
            when {
                reported == null -> {
                    // No size from the provider: read it, up to the most there may be.
                    val input = context.contentResolver.openInputStream(uri) ?: return@withContext Opened.Unusable
                    val bytes = input.use { readUpTo(it, MAX_FILE_BYTES) } ?: return@withContext Opened.TooLarge
                    opened(decode(bytes))
                }
                reported > MAX_FILE_BYTES -> Opened.TooLarge
                else -> opened(decode(uri))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "A chosen photo didn't open: ${e.javaClass.simpleName}")
            Opened.Unusable
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "A chosen photo is too much for this phone")
            Opened.Unusable
        }
    }

    /** The square [rect] of [photo] as the JPEG that is saved; null when it can't be made. */
    suspend fun cut(photo: Bitmap, rect: PhotoCrop.Rect): ByteArray? = withContext(Dispatchers.Default) {
        try {
            SavedPicture.cut(photo, rect)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The picture couldn't be made: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "The picture is too much for this phone")
            null
        }
    }

    private fun opened(photo: Bitmap?): Opened = if (photo == null) Opened.Unusable else Opened.Photo(photo)

    /** The file's size as its provider has it, or null. */
    private fun reportedSize(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { row ->
            val column = row.getColumnIndex(OpenableColumns.SIZE)
            if (column >= 0 && row.moveToFirst() && !row.isNull(column)) row.getLong(column) else null
        }
    }.getOrNull()?.takeIf { it > 0 }

    private fun decode(uri: Uri): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeReduced(ImageDecoder.createSource(context.contentResolver, uri))
        } else {
            decodeSampled { context.contentResolver.openInputStream(uri) }
        }

    private fun decode(bytes: ByteArray): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeReduced(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        } else {
            decodeSampled { ByteArrayInputStream(bytes) }
        }

    /** Upright (the decoder turns it) and reduced while it decodes; the first frame of an animation. */
    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeReduced(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = info.size
            // Before anything of it is decoded.
            if (tooManyPixels(size.width, size.height)) throw IllegalArgumentException("over $MAX_PIXELS pixels")
            // Drawn on a canvas of ours, which takes no hardware bitmap.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            reducedSize(size.width, size.height)?.let { decoder.setTargetSize(it.width, it.height) }
        }

    /** The same below Android 9: sampled while it decodes, then turned as its EXIF orientation says. */
    internal fun decodeSampled(open: () -> InputStream?): Bitmap? {
        val read = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, read) }
        if (read.outWidth <= 0 || read.outHeight <= 0 || tooManyPixels(read.outWidth, read.outHeight)) return null
        val reduced = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(read.outWidth, read.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, reduced) } ?: return null
        val orientation = runCatching {
            open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull()
        return upright(decoded, orientation ?: ExifInterface.ORIENTATION_NORMAL)
    }

    companion object {
        private const val TAG = "ChosenPhotos"

        /** The largest file taken. */
        const val MAX_FILE_BYTES = 50L * 1024 * 1024

        /** The most pixels a photo may have. */
        const val MAX_PIXELS = 100_000_000L

        /** A photo with a longer side than this is decoded reduced to it. */
        const val MAX_SIDE = 2048

        internal fun tooManyPixels(width: Int, height: Int): Boolean = width.toLong() * height > MAX_PIXELS

        /** What a [width] by [height] photo is decoded to; null when it is decoded as it is. */
        internal fun reducedSize(width: Int, height: Int): PhotoCrop.Size? {
            val longer = maxOf(width, height)
            if (longer <= MAX_SIDE) return null
            fun reduced(side: Int) = Math.round(side.toDouble() * MAX_SIDE / longer).toInt().coerceAtLeast(1)
            return PhotoCrop.Size(reduced(width), reduced(height))
        }

        /** The power of two that brings the longer side to at most [MAX_SIDE]. */
        internal fun sampleSize(width: Int, height: Int): Int {
            var sample = 1
            while (maxOf(width, height) / sample > MAX_SIDE) sample *= 2
            return sample
        }

        /** All of [input], or null when it is more than [limit] bytes. */
        @Throws(IOException::class)
        internal fun readUpTo(input: InputStream, limit: Long): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return out.toByteArray()
                total += read
                if (total > limit) return null
                out.write(buffer, 0, read)
            }
        }

        /** [photo] turned and mirrored as its EXIF [orientation] says. */
        internal fun upright(photo: Bitmap, orientation: Int): Bitmap {
            val turn = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> turn.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { turn.setRotate(90f); turn.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> turn.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { turn.setRotate(-90f); turn.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> turn.setRotate(-90f)
                else -> return photo
            }
            return Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, turn, true).also { if (it !== photo) photo.recycle() }
        }
    }
}
