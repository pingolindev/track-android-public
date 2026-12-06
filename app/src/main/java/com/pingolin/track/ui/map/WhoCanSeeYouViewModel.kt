/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.dao.CircleMemberDao
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.whocansee.SignCircle
import com.pingolin.track.domain.whocansee.SignState
import com.pingolin.track.domain.whocansee.WhoCanSeeYou
import com.pingolin.track.util.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** The sign's state and the circles behind it, as the pill and the sheet show them. */
data class Sign(val state: SignState, val circles: List<SignCircle>)

/**
 * The map's sign (who can see you): the circles, their members and this account's privacy settings as kept
 * on this phone, the zone the live stream is locked to, and whether the phone can send, read again on any
 * change and every [TICK_MS] (a timed pause ends on its own). The map says whether it can send
 * ([setCanSend]): the same test as its sharing line.
 */
@HiltViewModel
class WhoCanSeeYouViewModel @Inject constructor(
    circleDao: CircleDao,
    circleMemberDao: CircleMemberDao,
    privacySettingDao: PrivacySettingDao,
    privacyZones: PrivacyZoneRepository,
    private val sessionManager: SessionManager,
) : ViewModel() {

    /**
     * For a child's account, the account site's "What happens to your location" for their age group, which the
     * sheet links; null for an adult.
     */
    val aboutUrl: String?
        get() = if (sessionManager.isMinor()) {
            com.pingolin.track.util.ParentApproval.aboutUrl(
                com.pingolin.track.BuildConfig.ACCOUNT_BASE_URL, sessionManager.getMinorAgeGroup(),
            )
        } else {
            null
        }


    private val canSend = MutableStateFlow(true)

    /** Whether the phone can send now: false while the map's sharing line is up. */
    fun setCanSend(value: Boolean) {
        canSend.value = value
    }

    private val tick = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(TICK_MS)
        }
    }

    private val circles = combine(
        circleDao.observeAll(),
        circleMemberDao.observeAll(),
        privacySettingDao.observeAll(),
        tick,
    ) { circles, members, settings, now ->
        WhoCanSeeYou.circles(sessionManager.getUserId(), circles, members, settings, now)
    }

    /** Null until the first read: the pill stays hidden rather than say "Only you" before it knows. */
    val sign: StateFlow<Sign?> = combine(circles, canSend, privacyZones.liveZone) { circles, canSend, zone ->
        Sign(WhoCanSeeYou.state(circles, canSend, zone), circles)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private companion object {
        const val TICK_MS = 30_000L
    }
}
