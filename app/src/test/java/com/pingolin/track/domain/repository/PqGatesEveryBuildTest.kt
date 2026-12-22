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

package com.pingolin.track.domain.repository

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The post-quantum writers and the readiness report are on in every build.
 * These tests read the sources, because the unit tests only ever run
 * the DEV variant: a gate on the build's environment reads true here and false in the store build,
 * and no test of behaviour can tell. So the personal copy's writer or readiness bit 32 could
 * stay DEV-only, with the circle writers on, and nothing else would show it.
 */
class PqGatesEveryBuildTest {

    private val main = File("src/main/java/com/pingolin/track")

    private fun source(path: String) = File(main, path).readText()

    @Test
    fun `the circle writers, the personal copy's writer and the readiness report are on in every build`() {
        val on = "internal var pqSealWritersEnabled: () -> Boolean = { true }"
        for (path in listOf(
            "domain/repository/CircleRepository.kt",
            "domain/repository/LocationRepository.kt",
            "domain/repository/AuthRepository.kt",
        )) {
            assertTrue("$path: the writers' switch must default to on", source(path).contains(on))
        }
        assertTrue(
            "the readiness report must say what the writers' switch says",
            source("domain/repository/AuthRepository.kt")
                .contains("pqReadsToReport(cryptoManager.hasPqRoot(), pqSealWritersEnabled())"),
        )
    }

    @Test
    fun `nothing new depends on the build's environment without being looked at here`() {
        // The two known uses: which servers the build talks to, and the compact area files, which
        // DEV builds take on any network and other builds only on a metered one.
        val known = setOf("domain/repository/GeocodingRepository.kt", "util/SessionManager.kt")
        val found = main.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.readText().contains("BuildConfig.ENVIRONMENT") }
            .map { it.relativeTo(main).invariantSeparatorsPath }
            .toSet()
        assertEquals(
            "a gate on BuildConfig.ENVIRONMENT is off in the store build and invisible to these tests: " +
                "if this one is meant, add its file here",
            known,
            found,
        )
    }
}
