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

package com.pingolin.track.di

import android.content.Context
import com.pingolin.track.domain.sounds.SecurePrefsSoundSettingsStore
import com.pingolin.track.domain.sounds.SoundSettingsStore
import com.pingolin.track.util.SessionManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The account's sound choices for the screens that change them. */
@Module
@InstallIn(SingletonComponent::class)
object SoundsModule {

    @Provides
    @Singleton
    fun provideSoundSettingsStore(@ApplicationContext context: Context, sessionManager: SessionManager): SoundSettingsStore =
        SecurePrefsSoundSettingsStore(context, { sessionManager.getUserId() })
}
