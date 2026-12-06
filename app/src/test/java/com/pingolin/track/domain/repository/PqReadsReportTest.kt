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

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a session reports (post-quantum readiness, bit 32 for signature pairs included). */
class PqReadsReportTest {

    @Test
    fun `with the root a build that writes seals reports 1, 4, 8 and 32`() {
        assertEquals(1 or 4 or 8 or 32, AuthRepository.pqReadsToReport(holdsRoot = true, writersOn = true))
    }

    @Test
    fun `a build that writes no seals leaves 32 out`() {
        assertEquals(13, AuthRepository.pqReadsToReport(holdsRoot = true, writersOn = false))
    }

    @Test
    fun `without the root nothing is reported`() {
        assertEquals(0, AuthRepository.pqReadsToReport(holdsRoot = false, writersOn = true))
        assertEquals(0, AuthRepository.pqReadsToReport(holdsRoot = false, writersOn = false))
    }
}
