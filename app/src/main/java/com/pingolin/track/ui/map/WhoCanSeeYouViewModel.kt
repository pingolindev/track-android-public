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
import com.pingolin.track.data.local.dao.SosAlertDao
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.whocansee.SignCircle
import com.pingolin.track.domain.whocansee.SignState
import com.pingolin.track.domain.whocansee.WhoCanSeeYou
import com.pingolin.track.util.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The sign's state and the circles behind it, as the pill and the sheet show them. [notificationsOff]: a known
 * minor whose notifications are off, said under the state without asking anything.
 */
data class Sign(val state: SignState, val circles: List<SignCircle>, val notificationsOff: Boolean = false)

/**
 * The map's sign (who can see you): the circles, their members and this account's privacy settings as kept
 * on this phone, the zone the live stream is locked to, and whether the phone can send, read again on any
 * change and every [TICK_MS] (a timed pause ends on its own). The map says whether the phone can send
 * ([setCanSend]): the same test as its sharing line. While this phone doesn't know the account's privacy
 * zones it sends no circle anything, so then it can't send either, unless an SOS of this person's is active. Nor while
 * the server refuses it for want of a push route, SOS or not.
 */
@HiltViewModel
class WhoCanSeeYouViewModel @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    circleDao: CircleDao,
    circleMemberDao: CircleMemberDao,
    privacySettingDao: PrivacySettingDao,
    sosAlertDao: SosAlertDao,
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

    /** Whether an SOS this person raised is active, in any circle. */
    private val ownSos = flow {
        emitAll(sosAlertDao.observeActiveRaisedBy(sessionManager.getUserId().orEmpty()).map { it > 0 })
    }

    /**
     * Whether the server takes this phone's positions. It doesn't once it found no push route for the phone, and until one
     * comes nothing reaches a circle, the positions of an own SOS neither.
     */
    private val serverTakesThem = sessionManager.pushSettingsChanged.onSubscription { emit(Unit) }
        .map { !sessionManager.isPushRouteRefused() || sessionManager.hasPushRoute() }

    /**
     * [canSend] and [serverTakesThem], and the zones are known here: until then every live position waits
     * (LocationRepository). Those of an own SOS don't: they go out at once, and exact, so the sign goes on saying who sees
     * them.
     */
    private val sends = combine(
        canSend,
        serverTakesThem,
        // This phone's copy is read first, so that a start doesn't say "Not sending" while it only hasn't looked.
        privacyZones.knownNow.onStart { withContext(Dispatchers.IO) { privacyZones.known() } },
        ownSos,
    ) { phone, server, zones, sos -> phone && server && (zones || sos) }

    private val canRestart = MutableStateFlow(true)

    /** Whether Track can start again by itself once Android stops it: "Allow all the time" (always before Android 10). */
    fun setCanRestart(value: Boolean) {
        canRestart.value = value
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

    /** Read again with each read of the circles and on [recheckNotifications]: Android's settings change out of sight. */
    private val notificationsLook = MutableStateFlow(0)

    /** The map came back to the front: notifications may have been turned on or off meanwhile. */
    fun recheckNotifications() {
        notificationsLook.value++
    }

    /** A known minor whose notifications are off: the sign says so. */
    private fun notificationsOff(): Boolean =
        sessionManager.isMinor() && !androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Null until the first read: the pill stays hidden rather than say "Only you" before it knows. */
    val sign: StateFlow<Sign?> = combine(circles, sends, canRestart, privacyZones.liveZone, notificationsLook) { circles, sends, canRestart, zone, _ ->
        Sign(WhoCanSeeYou.state(circles, sends, canRestart, zone), circles, notificationsOff())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private companion object {
        const val TICK_MS = 30_000L
    }
}
