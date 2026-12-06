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

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pingolin.track.R
import com.pingolin.track.domain.privacyzones.PrivacyZone
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.privacyzones.PrivacyZoneRule
import com.pingolin.track.domain.repository.LocationRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** The privacy-zone editor: a new zone, or one that exists, saved into the synced list (PrivacyZoneRepository.save). */
@HiltViewModel
class PrivacyZoneEditorViewModel @Inject constructor(
    private val repository: PrivacyZoneRepository,
    private val locationRepository: LocationRepository,
) : ViewModel() {

    sealed interface Outcome {
        data object Done : Outcome
        data class Failed(@StringRes val message: Int) : Outcome
    }

    private val _outcomes = MutableSharedFlow<Outcome>(extraBufferCapacity = 1)
    val outcomes: SharedFlow<Outcome> = _outcomes.asSharedFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** The zone [id] as this phone has it, or null (a new zone, or one deleted meanwhile). */
    fun zone(id: String?): PrivacyZone? = id?.let { wanted -> repository.zones.value.firstOrNull { it.id == wanted } }

    /** Where this phone last was, for "Use current location" and a new zone's first view. */
    fun ownPosition(): Pair<Double, Double>? = locationRepository.selfLocation.value?.let { it.latitude to it.longitude }

    /** A fresh fix, when this phone has sent none lately: so a new zone doesn't open on the middle of the ocean. */
    suspend fun currentPosition(): Pair<Double, Double>? =
        ownPosition() ?: runCatching { locationRepository.getCurrentLocation() }.getOrNull()?.let { it.latitude to it.longitude }

    fun save(id: String?, name: String, lat: Double, lng: Double, radiusM: Int) {
        if (id == null && repository.zones.value.size >= PrivacyZoneRule.MAX_ZONES) {
            _outcomes.tryEmit(Outcome.Failed(R.string.privacy_zones_full))
            return
        }
        val zone = PrivacyZone(
            id = id ?: UUID.randomUUID().toString(),
            name = name.trim().take(PrivacyZoneRule.MAX_NAME),
            lat = lat,
            lng = lng,
            radiusM = radiusM.coerceIn(PrivacyZoneRule.MIN_RADIUS_M, PrivacyZoneRule.MAX_RADIUS_M),
        )
        // Applied to the newest list when it saves: a zone deleted on another device meanwhile comes back as
        // this one, since that is what the person just asked for.
        run { list -> if (list.any { it.id == zone.id }) list.map { if (it.id == zone.id) zone else it } else list + zone }
    }

    fun delete(id: String) {
        run { list -> list.filter { it.id != id } }
    }

    private fun run(edit: (List<PrivacyZone>) -> List<PrivacyZone>) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val outcome = when (repository.save(edit)) {
                PrivacyZoneRepository.SaveResult.SAVED -> {
                    // A circle shows the change at once: the zone's center for someone standing in it.
                    locationRepository.sendFreshFixSoon()
                    Outcome.Done
                }
                PrivacyZoneRepository.SaveResult.NOT_LOADED -> Outcome.Failed(R.string.privacy_zones_not_loaded)
                PrivacyZoneRepository.SaveResult.FAILED -> Outcome.Failed(R.string.privacy_zone_save_failed)
            }
            _busy.value = false
            _outcomes.emit(outcome)
        }
    }
}
