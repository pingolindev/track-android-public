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

package com.pingolin.track.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A crash log is written on the phone, once somebody asked for it, and nothing here can send one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CrashLogsStayOnThePhoneTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reporter = CrashReporter(context, context.getSharedPreferences("crash_test", Context.MODE_PRIVATE))

    @Test
    fun `nothing is written before it is turned on, and one log after`() {
        reporter.logException(IllegalStateException("before"))
        assertEquals(0, reporter.getCrashLogs().size)
        reporter.setEnabled(true)
        try {
            reporter.logException(IllegalStateException("the reason"), "a check")
            val log = reporter.readCrashLog(reporter.getCrashLogs().single().fileName)!!
            assertTrue(log.contains("the reason"))
            assertTrue(log.contains("NOT sent to any server"))
        } finally {
            reporter.setEnabled(false)
            reporter.deleteAllCrashLogs()
        }
    }

    @Test
    fun `the class that keeps them has no way to the network`() {
        val code = File("src/main/java/com/pingolin/track/util/CrashReporter.kt").readText()
        for (way in listOf("okhttp", "retrofit", "java.net", "URLConnection", "Socket")) assertFalse(way, code.contains(way, ignoreCase = true))
        val named = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.readText().contains("diagnostics/crash-report") }.map { it.name }.toList()
        assertEquals("the address reports once went to", emptyList<String>(), named)
    }
}
