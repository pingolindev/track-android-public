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

package com.pingolin.track.service

import android.location.Location
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.data.local.dao.QueuedCircleLocationDao
import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.data.local.entity.PrivacySettingEntity
import com.pingolin.track.data.local.entity.QueuedCircleLocationEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import com.pingolin.track.data.remote.dto.CreateDeviceRequest
import com.pingolin.track.data.remote.dto.DeviceResponse
import com.pingolin.track.data.remote.dto.EncryptedBlobResponse
import com.pingolin.track.data.remote.dto.PrivacyZonesBlob
import com.pingolin.track.domain.privacyzones.PrivacyZoneRepository
import com.pingolin.track.domain.privacyzones.PrivacyZoneStore
import com.pingolin.track.domain.privacyzones.StoredPrivacyZones
import com.pingolin.track.domain.repository.CircleRepository
import com.pingolin.track.domain.repository.CurrentKeyGate
import com.pingolin.track.domain.repository.LocationRepository
import com.pingolin.track.location.LocationProvider
import com.pingolin.track.location.NewestOwnFix
import com.pingolin.track.testutil.BACKGROUND_WAIT_MS
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.FakeSosAlertDao
import com.pingolin.track.testutil.readsKeysOnThisThread
import com.pingolin.track.util.FcmTokenProvider
import com.pingolin.track.util.PushNotificationManager
import com.pingolin.track.util.PushTokenRetry
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import uniffi.pingolin_mobile.EnvelopeEncryptedLocation
import uniffi.pingolin_mobile.KeyWrap
import uniffi.pingolin_mobile.LocationManager
import uniffi.pingolin_mobile.PqOnlyKept
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * After a sign-in or at a start, a live position can come before the circles, their privacy settings or the privacy zones
 * are here, or before the server has this phone registered. The schedule counts it as sent, and the circle would see nothing
 * new for minutes. One fresh position follows as soon as all of that is settled ([LocationRepository.freshPositionDue]),
 * sent by the tracking service. The service, both repositories and what gets the phone registered ([PushTokenRetry]) are
 * the app's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CircleLeftOutTest {

    private val me = "a0a0a0a0-0000-4000-8000-0000000000a0"
    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"
    private val work = "f0000000-0000-4000-8000-0000000000f0"
    private val self = LocationRepository.SELF_CIRCLE_ID

    // ===== the server and this phone's database =====

    @Volatile private var zonesAnswer = false
    @Volatile private var circleListAnswers = true
    private val circles = MutableStateFlow<List<CircleEntity>>(emptyList())
    private val settings = MutableStateFlow<List<PrivacySettingEntity>>(emptyList())

    private fun circle(id: String) = CircleEntity(id = id, name = "Family", encryptedKey = null, createdAt = 0, updatedAt = 0)
    private fun setting(id: String, paused: Boolean = false, realtime: Boolean = true) = PrivacySettingEntity(
        circleId = id, shareRealtime = realtime, sharingMode = if (paused) PrivacySettingEntity.MODE_PAUSED else PrivacySettingEntity.MODE_EXACT, updatedAt = 0,
    )

    private fun circlesAreHere() {
        circles.value = listOf(circle(fam))
        settings.value = listOf(setting(fam))
    }

    private val api = mockk<TrackApi>(relaxed = true) {
        coEvery { getPrivacyZones() } answers {
            if (zonesAnswer) Response.success(ApiResponse<PrivacyZonesBlob?>(success = true, data = null, error = null)) else throw IOException("offline")
        }
        coEvery { getSelfKey(any()) } throws IOException("offline")
        coEvery { listRetiredSelfKeys(any()) } answers {
            Response.success(ApiResponse(success = true, data = emptyList<CircleKeyBundleResponse>(), error = null))
        }
        coEvery { createDevice(any()) } answers {
            val route = firstArg<CreateDeviceRequest>().run { pushToken ?: pushEndpoint }
            registrations += route ?: "no route"
            val blob = EncryptedBlobResponse(nonce = "", ciphertext = "", keyId = "")
            when (server) {
                Server.FAILS -> Response.error(503, "{}".toResponseBody(null))
                else -> Response.success(
                    ApiResponse(
                        success = true, error = null,
                        data = DeviceResponse("d-1", blob, blob, isActive = true, lastSeenDayBucket = null, dayBucket = 1, pushRegistered = route != null && server == Server.REGISTERS),
                    ),
                )
            }
        }
    }

    /** What the server does with a registration that brings a push route. Without one it never registers a phone. */
    private enum class Server { REGISTERS, KEEPS_NO_ROUTE, FAILS }

    @Volatile private var server = Server.REGISTERS

    /** The push route of every registration the server was asked for. */
    private val registrations = CopyOnWriteArrayList<String>()

    // ===== the phone =====

    /** The circles a position was sealed for, the account's own copy among them, in order. */
    private val sealedFor = CopyOnWriteArrayList<String>()
    private val keptFor = CopyOnWriteArrayList<String>()

    private val crypto = mockk<CryptoManager>(relaxed = true) {
        every { ownPqOnly(any()) } returns PqOnlyKept.NONE
        every { hasCircleKeyInUse(any()) } returns true
        every { hasCircleKey(any()) } returns true
        every { hasActiveSessionKey(any()) } returns true
        every { getActiveVersion(any()) } returns 1
        every { encryptDataV2(any(), any(), any()) } returns EncryptedData("n", "c")
        every { decryptDataV2(any(), any(), any()) } returns "keycheck"
        every { deriveUserPseudonym(any(), any()) } throws IllegalStateException("none here")
        every { envelopeEncryptLocationV2(any(), any()) } answers {
            val circle = secondArg<List<String>>().single()
            sealedFor += circle
            EnvelopeEncryptedLocation("c", "n", 0, listOf(KeyWrap(circle, "n", "w")))
        }
    }

    /** The positions the service counted as sent. */
    private val counted = AtomicInteger()

    @Volatile private var registered = true
    @Volatile private var pushToken: String? = "first"
    @Volatile private var pushEndpoint: String? = null
    private val pushSettings = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private fun notRegisteredYet() {
        registered = false
        pushToken = null
    }

    private fun pushTokenComes(token: String = "new") {
        pushToken = token
        pushSettings.tryEmit(Unit)
    }

    @Volatile private var account = me
    private val session = mockk<SessionManager>(relaxed = true) {
        every { getUserId() } answers { account }
        every { getDeviceId() } returns "d-1"
        every { isDeviceRegistered() } answers { registered }
        every { setDeviceRegistered(any()) } answers { registered = firstArg() }
        every { getPushToken() } answers { pushToken }
        every { getPushEndpoint() } answers { pushEndpoint }
        every { hasPushRoute() } answers { pushToken != null || pushEndpoint != null }
        every { savePushSettings(any(), any(), any()) } answers { pushTokenComes(firstArg()) }
        every { pushSettingsChanged } returns pushSettings
        every { isLoggedIn() } returns true
        every { getAccessToken() } returns null
        every { isTimeBasedTrackingEnabled() } returns true
        every { getTrackingIntervalMs() } returns 60_000L
        every { setLastSuccessfulSendAt(any()) } answers { counted.incrementAndGet() }
    }
    private val circleDao = mockk<CircleDao>(relaxed = true) {
        coEvery { getAll() } answers { circles.value }
        every { observeAll() } returns circles
    }
    private val settingDao = mockk<PrivacySettingDao>(relaxed = true).also { dao ->
        coEvery { dao.get(any()) } answers { settings.value.find { it.circleId == firstArg<String>() } }
        coEvery { dao.getAllForCircles(any()) } answers { settings.value.filter { it.circleId in firstArg<List<String>>() } }
        every { dao.observeAll() } returns settings
    }
    private val circleRepository = mockk<CircleRepository>(relaxed = true) {
        coEvery { refreshCircles(any()) } coAnswers { if (circleListAnswers) Result.success(circles.value) else Result.failure(IOException("offline")) }
        coEvery { ensurePrivacyPrimed(any()) } answers { settings.value.any { it.circleId == firstArg<String>() } }
    }

    private class Memory : PrivacyZoneStore {
        @Volatile var stored: StoredPrivacyZones? = null
        override fun read() = stored
        override fun write(stored: StoredPrivacyZones) { this.stored = stored }
        override fun wipeAll() { stored = null }
    }

    private val zones = PrivacyZoneRepository(mockk(relaxed = true), api, crypto, session).also { it.store = Memory() }
    private val newest = NewestOwnFix(session)

    /** The positions that reached nobody and are only kept for the account's own history. */
    private val ownCopies = AtomicInteger()
    private fun locations(circleRows: CircleDao = circleDao) = LocationRepository(
        locationProvider = mockk(relaxed = true), locationDao = mockk(relaxed = true),
        pendingLocationDao = mockk(relaxed = true) { coEvery { insert(any()) } answers { ownCopies.incrementAndGet() } },
        circleDao = circleRows, privacySettingDao = settingDao, tracksApi = api, authApi = mockk(relaxed = true), sessionManager = session,
        tokenRefresher = mockk(relaxed = true), cryptoManager = crypto, uxEventBus = com.pingolin.track.util.UxEventBus(),
        queueMonitor = mockk(relaxed = true), circleRepository = { circleRepository }, boundaryRepository = mockk(relaxed = true),
        placeAlertEvaluator = mockk(relaxed = true), currentKeyGate = CurrentKeyGate(mockk(relaxed = true), crypto, FakeSosAlertDao(), session, EnglishWords),
        queuedCircleLocationDao = mockk<QueuedCircleLocationDao>(relaxed = true) {
            coEvery { insert(any()) } answers { keptFor += firstArg<QueuedCircleLocationEntity>().circleId }
        },
        approximateMembers = com.pingolin.track.util.ApproximateMembersStore.inMemory(), newestOwnFix = newest,
        pauseIntervals = com.pingolin.track.util.PauseIntervals.inMemory(),
        approximateIntervals = com.pingolin.track.util.ApproximateIntervals.inMemory(), words = EnglishWords, privacyZones = zones,
    ).readsKeysOnThisThread()

    private val locations = locations()

    private fun fix(lat: Double = 52.53) = Location("test").apply {
        latitude = lat
        longitude = 13.38
        accuracy = 8f
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    // ===== When one is due =====

    /** How often a fresh position was due while the test ran. */
    private fun TestScope.due(): AtomicInteger = AtomicInteger().also { times ->
        backgroundScope.launch { locations.freshPositionDue(zones.knownNow).collect { times.incrementAndGet() } }
        registersNewRoutes(backgroundScope) { currentTime }
        runCurrent()
    }

    /** Firebase: this phone has none, unless a test gives it one. */
    @Volatile private var firebase: (() -> String)? = null
    private val online = MutableStateFlow(true)
    private val push = PushNotificationManager(
        ApplicationProvider.getApplicationContext(), session,
        object : FcmTokenProvider {
            override fun isAvailable() = firebase != null
            override suspend fun token() = firebase!!()
            override suspend fun deleteToken() = Unit
        },
    )

    private fun registersNewRoutes(scope: CoroutineScope, now: () -> Long) =
        PushTokenRetry(session, push, online, { locations.ensureDeviceRegistered() }, scope, now).also { it.start() }

    private suspend fun zonesAreHere() {
        zonesAnswer = true
        assertTrue(zones.sync())
    }

    @Test
    fun `however many positions came before the zones, one fresh one is due once they are here`() = runTest {
        circlesAreHere()
        val due = due()
        repeat(3) { assertTrue("counts as sent", locations.sendEnvelopeLocation(listOf(fam, self), fix(), null).isSuccess) }
        runCurrent()
        assertEquals("the circle got none of them", listOf(fam, fam, fam), keptFor)
        assertEquals(0, due.get())

        zonesAreHere()
        runCurrent()
        assertEquals(1, due.get())

        zones.sync()
        settings.value = settings.value.map { it.copy(updatedAt = 1) }
        runCurrent()
        assertEquals("and no more", 1, due.get())
    }

    @Test
    fun `a check-in that came too early is made up for as well`() = runTest {
        circlesAreHere()
        val due = due()
        locations.sendEnvelopeLivenessRefresh(listOf(fam, self), fix(), null)

        zonesAreHere()
        runCurrent()
        assertEquals(1, due.get())
    }

    @Test
    fun `a position from history is not`() = runTest {
        circlesAreHere()
        val due = due()
        locations.sendEnvelopeLocation(listOf(fam), fix(), null, isHistoryReplay = true)

        zonesAreHere()
        runCurrent()
        assertEquals(0, due.get())
    }

    @Test
    fun `a position that reached its circle leaves nothing to make up for`() = runTest {
        circlesAreHere()
        zonesAnswer = true
        val due = due()
        locations.sendEnvelopeLocation(listOf(fam, self), fix(), null)
        runCurrent()

        assertEquals(1, sealedFor.count { it == fam })
        assertEquals(0, due.get())
    }

    @Test
    fun `it waits for the circles and for the privacy settings of every one of them`() = runTest {
        zonesAreHere()
        val due = due()
        locations.noteCircleLeftOut()
        runCurrent()
        assertEquals("no circle yet", 0, due.get())

        circles.value = listOf(circle(fam), circle(work))
        settings.value = listOf(setting(fam))
        runCurrent()
        assertEquals("one of them can't be judged yet", 0, due.get())

        settings.value = listOf(setting(fam), setting(work))
        runCurrent()
        assertEquals(1, due.get())
    }

    @Test
    fun `with no circle to get it there is none, then or later`() = runTest {
        circles.value = listOf(circle(fam), circle(work))
        settings.value = listOf(setting(fam, paused = true), setting(work, realtime = false))
        val due = due()
        locations.noteCircleLeftOut()
        zonesAreHere()
        runCurrent()
        assertEquals(0, due.get())

        settings.value = listOf(setting(fam), setting(work))
        runCurrent()
        assertEquals("a resume is not a reason", 0, due.get())
    }

    @Test
    fun `none after a sign-out in between, whichever way the session ended`() = runTest {
        circlesAreHere()
        val due = due()
        val ends = listOf<() -> Unit>(
            { locations.wipeInMemory() },
            // A forced sign-out keeps what is in memory; the next sign-in clears it.
            { locations.onSignedIn() },
            { account = "b0b0b0b0-0000-4000-8000-0000000000b0" },
        )
        for (end in ends) {
            locations.noteCircleLeftOut()
            end()
            zonesAreHere()
            runCurrent()
            assertEquals(0, due.get())
            zones.wipe()
            runCurrent()
        }
    }

    // ===== This phone's registration =====

    private suspend fun LocationRepository.isRefused(targets: List<String>, history: Boolean = false) =
        assertTrue("not registered", sendEnvelopeLocation(targets, fix(), null, isHistoryReplay = history).isFailure)

    @Test
    fun `a position from a phone not registered yet is made up for when its push token comes`() = runTest {
        circlesAreHere()
        zonesAreHere()
        notRegisteredYet()
        val due = due()
        repeat(2) { locations.isRefused(listOf(fam, self)) }
        assertTrue("a check-in alike", locations.sendEnvelopeLivenessRefresh(listOf(fam, self), fix(), null).isFailure)
        runCurrent()
        assertEquals(0, due.get())

        pushTokenComes()
        runCurrent()
        assertEquals("registered with it at once", listOf("no route", "new"), registrations)
        assertEquals(1, due.get())

        settings.value = settings.value.map { it.copy(updatedAt = 1) }
        pushSettings.tryEmit(Unit)
        runCurrent()
        assertEquals("and no more", 1, due.get())
        assertEquals(2, registrations.size)
    }

    @Test
    fun `whichever of the circles, the zones and the registration comes last sets it off, once`() = runTest {
        val due = due()
        val arrivals = mapOf<String, suspend (Int) -> Unit>(
            "circles" to { circlesAreHere() }, "zones" to { zonesAreHere() }, "registration" to { pushTokenComes("token $it") },
        )
        val orders = arrivals.keys.flatMap { a -> (arrivals.keys - a).flatMap { b -> (arrivals.keys - a - b).map { c -> listOf(a, b, c) } } }
        for ((i, order) in orders.withIndex()) {
            circles.value = emptyList()
            settings.value = emptyList()
            zonesAnswer = false
            zones.wipe()
            notRegisteredYet()
            runCurrent()
            locations.isRefused(listOf(fam, self))
            for ((n, what) in order.withIndex()) {
                assertEquals("$order, before the $what", i, due.get())
                arrivals.getValue(what)(i)
                runCurrent()
                assertEquals("$order, with the $what", if (n == 2) i + 1 else i, due.get())
            }
        }
        assertEquals(6, orders.size)
    }

    @Test
    fun `a registration made elsewhere in the app sets it off too`() = runTest {
        circlesAreHere()
        zonesAreHere()
        registered = false
        server = Server.FAILS
        val due = due()
        locations.isRefused(listOf(fam, self))
        runCurrent()
        assertEquals("this route was tried just now", listOf("first"), registrations)

        server = Server.REGISTERS
        assertTrue(locations.forceDeviceReregistration())
        runCurrent()
        assertEquals(1, due.get())
    }

    @Test
    fun `a phone that is never registered makes no request and gets no fix beyond its sends`() = runTest {
        circlesAreHere()
        zonesAreHere()
        var now = 1_000L
        locations.elapsedNow = { now }
        val due = due()
        suspend fun neverRegistered(answer: Server, token: String? = null, endpoint: String? = null) {
            registered = false
            pushToken = token
            pushEndpoint = endpoint
            server = answer
            registrations.clear()
            repeat(4) { n ->
                now += LocationRepository.REJECTION_REREGISTRATION_COOLDOWN_MS
                locations.isRefused(listOf(fam, self))
                // What goes on beside them: rows written anew, and the push settings told again, which a failed request doesn't.
                settings.value = settings.value.map { it.copy(updatedAt = now) }
                if (answer != Server.FAILS) pushSettings.tryEmit(Unit)
                runCurrent()
                assertEquals("$answer: one for each send, as without this", n + 1, registrations.size)
            }
        }
        neverRegistered(Server.REGISTERS)
        neverRegistered(Server.KEEPS_NO_ROUTE, token = "refused")
        neverRegistered(Server.FAILS, token = "failing")
        neverRegistered(Server.FAILS, endpoint = "https://push.example.org/failing")

        pushEndpoint = null
        pushSettings.tryEmit(Unit)
        runCurrent()
        assertEquals("a route that is gone again is none to register with", 4, registrations.size)
        assertEquals(0, due.get())
    }

    @Test
    fun `a refused position from history, or for the account's own alone, leaves no circle out`() = runTest {
        circlesAreHere()
        zonesAreHere()
        notRegisteredYet()
        val due = due()
        locations.isRefused(listOf(fam), history = true)
        locations.isRefused(listOf(self))

        pushTokenComes()
        runCurrent()
        assertEquals(0, due.get())
        assertEquals("registered all the same", listOf("no route", "new"), registrations)
    }

    @Test
    fun `a refusal that ends in a sign-out owes the next account nothing`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            circlesAreHere()
            zonesAreHere()
            val due = due()
            registered = true
            val stream = mockk<LocationManager>(relaxed = true) { every { isStreaming() } returns true }
            LocationRepository::class.java.getDeclaredField("locationManager").apply { isAccessible = true }.set(locations, stream)
            locations.sendEnvelopeLocation(listOf(fam, self), fix(), null)
            locations.LocationStreamErrorCallback().onLocationRejected("d-1", "Device not found or not owned by user")
            account = "b0b0b0b0-0000-4000-8000-0000000000b0"
            runCurrent()
            assertEquals(0, due.get())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `with no circle to get it, nothing waits for the registration`() = runTest {
        circles.value = listOf(circle(fam))
        settings.value = listOf(setting(fam, paused = true))
        zonesAreHere()
        notRegisteredYet()
        val due = due()
        locations.noteCircleLeftOut()
        runCurrent()

        pushTokenComes()
        settings.value = listOf(setting(fam))
        runCurrent()
        assertEquals("a resume is not a reason", 0, due.get())
    }

    /** One more position goes to the stream, and the server has no such phone: said so before the call even returns. */
    private suspend fun TestScope.refusedOnTheStream(targets: List<String>, history: Boolean = false) {
        registered = true
        val stream = mockk<LocationManager>(relaxed = true) {
            every { isStreaming() } returns true
            every { sendEnvelopeLocation(any(), any(), any(), any(), any()) } answers {
                locations.LocationStreamErrorCallback().onLocationRejected("d-1", "Device not found or not owned by user")
            }
        }
        LocationRepository::class.java.getDeclaredField("locationManager").apply { isAccessible = true }.set(locations, stream)
        assertTrue(locations.sendEnvelopeLocation(targets, fix(), null, isHistoryReplay = history).isSuccess)
        runCurrent()
    }

    @Test
    fun `a position refused on the stream is made up for once, however long the server goes on refusing`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            circlesAreHere()
            zonesAreHere()
            var now = 1_000L
            locations.elapsedNow = { now }
            val due = due()
            refusedOnTheStream(listOf(fam), history = true)
            now += LocationRepository.REFUSAL_GOES_ON_MS
            refusedOnTheStream(listOf(self))
            assertEquals("from history, and for the account's own alone", 0, due.get())

            now += LocationRepository.REFUSAL_GOES_ON_MS
            refusedOnTheStream(listOf(fam, self))
            assertEquals(1, due.get())
            assertEquals("each new registration as ever", 3, registrations.size)

            repeat(5) {
                now += 60 * 60_000L
                refusedOnTheStream(listOf(fam, self))
            }
            assertEquals("registered, and refused all the same", 8, registrations.size)
            assertEquals(1, due.get())

            now += LocationRepository.REFUSAL_GOES_ON_MS
            refusedOnTheStream(listOf(fam, self))
            assertEquals("a new one, hours later", 2, due.get())
            now += LocationRepository.REFUSAL_GOES_ON_MS
            refusedOnTheStream(listOf(self))
            assertEquals("no circle was sent anything since", 2, due.get())
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ===== The tracking service =====

    /** The fixes the service asked for by itself. */
    private val askedFor = AtomicInteger()
    private val provider = mockk<LocationProvider>(relaxed = true) {
        coEvery { currentLocation(any()) } answers { askedFor.incrementAndGet(); fix() }
    }

    private fun service(tracking: Boolean = true, repository: LocationRepository = locations): LocationTrackingService =
        Robolectric.buildService(LocationTrackingService::class.java).get().also {
            it.locationRepository = repository
            it.boundaryRepository = mockk(relaxed = true)
            it.privacyZones = zones
            it.circleRepository = circleRepository
            it.circleDao = circleDao
            it.placeAlertDao = mockk(relaxed = true)
            it.privacySettingDao = settingDao
            it.sessionManager = session
            it.pushRouteSharing = mockk(relaxed = true)
            it.monitoringManager = mockk(relaxed = true)
            it.alertRulesReload = mockk(relaxed = true)
            it.alertHandler = mockk(relaxed = true)
            it.motionDetectionManager = mockk(relaxed = true)
            it.uxEventBus = com.pingolin.track.util.UxEventBus()
            it.destinationRepository = mockk(relaxed = true)
            it.destinationDao = mockk(relaxed = true)
            it.locationProvider = provider
            it.newestOwnFix = newest
            LocationTrackingService::class.java.getDeclaredField("isTracking").apply { isAccessible = true }.setBoolean(it, tracking)
        }

    /** The service takes a fix in, and is done with it: the position counts as sent, unless the test knows better. */
    private fun LocationTrackingService.takes(fix: Location, done: (() -> Boolean)? = null) {
        val before = counted.get()
        LocationTrackingService::class.java
            .getDeclaredMethod("handleLocationUpdate", Location::class.java, Boolean::class.java, Boolean::class.java, Boolean::class.java)
            .apply { isAccessible = true }
            .invoke(this, fix, false, false, false)
        eventually("the position is dealt with", done ?: { counted.get() > before })
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
    }

    private fun eventually(what: String, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + BACKGROUND_WAIT_MS
        while (!holds()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("not in time: $what")
            Thread.sleep(10)
        }
    }

    private fun sentTo(circleId: String) = sealedFor.count { it == circleId }

    private val ownThreads = CoroutineScope(Dispatchers.IO)

    @After
    fun tearDown() = ownThreads.cancel()

    /** Whether a fresh position is due now that everything is here, with no service there to send it. */
    private suspend fun isDue(): Boolean = withTimeoutOrNull(1_000) { locations.freshPositionDue(zones.knownNow).first() } != null

    @Test
    fun `the circle that missed the first position gets a fresh one with the zones, without a move`() = runTest {
        circlesAreHere()
        val service = service().apply { followCirclesLeftOut() }
        service.takes(fix())
        assertEquals("only kept for the circle", listOf(fam), keptFor)
        assertEquals(0, sentTo(fam))

        zonesAreHere()

        eventually("the circle gets one") { sentTo(fam) == 1 }
        assertEquals(1, askedFor.get())
    }

    @Test
    fun `the first position of a phone not registered yet is followed by a fresh one with its push token`() = runTest {
        circlesAreHere()
        zonesAreHere()
        notRegisteredYet()
        registersNewRoutes(ownThreads, System::currentTimeMillis)
        val service = service().apply { followCirclesLeftOut() }
        service.takes(fix(), done = { ownCopies.get() == 1 })
        assertEquals("nobody got it", emptyList<String>(), sealedFor)

        // Told the push settings changed, with no route to show for it.
        pushSettings.tryEmit(Unit)
        Thread.sleep(200)
        assertEquals(0, askedFor.get())

        pushTokenComes()
        eventually("the circle gets one") { sentTo(fam) == 1 }
        assertEquals(1, askedFor.get())
        assertEquals(listOf("no route", "new"), registrations)
    }

    @Test
    fun `a phone Firebase gave no token at its sign-in shares as soon as Firebase answers`() = runTest {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        circlesAreHere()
        zonesAreHere()
        notRegisteredYet()
        firebase = { throw IOException("SERVICE_NOT_AVAILABLE") }
        val retry = registersNewRoutes(ownThreads, System::currentTimeMillis)
        val service = service().apply { followCirclesLeftOut() }
        push.autoDetectAndRegister()
        service.takes(fix(), done = { ownCopies.get() == 1 })
        retry.askNow()
        Thread.sleep(200)
        assertEquals("nobody got it", emptyList<String>(), sealedFor)

        firebase = { "late" }
        retry.askNow()
        eventually("the circle gets one") { sentTo(fam) == 1 }
        assertEquals(1, askedFor.get())
        assertEquals(listOf("no route", "late"), registrations)
    }

    @Test
    fun `circles that came after the first position get a fresh one, and every one after it`() = runTest {
        zonesAreHere()
        circleListAnswers = false
        val service = service().apply { followCirclesLeftOut() }
        service.takes(fix())
        assertEquals("the account's own copy alone", listOf(LocationRepository.SELF_CIRCLE_UUID), sealedFor)

        // Read by another part of the app, while the service's own look at the list isn't due for minutes.
        circlesAreHere()
        eventually("the circle gets one") { sentTo(fam) == 1 }

        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        service.takes(fix(lat = 52.54))
        eventually("and the next, a kilometer on") { sentTo(fam) == 2 }
    }

    @Test
    fun `an account whose list says it is in no circle has none left out`() = runTest {
        zonesAreHere()
        service().takes(fix())

        circlesAreHere()
        assertTrue("it joined one since: that is not this", !isDue())
    }

    @Test
    fun `a circle whose privacy settings can't be read is left out`() = runTest {
        zonesAreHere()
        circles.value = listOf(circle(fam))
        service().takes(fix())
        assertEquals(0, sentTo(fam))

        circlesAreHere()
        assertTrue(isDue())
    }

    @Test
    fun `a service that isn't sharing asks for no position`() = runTest {
        circlesAreHere()
        zonesAreHere()
        locations.noteCircleLeftOut()
        service(tracking = false).followCirclesLeftOut()

        val noted = LocationRepository::class.java.getDeclaredField("circleLeftOut").apply { isAccessible = true }.get(locations) as MutableStateFlow<*>
        eventually("it was looked at") { noted.value == null }
        Thread.sleep(200)
        assertEquals(0, askedFor.get())
    }

    @Test
    fun `a database that fails takes the service down for none of this`() = runTest {
        val fails = object : CircleDao by circleDao {
            override fun observeAll(): Flow<List<CircleEntity>> = flow { throw IllegalStateException("malformed") }
        }
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            service(repository = locations(circleRows = fails)).followCirclesLeftOut()
            Thread.sleep(300)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun `the service follows them from its start`() {
        val service = File("src/main/java/com/pingolin/track/service/LocationTrackingService.kt").readText()
        val created = service.substringAfter("    override fun onCreate() {").substringBefore("\n    }\n")
        assertTrue(created.contains("\n        followCirclesLeftOut()\n"))
        assertNull("one start of it", Regex("followCirclesLeftOut\\(\\)").findAll(service).drop(2).firstOrNull())
    }
}
