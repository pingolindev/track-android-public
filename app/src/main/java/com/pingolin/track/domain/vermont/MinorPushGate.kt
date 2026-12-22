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

package com.pingolin.track.domain.vermont

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * The one question every notification this app posts itself asks first: is it held
 * for a minor whose phone is in Vermont ([VermontStatus.holds])? Reached from any context of the app, as the
 * notifiers are objects or built outside Hilt. The ongoing sharing notification never asks: it is the signal that
 * the location is being shared.
 */
object MinorPushGate {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Deps {
        fun vermontStatus(): VermontStatus
    }

    /** Tests decide here instead of the app's graph. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var forTests: ((String) -> Boolean)? = null

    /** Whether a notification of [kind] is held now. False wherever the app's graph isn't there (a test's application). */
    fun holds(context: Context, kind: String): Boolean {
        forTests?.let { return it(kind) }
        return status(context)?.holds(kind) ?: false
    }

    /** The app's one [VermontStatus], or null where the app's graph isn't there. */
    fun status(context: Context): VermontStatus? = runCatching {
        EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).vermontStatus()
    }.getOrNull()
}
