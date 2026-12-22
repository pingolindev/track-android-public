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

package com.pingolin.track.domain.storeage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * What the phone keeps of the store checks: the first-launch mark, the last ask, the younger-age
 * hold that names only its account, the change hold that names only the change, and whether the install id was kept:
 * nothing of an answer.
 */
class StoreAgeMarksTest {

    private val dir: File = Files.createTempDirectory("store-age-marks").toFile()
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val other = "bbbbbbbb-0000-4000-8000-000000000002"

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `the first-launch mark and the last ask live in files of their own`() {
        val marks = StoreAgeMarks { dir }
        assertFalse(marks.launchedBefore())
        assertNull(marks.lastAskAtMs())
        marks.markLaunched()
        marks.setLastAskAtMs(1234L)
        assertTrue(marks.launchedBefore())
        assertEquals(1234L, marks.lastAskAtMs())
        assertEquals(setOf(StoreAgeMarks.LAUNCHED, StoreAgeMarks.LAST_ASK), dir.list()!!.toSet())
        // A fresh read (another process) sees the same.
        val again = StoreAgeMarks { dir }
        assertTrue(again.launchedBefore())
        assertEquals(1234L, again.lastAskAtMs())
        again.forgetLastAsk()
        assertNull(again.lastAskAtMs())
    }

    @Test
    fun `a last ask that doesn't read is none`() {
        File(dir, StoreAgeMarks.LAST_ASK).writeText("soon")
        assertNull(StoreAgeMarks { dir }.lastAskAtMs())
    }

    @Test
    fun `a younger hold names its account alone, never the store's group`() {
        val marks = StoreAgeMarks { dir }
        marks.holdYounger(me)
        assertEquals("1\t$me\tyounger", File(dir, StoreAgeMarks.HOLD).readText())
        assertEquals(me, StoreAgeMarks { dir }.youngerHold())
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.YOUNGER), marks.holdFor(me.uppercase()))
        assertNull("another account isn't held by it", marks.holdFor(other))
        assertNull("nobody signed in", marks.holdFor(null))
        marks.releaseYounger()
        assertNull(marks.youngerHold())
        assertFalse(File(dir, StoreAgeMarks.HOLD).exists())
        assertNull(StoreAgeMarks { dir }.holdFor(me))
    }

    @Test
    fun `a change hold names the change alone and holds whoever is signed in`() {
        val marks = StoreAgeMarks { dir }
        marks.holdChange("privacy-1.1")
        assertEquals("1\tprivacy-1.1", File(dir, StoreAgeMarks.CHANGE_HOLD).readText())
        assertEquals("privacy-1.1", StoreAgeMarks { dir }.changeHold())
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), marks.holdFor(me))
        assertEquals(StoreAgeMarks.Hold(other, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), marks.holdFor(other))
        assertNull("nobody signed in: nothing to hold", marks.holdFor(null))
        marks.releaseChange()
        assertNull(marks.holdFor(me))
        assertFalse(File(dir, StoreAgeMarks.CHANGE_HOLD).exists())
    }

    @Test
    fun `the two holds are kept apart, the younger-age screen first`() {
        val marks = StoreAgeMarks { dir }
        marks.holdChange("privacy-1.1")
        marks.holdYounger(me)
        assertEquals(StoreAgeMarks.Hold.Kind.YOUNGER, marks.holdFor(me)?.kind)
        assertEquals("another account meets the change", StoreAgeMarks.Hold.Kind.CHANGE, marks.holdFor(other)?.kind)
        // The account changed or signed out: the change still holds.
        marks.releaseYounger()
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), StoreAgeMarks { dir }.holdFor(me))
        marks.holdYounger(me)
        marks.releaseChange()
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.YOUNGER), StoreAgeMarks { dir }.holdFor(me))
    }

    @Test
    fun `a change an earlier dev build kept in the younger-age file moves to its own`() {
        File(dir, StoreAgeMarks.HOLD).writeText("1\t$me\tchange\tprivacy-1.1")
        val marks = StoreAgeMarks { dir }
        assertEquals("privacy-1.1", marks.changeHold())
        assertNull(marks.youngerHold())
        assertFalse(File(dir, StoreAgeMarks.HOLD).exists())
        assertEquals("1\tprivacy-1.1", File(dir, StoreAgeMarks.CHANGE_HOLD).readText())
    }

    @Test
    fun `a hold that doesn't read holds nothing`() {
        for (line in listOf("", "2\t$me\tyounger", "1\tnot-an-id\tyounger", "1\t$me\tolder", "1\t$me\tyounger\t13_15",
            "1\t$me\tchange", "1\t$me\tchange\t ", "1\t$me")) {
            assertNull(line, StoreAgeMarks.decode(line))
        }
        for (line in listOf("", "1", "1\t ", "2\tprivacy-1.1", "1\tprivacy-1.1\textra")) {
            assertNull(line, StoreAgeMarks.decodeChange(line))
        }
        assertEquals("privacy-1.1", StoreAgeMarks.decodeChange("1\tprivacy-1.1\n"))
    }

    @Test
    fun `whether the install id was kept is kept per account, never the id`() {
        val marks = StoreAgeMarks { dir }
        assertNull(marks.installSent(me))
        marks.setInstallSent(me, StoreAgeMarks.InstallSent.TRIED)
        assertEquals(StoreAgeMarks.InstallSent.TRIED, marks.installSent(me.uppercase()))
        assertNull("another account's is none", marks.installSent(other))
        marks.setInstallSent(me, StoreAgeMarks.InstallSent.KEPT)
        assertEquals("$me\tkept", File(dir, StoreAgeMarks.INSTALL).readText())
        assertEquals(StoreAgeMarks.InstallSent.KEPT, StoreAgeMarks { dir }.installSent(me))
        marks.clearInstallSent()
        assertNull(marks.installSent(me))
    }
}
