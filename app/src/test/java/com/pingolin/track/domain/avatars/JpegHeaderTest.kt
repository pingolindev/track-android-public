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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The size a JPEG declares, read before anything decodes it. A member can send any bytes as their picture
 * (they are sealed, so the server never saw them): what isn't a small JPEG shows initials, and what two
 * decoders could read as two sizes is refused.
 */
class JpegHeaderTest {

    private fun file(base64: String): ByteArray = java.util.Base64.getDecoder().decode(base64)

    // Real files, 24 x 16 unless the name says otherwise.

    private val baseline = file(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAA0JCgsKCA0LCgsODg0PEyAVExISEyccHhcgLikxMC4pLSwzOko+MzZGNywtQFdBRkxOUlNSMj5aYVpQYEpRUk//2wBDAQ4ODhMREyYVFSZPNS01T09PT0" +
        "9PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT0//wAARCAAQABgDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUF" +
        "BAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmq" +
        "KjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAEC" +
        "AxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqK" +
        "mqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDkLfS+ny1qW+l9PlrobfS+ny1qW+l9PlqadY48Fmm2pz1vpfT5aK7WDTQoywwBRW8sbSp6" +
        "Tml6tI+oo5m3HQ//2Q==",
    )

    private val grey17x9 = file(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAA0JCgsKCA0LCgsODg0PEyAVExISEyccHhcgLikxMC4pLSwzOko+MzZGNywtQFdBRkxOUlNSMj5aYVpQYEpRUk//wAALCAAJABEBAREA/8QAHwAAAQUBAQ" +
        "EBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVW" +
        "V1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/AHW3huy0u1+1ah" +
        "JFbwr/ABOcZOCcAdScA8Dk0xvECpKItB05ZFVuZ7lThhz91QQcdCCSD1GKi+2+K/8AoIf+S0X/AMTWX4v/AOR71D/tl/6KStjRf4a6Sv/Z",
    )

    /** Many scans, restart markers and a comment. */
    private val progressive = file(
        "/9j/4AAQSkZJRgABAQAAAQABAAD//gAEaGn/2wBDAA0JCgsKCA0LCgsODg0PEyAVExISEyccHhcgLikxMC4pLSwzOko+MzZGNywtQFdBRkxOUlNSMj5aYVpQYEpRUk//2wBDAQ4ODhMREyYVFSZPNS" +
        "01T09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT0//wgARCAAQABgDASIAAhEBAxEB/8QAFwAAAwEAAAAAAAAAAAAAAAAAAAQFA//EABcBAAMBAAAAAAAAAAAA" +
        "AAAAAAECAwT/3QAEAAH/2gAMAwEAAhADEAAAAY7VFoR//9DMtjbv/8QAFxAAAwEAAAAAAAAAAAAAAAAAAAIDAf/aAAgBAQABBQJZH//QWR//0Vkf/9JZH//TWR//1Mmf/8QAGBEAAgMAAAAAAAAAAA" +
        "AAAAAAAAQCAyH/2gAIAQMBAT8BpaP/0IM4f//EABgRAAMBAQAAAAAAAAAAAAAAAAABAgMx/9oACAECAQE/AZs//9B7TPWf/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQAGPwJ//9B//9F//9J/" +
        "/9N//9R//8QAFxABAQEBAAAAAAAAAAAAAAAAAGERMf/aAAgBAQABPyGD/9CD/9GD/9KD/9OD/9TPr//aAAwDAQACAAMAAAAQw//Qy//EABcRAAMBAAAAAAAAAAAAAAAAAAABITH/2gAIAQMBAT8Qyp" +
        "//0GuD/8QAFxEBAQEBAAAAAAAAAAAAAAAAAQAhcf/aAAgBAgEBPxCP/9DGM6hf/8QAFxAAAwEAAAAAAAAAAAAAAAAAAAExEf/aAAgBAQABPxCA/9CA/9GA/9KA/9OA/9RSamJH/9k=",
    )

    /** An orientation and a description in its Exif block. */
    private val withExif = file(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/4QBCRXhpZgAATU0AKgAAAAgAAgEOAAIAAAATAAAAJgESAAMAAAABAAYAAAAAAAB3aGVyZSBpdCB3YXMgdGFrZW4AAP/bAEMADQkKCwoIDQsKCw4ODQ8TIBUTEh" +
        "ITJxweFyAuKTEwLiktLDM6Sj4zNkY3LC1AV0FGTE5SU1IyPlphWlBgSlFST//bAEMBDg4OExETJhUVJk81LTVPT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09P" +
        "T//AABEIABAAGAMBIgACEQEDEQH/xAAfAAABBQEBAQEBAQAAAAAAAAAAAQIDBAUGBwgJCgv/xAC1EAACAQMDAgQDBQUEBAAAAX0BAgMABBEFEiExQQYTUWEHInEUMoGRoQgjQrHBFVLR8CQzYnKCCQ" +
        "oWFxgZGiUmJygpKjQ1Njc4OTpDREVGR0hJSlNUVVZXWFlaY2RlZmdoaWpzdHV2d3h5eoOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4eLj5OXm5+jp" +
        "6vHy8/T19vf4+fr/xAAfAQADAQEBAQEBAQEBAAAAAAAAAQIDBAUGBwgJCgv/xAC1EQACAQIEBAMEBwUEBAABAncAAQIDEQQFITEGEkFRB2FxEyIygQgUQpGhscEJIzNS8BVictEKFiQ04SXxFxgZGi" +
        "YnKCkqNTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqCg4SFhoeIiYqSk5SVlpeYmZqio6Slpqeoqaqys7S1tre4ubrCw8TFxsfIycrS09TV1tfY2dri4+Tl5ufo6ery8/T19vf4" +
        "+fr/2gAMAwEAAhEDEQA/AOQt9L6fLWpb6X0+Wuht9L6fLWpb6X0+Wpp1jjwWabanPW+l9PlortYNNCjLDAFFbyxtKnpOaXq0j6ijmbcdD//Z",
    )

    // Bytes put together here, so each part can be wrong on its own.
    private fun bytes(vararg parts: List<Int>): ByteArray = parts.flatMap { it }.map { it.toByte() }.toByteArray()
    private val start = listOf(0xFF, 0xD8)
    private val end = listOf(0xFF, 0xD9)
    private fun segment(marker: Int, body: List<Int>) =
        listOf(0xFF, marker, (body.size + 2) shr 8, (body.size + 2) and 0xFF) + body
    private fun frame(width: Int, height: Int, marker: Int = 0xC0, components: Int = 3) = segment(
        marker,
        listOf(8, height shr 8, height and 0xFF, width shr 8, width and 0xFF, components) +
            (1..components).flatMap { listOf(it, 0x11, 0) },
    )
    private val app0 = segment(0xE0, listOf(0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
    private val tables = segment(0xC4, listOf(0) + List(16) { 0 })
    /** A scan whose data holds stuffed bytes, restarts and fill bytes. */
    private val scan = segment(0xDA, listOf(3, 1, 0, 2, 0, 3, 0, 0, 63, 0)) +
        listOf(0x12, 0xFF, 0x00, 0xC0, 0x08, 0xFF, 0xD0, 0x34, 0xFF, 0xFF, 0xD7, 0x56)
    private fun jpeg(vararg parts: List<Int>) = bytes(start, *parts)
    private fun whole(width: Int, height: Int) = jpeg(app0, frame(width, height), tables, scan, end)

    private fun size(bytes: ByteArray) = JpegHeader.size(bytes)?.let { it.width to it.height }

    @Test
    fun `real files - baseline, grey, progressive with restarts and a comment, with Exif`() {
        assertEquals(24 to 16, size(baseline))
        assertEquals(17 to 9, size(grey17x9))
        assertEquals(24 to 16, size(progressive))
        assertEquals(24 to 16, size(withExif))
    }

    @Test
    fun `every kind of frame header, and none of the three markers among them that are none`() {
        for (marker in listOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)) {
            assertEquals(marker.toString(16), 300 to 200, size(jpeg(frame(300, 200, marker), scan, end)))
        }
        for (marker in listOf(0xC4, 0xC8, 0xCC)) {
            assertNull(marker.toString(16), size(jpeg(frame(300, 200, marker), end)))
            assertEquals(marker.toString(16), 300 to 200, size(jpeg(frame(9999, 9999, marker), frame(300, 200), scan, end)))
        }
    }

    @Test
    fun `width and height are 16 bits, and not swapped`() {
        assertEquals(1 to 65535, size(whole(1, 65535)))
        assertEquals(0x0102 to 0x0304, size(whole(0x0102, 0x0304)))
    }

    @Test
    fun `fill bytes before a marker, bytes after the end, and a stuffed header in a scan's data change nothing`() {
        assertEquals(30 to 20, size(jpeg(listOf(0xFF, 0xFF, 0xFF), frame(30, 20), scan, end)))
        assertEquals(30 to 20, size(jpeg(frame(30, 20), scan, end, frame(9999, 9999), listOf(1, 2, 3))))
        assertEquals(30 to 20, size(jpeg(frame(30, 20), scan + listOf(0xFF, 0x00) + frame(9999, 9999).drop(1), end)))
    }

    @Test
    fun `two sizes to choose from are none - a second frame header, a height set later, a hierarchy, a second start`() {
        assertNull(size(jpeg(frame(30, 20), frame(30, 20), scan, end)))
        assertNull("after a scan", size(jpeg(frame(30, 20), scan, frame(9999, 9999), scan, end)))
        assertNull("DNL", size(jpeg(frame(30, 20), scan, segment(0xDC, listOf(0x27, 0x0F)), end)))
        assertNull("DHP", size(jpeg(segment(0xDE, frame(9999, 9999).drop(4)), frame(30, 20), scan, end)))
        assertNull("a second start", size(jpeg(frame(30, 20), start, frame(9999, 9999), scan, end)))
    }

    @Test
    fun `no size at all - no frame header, a scan before any, or one of nothing`() {
        assertNull(size(jpeg(app0, end)))
        assertNull(size(jpeg(app0, scan, end)))
        assertNull(size(whole(0, 20)))
        assertNull("a height left to a later marker", size(whole(30, 0)))
    }

    @Test
    fun `what isn't a JPEG, or doesn't hold together`() {
        for (bad in listOf(emptyList(), listOf(0xFF), start, listOf(0xFF, 0xD8, 0x00), listOf(0x89, 0x50, 0x4E, 0x47))) {
            assertNull(bad.toString(), size(bytes(bad)))
        }
        assertNull("no marker where one must be", size(jpeg(listOf(0x00, 0x01), frame(30, 20))))
        assertNull("data outside a scan", size(jpeg(listOf(0xFF, 0x00), frame(30, 20))))
        assertNull("a length under 2", size(jpeg(listOf(0xFF, 0xE0, 0x00, 0x01), frame(30, 20))))
        assertNull("a segment past the end", size(jpeg(listOf(0xFF, 0xE0, 0xFF, 0xFF), frame(30, 20))))
        assertNull("after the size too", size(jpeg(frame(30, 20), listOf(0xFF, 0xE0, 0xFF, 0xFF))))
        assertNull("a short frame header", size(jpeg(listOf(0xFF, 0xC0, 0x00, 0x07, 8, 0, 20, 0, 30))))
        assertNull("no components", size(jpeg(frame(30, 20, components = 0), scan, end)))
        val wrong = frame(30, 20).toMutableList().also { it[9] = 4 }
        assertNull("as many components as its length holds", size(jpeg(wrong, scan, end)))
    }

    @Test
    fun `cut anywhere it answers, the size once it was read or nothing, and never throws or hangs`() {
        for (file in listOf(baseline, progressive, whole(30, 20))) {
            val at = size(file)
            assertNotNull(at)
            for (length in 0..file.size) size(file.copyOf(length))?.let { assertEquals(at, it) }
        }
    }

    @Test
    fun `a JPEG by its first three bytes and nothing else`() {
        assertTrue(JpegHeader.isJpeg(bytes(listOf(0xFF, 0xD8, 0xFF))))
        assertFalse(JpegHeader.isJpeg(bytes(listOf(0xFF, 0xD8))))
        assertFalse(JpegHeader.isJpeg(bytes(listOf(0xFF, 0xD8, 0xFE, 0xFF))))
    }

    private fun contains(bytes: ByteArray, text: String) = String(bytes, Charsets.ISO_8859_1).contains(text)

    @Test
    fun `without metadata - Exif, colour profiles and comments go, and the picture is the same`() {
        assertTrue("the file has some", contains(withExif, "Exif") && contains(withExif, "where it was taken"))
        val bare = JpegHeader.withoutMetadata(withExif)!!
        assertFalse(contains(bare, "Exif"))
        assertFalse(contains(bare, "where it was taken"))
        assertEquals(24 to 16, size(bare))

        assertTrue(contains(progressive, "hi"))
        val uncommented = JpegHeader.withoutMetadata(progressive)!!
        assertEquals("the comment and its four bytes of marker and length", progressive.size - 6, uncommented.size)
        assertEquals(24 to 16, size(uncommented))

        val full = jpeg(
            app0, segment(0xE1, List(20) { 1 }), segment(0xE2, List(300) { 2 }), frame(30, 20), segment(0xFE, listOf(7, 7)), tables, scan,
            segment(0xED, listOf(5)), segment(0xEF, listOf(6)), scan, end,
        )
        assertArrayEquals(jpeg(app0, frame(30, 20), tables, scan, scan, end), JpegHeader.withoutMetadata(full))
    }

    @Test
    fun `without metadata - what says how to read the pixels stays, and a file with none is the same bytes`() {
        val adobe = jpeg(app0, segment(0xEE, listOf(0x41, 0x64, 0x6F, 0x62, 0x65)), frame(30, 20), scan, end)
        assertArrayEquals(adobe, JpegHeader.withoutMetadata(adobe))
        assertArrayEquals(baseline, JpegHeader.withoutMetadata(baseline))
        assertNull("what doesn't hold together is nothing to save", JpegHeader.withoutMetadata(bytes(start)))
        assertNull(JpegHeader.withoutMetadata(jpeg(app0, end)))
    }
}
