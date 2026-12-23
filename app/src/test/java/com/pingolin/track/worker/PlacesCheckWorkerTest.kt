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

package com.pingolin.track.worker

import androidx.work.ListenableWorker
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.domain.repository.BoundaryRepository
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The silent `places_check` wake reads the places again through the tracking service's reload, once, and asks for no retry. */
class PlacesCheckWorkerTest {

    private val session = mockk<SessionManager>(relaxed = true)
    private val boundaries = mockk<BoundaryRepository>()
    private val circles = mockk<CircleDao> { coEvery { getAll() } returns listOf(CircleEntity("c-1", "Family", null, 0, 0)) }

    private fun worker() = PlacesCheckWorker(mockk(relaxed = true), mockk(relaxed = true), session, boundaries, circles)

    @Test
    fun `it reloads the places, whether that works or not`() = runTest {
        every { session.isLoggedIn() } returns true
        for (outcome in listOf(Result.success(1), Result.failure(java.io.IOException("offline")))) {
            coEvery { boundaries.loadBoundariesForAllCircles(any()) } returns outcome
            assertEquals(ListenableWorker.Result.success(), worker().doWork())
        }
        coVerify(exactly = 2) { boundaries.loadBoundariesForAllCircles(listOf("c-1")) }
    }

    @Test
    fun `signed out, it does nothing`() = runTest {
        every { session.isLoggedIn() } returns false
        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        coVerify(exactly = 0) { boundaries.loadBoundariesForAllCircles(any()) }
    }
}
