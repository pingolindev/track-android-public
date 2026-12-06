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
 * What this app reads in a JPEG before anything decodes it. A picture a member shares can hold anything,
 * so its frame header is read here first, and nothing is decoded on the sender's word alone.
 */
internal object JpegHeader {

    data class Size(val width: Int, val height: Int)

    /** Whether [bytes] start as a JPEG does. */
    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 && bytes.u8(0) == 0xFF && bytes.u8(1) == 0xD8 && bytes.u8(2) == 0xFF

    /**
     * The size a JPEG declares, or null for bytes that aren't one or don't hold together. Null too where two
     * decoders could read two sizes: a second frame header, a height left to a later marker (DNL, or 0), a
     * hierarchical file.
     */
    fun size(bytes: ByteArray): Size? {
        var found: Size? = null
        val whole = segments(bytes) { marker, at, length ->
            if (!isFrame(marker)) return@segments true
            val components = if (length >= 8) bytes.u8(at + 7) else 0
            if (found != null || components < 1 || length != 8 + 3 * components) return@segments false
            val size = Size(width = bytes.u16(at + 5), height = bytes.u16(at + 3))
            if (size.width == 0 || size.height == 0) return@segments false
            found = size
            true
        }
        return found.takeIf { whole }
    }

    /**
     * [bytes] without what a JPEG says about itself: every APP segment but JFIF (0) and Adobe (14), which
     * say how to read the pixels, and every comment. Null for bytes that don't hold together.
     */
    fun withoutMetadata(bytes: ByteArray): ByteArray? {
        val drop = mutableListOf<IntRange>()
        val whole = segments(bytes) { marker, at, length ->
            // The marker's two bytes come before its length.
            if (marker in 0xE1..0xED || marker == 0xEF || marker == COMMENT) drop += at - 2 until at + length
            true
        }
        if (!whole) return null
        if (drop.isEmpty()) return bytes
        val kept = java.io.ByteArrayOutputStream(bytes.size)
        var from = 0
        for (range in drop) {
            kept.write(bytes, from, range.first - from)
            from = range.last + 1
        }
        kept.write(bytes, from, bytes.size - from)
        return kept.toByteArray()
    }

    /**
     * Walk [bytes]' segments: [each] gets a marker, where its length field starts, and that length; false
     * ends the walk. Whether the bytes hold together, a frame before any scan, and no [each] said false.
     */
    private fun segments(bytes: ByteArray, each: (marker: Int, at: Int, length: Int) -> Boolean): Boolean {
        if (!isJpeg(bytes)) return false
        var framed = false
        var at = 2
        while (at < bytes.size) {
            if (bytes.u8(at) != 0xFF) return false
            while (at < bytes.size && bytes.u8(at) == 0xFF) at++
            if (at >= bytes.size) return framed
            val marker = bytes.u8(at++)
            if (marker == END) return framed
            // Markers that stand alone, with no length after them: TEM and the restarts.
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            // FF 00 outside a scan, a second start, a height set later (DNL), a hierarchy (DHP).
            if (marker == 0x00 || marker == 0xD8 || marker == 0xDC || marker == 0xDE) return false
            val length = if (at + 1 < bytes.size) bytes.u16(at) else 0
            if (length < 2 || at + length > bytes.size) return false
            if (!each(marker, at, length)) return false
            if (isFrame(marker)) framed = true
            at += length
            if (marker == SCAN) {
                if (!framed) return false
                at = afterScan(bytes, at)
            }
        }
        return framed
    }

    /** The next marker in a scan's data: past stuffed bytes (FF 00), restarts and fill bytes. */
    private fun afterScan(bytes: ByteArray, from: Int): Int {
        var at = from
        while (at < bytes.size) {
            if (bytes.u8(at) != 0xFF) {
                at++
                continue
            }
            val next = if (at + 1 < bytes.size) bytes.u8(at + 1) else return bytes.size
            when {
                next == 0x00 || next in 0xD0..0xD7 -> at += 2
                next == 0xFF -> at++
                else -> return at
            }
        }
        return at
    }

    /** Start of frame, any kind: C0 to CF but DHT (C4), JPG (C8) and DAC (CC). */
    private fun isFrame(marker: Int): Boolean =
        marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC

    private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

    private fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

    private const val END = 0xD9
    private const val SCAN = 0xDA
    private const val COMMENT = 0xFE
}
