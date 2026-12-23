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

import android.content.Context
import android.content.SharedPreferences
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.dao.CircleMemberDao
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.data.local.entity.SosAlertEntity
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.whocansee.SignState
import com.pingolin.track.testutil.FakeSosAlertDao
import com.pingolin.track.util.SessionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The map's sign while the account's privacy zones aren't known on this phone. Every live position waits then
 * (LocationRepository), so the sign says "Not sending" and counts nobody; and a phone that kept its copy says who
 * can see it from the first state on. The positions of an SOS this person raised wait for nothing, and the sign says so.
 * And while the server refuses this phone for want of a push route, nothing it sends gets anywhere, theirs neither.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WhoCanSeeYouSendsTest {

    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val mum = "bbbbbbbb-0000-4000-8000-000000000002"
    private val known = MutableStateFlow(false)
    private val session = object : SessionManager(RuntimeEnvironment.getApplication()) {
        override val prefs: SharedPreferences = RuntimeEnvironment.getApplication().getSharedPreferences("sign-test", Context.MODE_PRIVATE)
    }.apply { saveUser(me, "dana@pingolin.test", "Dana", publicKey = "public") }
    private val sos = FakeSosAlertDao()
    private val zones = mockk<PrivacyZoneRepository> {
        every { knownNow } returns known
        every { liveZone } returns MutableStateFlow(null)
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(): WhoCanSeeYouViewModel {
        val circles = mockk<CircleDao> { every { observeAll() } returns flowOf(listOf(CircleEntity(id = "family", name = "Family", encryptedKey = null, createdAt = 0, updatedAt = 0))) }
        val members = mockk<CircleMemberDao> {
            every { observeAll() } returns flowOf(listOf(CircleMemberEntity(circleId = "family", userId = mum, displayName = "Mum", role = "member", canSeeRealtime = true, canSeeHistory = true, joinedAt = 0)))
        }
        val settings = mockk<PrivacySettingDao> { every { observeAll() } returns flowOf(emptyList()) }
        return WhoCanSeeYouViewModel(RuntimeEnvironment.getApplication(), circles, members, settings, sos, zones, session)
    }

    private fun WhoCanSeeYouViewModel.next(wanted: (SignState) -> Boolean = { true }): SignState =
        runBlocking { withTimeout(5_000) { sign.filterNotNull().first { wanted(it.state) }.state } }

    @Test
    fun `zones not known here, nothing goes to a circle, and the sign says so until they are`() {
        every { zones.known() } returns false
        val viewModel = viewModel()
        assertEquals(SignState.NotSending, viewModel.next())
        known.value = true
        assertEquals(SignState.Sharing(count = 1, zoneName = null), viewModel.next { it != SignState.NotSending })
        viewModel.setCanSend(false)
        assertEquals("no usable location", SignState.NotSending, viewModel.next { it == SignState.NotSending })
    }

    private fun raise(by: String, id: String) = runBlocking {
        sos.insert(SosAlertEntity(id, "family", by, "active", latitude = null, longitude = null, acknowledgedBy = null, createdAt = 0, resolvedAt = null))
    }

    @Test
    fun `an own SOS goes out exact whatever the zones, so the sign says who sees it until it ends`() {
        every { zones.known() } returns false
        val viewModel = viewModel()
        raise(by = mum, id = "hers")
        assertEquals("somebody else's changes nothing about this phone", SignState.NotSending, viewModel.next())

        raise(by = me, id = "mine")
        assertEquals(SignState.Sharing(count = 1, zoneName = null), viewModel.next { it != SignState.NotSending })
        viewModel.setCanSend(false)
        assertEquals("no usable location: nothing goes, an SOS's positions neither", SignState.NotSending, viewModel.next { it == SignState.NotSending })
        viewModel.setCanSend(true)
        assertEquals(SignState.Sharing(count = 1, zoneName = null), viewModel.next { it != SignState.NotSending })

        runBlocking { sos.setStatus("mine", "resolved") }
        assertEquals(SignState.NotSending, viewModel.next { it == SignState.NotSending })
    }

    @Test
    fun `refused for want of a push route, nobody sees this phone until it has one`() {
        known.value = true
        every { zones.known() } returns true
        val viewModel = viewModel()
        assertEquals(SignState.Sharing(count = 1, zoneName = null), viewModel.next())

        val routes = listOf(
            { session.savePushToken("token") },
            { session.savePushSettings(null, SessionManager.PUSH_TYPE_UNIFIED_PUSH, "https://push.example.org/1") },
        )
        for (comes in routes) {
            session.clearPushToken()
            session.setPushRouteRefused(true)
            assertEquals(SignState.NotSending, viewModel.next { it == SignState.NotSending })
            comes()
            assertEquals("on its way", SignState.Sharing(count = 1, zoneName = null), viewModel.next { it != SignState.NotSending })
            session.setPushRouteRefused(false)
        }
    }

    @Test
    fun `nor does an own SOS change that`() {
        known.value = true
        every { zones.known() } returns true
        session.setPushRouteRefused(true)
        val viewModel = viewModel()
        raise(by = me, id = "mine")
        assertEquals("from the first state on", SignState.NotSending, viewModel.next())
        known.value = false
        assertEquals(SignState.NotSending, viewModel.next())

        session.savePushToken("token")
        assertEquals("its positions wait for nothing else", SignState.Sharing(count = 1, zoneName = null), viewModel.next { it != SignState.NotSending })
    }

    @Test
    fun `a phone that kept its zones never starts with Not sending`() {
        // The first look at the phone's copy happens before the first state.
        every { zones.known() } answers { known.value = true; true }
        assertEquals(SignState.Sharing(count = 1, zoneName = null), viewModel().next())
    }
}
