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

package com.pingolin.track.testutil

import com.pingolin.track.domain.placealerts.PlaceMoves
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk

/** For tests that aren't about moving: the places are stored as given, and no crossing is of an old ring. */
fun quietPlaceMoves(): PlaceMoves = mockk {
    coEvery { store(any(), any(), any()) } coAnswers { thirdArg<suspend () -> Unit>().invoke() }
    coEvery { drop(any(), any<suspend () -> Any>()) } coAnswers { secondArg<suspend () -> Any>().invoke() }
    every { wasOfOldRing(any(), any(), any()) } returns false
}
