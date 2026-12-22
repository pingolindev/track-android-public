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

import com.pingolin.track.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** The English test resolver reads strings.xml as Android does. */
class EnglishWordsTest {

    @Test
    fun `strings, escapes, arguments and plurals read as Android reads them`() {
        assertEquals("Battery saver", EnglishWords.get(R.string.settings_battery_saver))
        assertEquals("I'm safe", EnglishWords.get(R.string.check_in_im_safe))
        assertEquals(
            "1. Create a circle for your group\n2. Invite family or friends\n3. Share your locations",
            EnglishWords.get(R.string.circles_empty_steps),
        )
        assertEquals("1 day ago", EnglishWords.plural(R.plurals.notifications_days_ago, 1, 1))
        assertEquals("3 days ago", EnglishWords.plural(R.plurals.notifications_days_ago, 3, 3))
    }
}
