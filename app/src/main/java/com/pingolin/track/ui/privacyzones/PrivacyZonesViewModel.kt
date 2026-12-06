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

package com.pingolin.track.ui.privacyzones

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pingolin.track.domain.privacyzones.PrivacyZone
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.privacyzones.PrivacyZoneRule
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Settings > Privacy zones: the account's zones, read again when the screen opens. */
@HiltViewModel
class PrivacyZonesViewModel @Inject constructor(
    private val repository: PrivacyZoneRepository,
) : ViewModel() {

    /** The zones the lock uses now. */
    val zones: StateFlow<List<PrivacyZone>> = repository.zones

    private val _loaded = MutableStateFlow<Boolean?>(null)

    /** Null while reading; false when this phone doesn't have the account's zones (shown as not loaded, never as none). */
    val loaded: StateFlow<Boolean?> = _loaded.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { _loaded.value = repository.sync() }
    }

    /** Whether another zone may be added. */
    fun mayAdd(): Boolean = zones.value.size < PrivacyZoneRule.MAX_ZONES
}
