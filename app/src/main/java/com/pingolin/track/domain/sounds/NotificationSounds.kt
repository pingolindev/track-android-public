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

package com.pingolin.track.domain.sounds

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * The app's one sound choices store (SoundsModule), for code Hilt doesn't build with it: AlertHandler, the circle
 * refresh, the sign-out wipe. As MinorPushGate does for VermontStatus.
 */
object NotificationSounds {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun soundSettings(): SoundSettingsStore
    }

    /** The store, or null where the app's graph isn't there (a test's plain Application). */
    fun store(context: Context): SoundSettingsStore? = runCatching {
        EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).soundSettings()
    }.getOrNull()
}
