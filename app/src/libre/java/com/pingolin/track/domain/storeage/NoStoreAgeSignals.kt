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

import android.app.Activity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Libre: no store to ask. The build ships outside Google Play, so nothing is asked and
 * nothing is kept: no first-launch mark, no last ask.
 */
@Singleton
class NoStoreAgeSignals @Inject constructor() : StoreAgeSignals {
    override val asks: Boolean = false

    override suspend fun ask(activity: Activity): StoreAsk = StoreAsk.NotEligible
}
