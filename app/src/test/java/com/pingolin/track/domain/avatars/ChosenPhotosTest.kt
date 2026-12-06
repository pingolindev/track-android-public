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

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.CRC32
import java.nio.ByteBuffer

/** A chosen photo: refused by its size before it is decoded, decoded reduced and upright. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ChosenPhotosTest {

    /** Serves [files] by name; [sizes] is what it says their size is, null for nothing said. */
    class Photos : ContentProvider() {
        val files = HashMap<String, File>()
        val sizes = HashMap<String, Long?>()
        var opened = 0
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(sizes[uri.lastPathSegment])) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opened++
            return ParcelFileDescriptor.open(files.getValue(uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri) = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val photos = ChosenPhotos(context)
    private lateinit var provider: Photos

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(Photos::class.java, "photos.test")
    }

    /** [bytes] as a photo the picker names, its provider saying [size] (null: nothing). */
    private fun chosen(bytes: ByteArray, size: Long? = bytes.size.toLong(), name: String = "p${provider.files.size}"): Uri {
        provider.files[name] = File.createTempFile("photo", null).apply { writeBytes(bytes); deleteOnExit() }
        provider.sizes[name] = size
        return Uri.parse("content://photos.test/$name")
    }

    private fun jpeg(width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(format, 80, out)
        return out.toByteArray()
    }

    private fun open(uri: Uri) = runBlocking { photos.open(uri) }
    private fun opened(uri: Uri): Pair<Int, Int> = (open(uri) as ChosenPhotos.Opened.Photo).bitmap.let { it.width to it.height }

    @Test
    fun `a photo opens, reduced to 2048 on its longer side while it decodes`() {
        assertEquals(640 to 480, opened(chosen(jpeg(640, 480))))
        assertEquals(2048 to 1536, opened(chosen(jpeg(4000, 3000))))
        assertEquals(1024 to 2048, opened(chosen(jpeg(1500, 3000))))
        assertEquals(800 to 600, opened(chosen(jpeg(800, 600, Bitmap.CompressFormat.PNG))))
    }

    @Test
    fun `a photo whose provider says no size opens, and is read no further than 50 MB`() {
        assertEquals(640 to 480, opened(chosen(jpeg(640, 480), size = null)))
        assertEquals(2048 to 1536, opened(chosen(jpeg(4000, 3000), size = 0)))
        val endless = object : InputStream() {
            var read = 0L
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { read += it }
        }
        assertNull(ChosenPhotos.readUpTo(endless, ChosenPhotos.MAX_FILE_BYTES))
        assertTrue("${endless.read}", endless.read <= ChosenPhotos.MAX_FILE_BYTES + 64 * 1024)
        assertEquals(3, ChosenPhotos.readUpTo(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)!!.size)
        assertNull(ChosenPhotos.readUpTo(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3))
    }

    @Test
    fun `over 50 MB is too large, before any of it is read`() {
        assertEquals(52_428_800L, ChosenPhotos.MAX_FILE_BYTES)
        assertSame(ChosenPhotos.Opened.TooLarge, open(chosen(jpeg(640, 480), size = ChosenPhotos.MAX_FILE_BYTES + 1)))
        assertEquals(0, provider.opened)
        assertEquals(640 to 480, opened(chosen(jpeg(640, 480), size = ChosenPhotos.MAX_FILE_BYTES)))
    }

    @Test
    fun `over 100 megapixels is refused by the header, before anything is decoded`() {
        assertTrue(ChosenPhotos.tooManyPixels(10_001, 10_000))
        assertTrue("no overflow", ChosenPhotos.tooManyPixels(65_535, 65_535))
        assertTrue(!ChosenPhotos.tooManyPixels(10_000, 10_000))
        // 65535 x 65535 in the frame header of an otherwise real file.
        val huge = jpeg(512, 512)
        val frame = (0 until huge.size - 1).first { huge[it] == 0xFF.toByte() && (huge[it + 1] == 0xC0.toByte() || huge[it + 1] == 0xC2.toByte()) }
        for (at in frame + 5..frame + 8) huge[at] = 0xFF.toByte()
        assertSame(ChosenPhotos.Opened.Unusable, open(chosen(huge)))
        assertNull(photos.decodeSampled { ByteArrayInputStream(huge) })
        // A real one, whole, that could be decoded reduced: refused all the same. Of exactly 100 it opens.
        val over = png(10_001, 10_000)
        assertSame(ChosenPhotos.Opened.Unusable, open(chosen(over)))
        assertNull(photos.decodeSampled { ByteArrayInputStream(over) })
        val most = png(10_000, 10_000)
        assertEquals(2048 to 2048, opened(chosen(most)))
        assertEquals(1250, photos.decodeSampled { ByteArrayInputStream(most) }!!.width)
    }

    /** A grey PNG of one bit a pixel: a file of a few KB that really is [width] by [height]. */
    private fun png(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val file = DataOutputStream(out)
        fun chunk(type: String, data: ByteArray) {
            val named = type.toByteArray() + data
            file.writeInt(data.size)
            file.write(named)
            file.writeInt(CRC32().apply { update(named) }.value.toInt())
        }
        file.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put(byteArrayOf(1, 0, 0, 0, 0)).array())
        val packed = ByteArrayOutputStream()
        DeflaterOutputStream(packed).use { rows -> ByteArray(1 + (width + 7) / 8).let { row -> repeat(height) { rows.write(row) } } }
        chunk("IDAT", packed.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun `what doesn't open can't be used`() {
        assertSame(ChosenPhotos.Opened.Unusable, open(chosen("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray())))
        assertSame(ChosenPhotos.Opened.Unusable, open(chosen("not a photo".toByteArray(), size = null)))
        assertSame(ChosenPhotos.Opened.Unusable, open(chosen(ByteArray(0), size = null)))
        assertSame("a provider that fails", ChosenPhotos.Opened.Unusable, open(Uri.parse("content://photos.test/none")))
        assertSame("no provider at all", ChosenPhotos.Opened.Unusable, open(Uri.parse("content://nobody.test/p")))
    }

    @Test
    fun `the sizes a photo is decoded to`() {
        assertNull(ChosenPhotos.reducedSize(2048, 2048))
        assertEquals(PhotoCrop.Size(2048, 1152), ChosenPhotos.reducedSize(4096, 2304))
        assertEquals(PhotoCrop.Size(1, 2048), ChosenPhotos.reducedSize(1, 100_000))
        assertEquals(listOf(1, 1, 2, 2, 4, 8), listOf(100, 2048, 2049, 4096, 8000, 16_000).map { ChosenPhotos.sampleSize(it, 50) })
    }

    /** Red, green, blue and white quarters, 60 x 40, saved with EXIF [orientation]. */
    private fun withOrientation(orientation: Int): ByteArray {
        val file = File.createTempFile("turned", ".jpg").apply { deleteOnExit() }
        val photo = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888)
        Canvas(photo).apply {
            drawColor(Color.WHITE)
            drawRect(0f, 0f, 30f, 20f, Paint().apply { color = Color.RED })
            drawRect(30f, 0f, 60f, 20f, Paint().apply { color = Color.GREEN })
            drawRect(0f, 20f, 30f, 40f, Paint().apply { color = Color.BLUE })
        }
        file.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file.readBytes()
    }

    /** [photo]'s quarters by their colour's first letter: the top two, then the bottom two. */
    private fun quarters(photo: Bitmap): String = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).joinToString("") { (x, y) ->
        val pixel = photo.getPixel(photo.width * x / 4, photo.height * y / 4)
        val (r, g, b) = listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)).map { it > 128 }
        if (r && g && b) "w" else if (r) "r" else if (g) "g" else "b"
    }

    /** Each orientation as it is seen: where the four quarters are, and how wide and high it is. */
    private val turned = mapOf(
        ExifInterface.ORIENTATION_NORMAL to ("rgbw" to (60 to 40)),
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL to ("grwb" to (60 to 40)),
        ExifInterface.ORIENTATION_ROTATE_180 to ("wbgr" to (60 to 40)),
        ExifInterface.ORIENTATION_FLIP_VERTICAL to ("bwrg" to (60 to 40)),
        ExifInterface.ORIENTATION_TRANSPOSE to ("rbgw" to (40 to 60)),
        ExifInterface.ORIENTATION_ROTATE_90 to ("brwg" to (40 to 60)),
        ExifInterface.ORIENTATION_TRANSVERSE to ("wgbr" to (40 to 60)),
        ExifInterface.ORIENTATION_ROTATE_270 to ("gwrb" to (40 to 60)),
    )

    @Test
    fun `a turned photo is upright - below Android 9, by its EXIF orientation`() {
        for ((orientation, expected) in turned) {
            val bytes = withOrientation(orientation)
            val photo = photos.decodeSampled { ByteArrayInputStream(bytes) }!!
            assertEquals("orientation $orientation", expected, quarters(photo) to (photo.width to photo.height))
        }
    }

    @Test
    fun `and from Android 9 on, by the decoder`() {
        for ((orientation, expected) in turned) {
            val photo = (open(chosen(withOrientation(orientation))) as ChosenPhotos.Opened.Photo).bitmap
            assertEquals("orientation $orientation", expected, quarters(photo) to (photo.width to photo.height))
        }
    }

    @Test
    fun `a photo is sampled below Android 9, never decoded whole`() {
        val bytes = jpeg(4100, 1000)
        val photo = photos.decodeSampled { ByteArrayInputStream(bytes) }!!
        assertTrue("${photo.width} x ${photo.height}", photo.width in 1000..ChosenPhotos.MAX_SIDE)
        assertNull(photos.decodeSampled { ByteArrayInputStream("not a photo".toByteArray()) })
        assertNull(photos.decodeSampled { null })
    }

    @Test
    fun `the picture is cut from what was chosen`() = runBlocking {
        val photo = (photos.open(chosen(jpeg(900, 700))) as ChosenPhotos.Opened.Photo).bitmap
        val size = PhotoCrop.Size(photo.width, photo.height)
        val cut = photos.cut(photo, PhotoCrop.rect(size, PhotoCrop.start(size)))!!
        assertEquals(JpegHeader.Size(512, 512), JpegHeader.size(cut))
        assertTrue(ReceivedPicture.mayDecode(cut))
    }
}
