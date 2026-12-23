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

package com.pingolin.track.util

import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.pingolin.track.data.local.entity.SosAlertEntity
import com.pingolin.track.domain.repository.LocationRepository
import com.pingolin.track.domain.repository.SosRepository
import com.pingolin.track.domain.sos.SosDispatcher
import com.pingolin.track.domain.sos.SosSeal
import com.pingolin.track.testutil.BACKGROUND_WAIT_MS
import com.pingolin.track.util.PushNotificationManager.PushProvider
import com.pingolin.track.util.PushNotificationManager.RegistrationResult
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * A phone whose push route the server doesn't have shares with nobody, and Firebase doesn't try again after a request for a
 * token failed. So the app does, and registers a route as soon as one comes ([PushTokenRetry]). The session, the push
 * manager and the retry here are the app's own; Firebase is a stand-in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PushTokenRetryTest {

    private companion object {
        const val SEC = 1_000L
        const val MIN = 60 * SEC
        const val HOUR = 60 * MIN
    }

    private val context: Context = ApplicationProvider.getApplicationContext()

    // ===== the phone =====

    @Volatile private var storeOpens = true
    private val store = context.getSharedPreferences("push-token-retry-test", Context.MODE_PRIVATE)
    private val session = object : SessionManager(context) {
        override val prefs: SharedPreferences get() = if (storeOpens) store else throw SecurityException("the key store is busy")
    }
    private val online = MutableStateFlow(true)

    /** Firebase, as slow and as unwilling as a test wants it. */
    private inner class Firebase : FcmTokenProvider {
        @Volatile var available = true
        @Volatile var answer: suspend () -> String = { throw IOException("SERVICE_NOT_AVAILABLE") }

        /** When each request was made. */
        val askedAt = CopyOnWriteArrayList<Long>()
        private val running = AtomicInteger()
        val mostAtOnce = AtomicInteger()

        override fun isAvailable() = available
        override suspend fun token(): String {
            askedAt += clock()
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            try {
                return answer()
            } finally {
                running.decrementAndGet()
            }
        }
        override suspend fun deleteToken() = Unit
    }

    private var clock: () -> Long = System::currentTimeMillis
    private val firebase = Firebase()
    private val push = PushNotificationManager(context, session, firebase)

    /** The push route of every registration the server was asked for. */
    private val registrations = CopyOnWriteArrayList<String?>()
    private var register: suspend () -> Unit = { session.setDeviceRegistered(true) }

    /** What the phone slept, which no coroutine's pause counts. */
    private var slept = 0L

    /** How often the retry looked at the clock. */
    private var looks = 0

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).setExecutor(SynchronousExecutor()).build(),
        )
        signIn()
    }

    private fun signIn() {
        session.saveTokens("access", "refresh", expiresIn = 3600)
        session.saveUser("a0a0a0a0-0000-4000-8000-0000000000a0", "dana@pingolin.test", "Dana", publicKey = "public")
    }

    private fun TestScope.retry(): PushTokenRetry {
        clock = { currentTime }
        val asked: suspend () -> Unit = {
            registrations += session.getPushToken() ?: session.getPushEndpoint()
            register()
        }
        return PushTokenRetry(session, push, online, asked, backgroundScope) { looks++; currentTime + slept }.also {
            // The app's start does, and so does a sign-in.
            repeat(2) { _ -> it.start() }
            runCurrent()
        }
    }

    /** The app's start with no push set up yet: its own request, which fails unless a test says otherwise. */
    private suspend fun TestScope.appStarts() = push.autoDetectAndRegister().also { runCurrent() }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun installUnifiedPushApp() {
        val receiver = ComponentName("org.example.distributor", "org.example.distributor.Receiver")
        shadowOf(context.packageManager).run {
            addOrUpdateReceiver(
                ActivityInfo().apply {
                    packageName = receiver.packageName
                    name = receiver.className
                    exported = true
                },
            )
            addIntentFilterForReceiver(receiver, IntentFilter("org.unifiedpush.android.distributor.REGISTER"))
        }
        assertEquals(listOf("org.example.distributor"), push.getUnifiedPushDistributors())
    }

    // ===== When Firebase is asked again =====

    @Test
    fun `after 30 seconds, then after pauses that grow to 5 minutes, until there is a token`() = runTest {
        val retry = retry()
        assertTrue(appStarts() is RegistrationResult.Failure)
        pass(28 * MIN)
        assertEquals(listOf<Long>(0, 30, 90, 210, 450, 750, 1050, 1350, 1650).map { it * SEC }, firebase.askedAt)

        firebase.answer = { "token" }
        pass(5 * MIN)
        assertEquals("token", session.getPushToken())
        assertEquals(SessionManager.PUSH_TYPE_FCM, session.getPushType())
        assertEquals(10, firebase.askedAt.size)
        assertEquals("and it is on its way", 1, WorkManager.getInstance(context).getWorkInfosForUniqueWork("push_token_sync").get().size)

        retry.askNow()
        runCurrent()
        looks = 0
        pass(24 * HOUR)
        assertEquals("and never again", 10, firebase.askedAt.size)
        assertEquals("nor does anything go on for it", 0, looks)
    }

    @Test
    fun `without a network it waits for one, and asks as soon as it is back`() = runTest {
        retry()
        appStarts()
        online.value = false
        pass(3 * HOUR)
        assertEquals(1, firebase.askedAt.size)

        online.value = true
        runCurrent()
        assertEquals(listOf(0, 3 * HOUR), firebase.askedAt)
        pass(30 * SEC)
        assertEquals("the pauses start again", listOf(0, 3 * HOUR, 3 * HOUR + 30 * SEC), firebase.askedAt)

        pass(10 * SEC)
        online.value = false
        runCurrent()
        online.value = true
        runCurrent()
        assertEquals("nor is a pause waited out", 3 * HOUR + 40 * SEC, firebase.askedAt.last())
    }

    @Test
    fun `at once when something speaks for it, and the pauses start again`() = runTest {
        val retry = retry()
        appStarts()
        pass(100 * SEC)
        retry.askNow()
        runCurrent()
        pass(100 * SEC)
        assertEquals(listOf<Long>(0, 30, 90, 100, 130, 190).map { it * SEC }, firebase.askedAt)

        online.value = false
        runCurrent()
        retry.askNow()
        runCurrent()
        assertEquals("whether or not this phone thinks it is online", 200 * SEC, firebase.askedAt.last())
    }

    @Test
    fun `a pause is over when it is, also on a phone that slept through it`() = runTest {
        retry()
        appStarts()
        pass(5 * SEC)
        slept += 10 * MIN
        pass(1 * SEC)
        assertEquals("awake for 6 seconds of it", listOf<Long>(0, 6 * SEC), firebase.askedAt)
    }

    @Test
    fun `an app started again without its token goes on by itself, one that has it does nothing`() = runTest {
        retry()
        pass(29 * SEC)
        assertEquals("the app may be about to ask itself", emptyList<Long>(), firebase.askedAt)
        pass(1 * SEC)
        assertEquals(listOf(30 * SEC), firebase.askedAt)
        firebase.answer = { "token" }
        pass(1 * MIN)

        val again = retry()
        again.askNow()
        pass(HOUR)
        assertEquals(2, firebase.askedAt.size)
    }

    @Test
    fun `never two requests at the same time, whoever makes them, and one that never ends is given up`() = runTest {
        val retry = retry()
        firebase.answer = { awaitCancellation() }
        backgroundScope.launch { push.autoDetectAndRegister() }
        backgroundScope.launch { push.registerWithProvider(PushProvider.FCM) }
        repeat(60) {
            retry.askNow()
            pass(10 * SEC)
        }
        assertEquals(1, firebase.mostAtOnce.get())
        assertEquals("one after the other", List(6) { it * PushNotificationManager.FIREBASE_ANSWER_MS }, firebase.askedAt)

        firebase.answer = { "token" }
        pass(3 * MIN)
        assertEquals("token", session.getPushToken())
    }

    // ===== When it isn't =====

    @Test
    fun `nothing after a sign-out, whichever way the session ended`() = runTest {
        val retry = retry()
        for (end in listOf(session::clearSession, session::clearCredentialsOnly)) {
            signIn()
            firebase.answer = { throw IOException("SERVICE_NOT_AVAILABLE") }
            appStarts()
            val asked = firebase.askedAt.size
            pass(10 * SEC)
            end()
            retry.askNow()
            pass(HOUR)
            assertEquals(asked, firebase.askedAt.size)

            signIn()
            firebase.answer = { delay(20 * SEC); "late" }
            retry.askNow()
            pass(10 * SEC)
            assertEquals("asked again with the next sign-in", asked + 1, firebase.askedAt.size)
            end()
            pass(HOUR)
            assertNull("an answer that comes after the sign-out is nobody's", session.getPushToken())
            assertEquals(asked + 1, firebase.askedAt.size)
        }
    }

    @Test
    fun `nothing without Play services, or for an account that is held back`() = runTest {
        val retry = retry()
        suspend fun nothing(why: String) {
            val asked = firebase.askedAt.size
            retry.askNow()
            pass(HOUR)
            assertEquals(why, asked, firebase.askedAt.size)
        }
        firebase.available = false
        appStarts()
        nothing("no Play services")
        firebase.available = true
        session.keepRegistrationReview(pending = true, rejected = false)
        nothing("waiting for an admin")
        session.keepRegistrationReview(pending = false, rejected = false)
        session.keepMinor("awaiting_parent", "13_15", approvedBy = null)
        nothing("waiting for a parent")
        session.keepMinor(null, null, null)

        retry.askNow()
        runCurrent()
        assertEquals("and with none of that", 1, firebase.askedAt.size)
        appStarts()
        firebase.available = false
        nothing("Play services gone since the start picked Firebase")
    }

    @Test
    fun `nothing once a UnifiedPush app is what this phone uses`() = runTest {
        installUnifiedPushApp()
        val retry = retry()
        retry.askNow()
        pass(HOUR)
        assertEquals("the start will pick it", emptyList<Long>(), firebase.askedAt)
        appStarts()
        retry.askNow()
        pass(HOUR)
        assertEquals("the start picked it", emptyList<Long>(), firebase.askedAt)

        assertTrue(push.registerWithProvider(PushProvider.FCM) is RegistrationResult.Failure)
        pass(30 * SEC)
        assertEquals("Firebase after all, chosen in Settings", listOf(2 * HOUR, 2 * HOUR + 30 * SEC), firebase.askedAt)

        push.registerWithUnifiedPushDistributor("org.example.distributor")
        retry.askNow()
        pass(HOUR)
        assertEquals("and back, though no endpoint has come yet", 2, firebase.askedAt.size)
    }

    @Test
    fun `a token kept as Firebase's that is gone here is asked for, another service's is not`() = runTest {
        installUnifiedPushApp()
        val retry = retry()
        session.restorePushRegistration(SessionManager.PUSH_TYPE_UNIFIED_PUSH, null)
        retry.askNow()
        pass(HOUR)
        assertEquals(emptyList<Long>(), firebase.askedAt)

        session.restorePushRegistration(SessionManager.PUSH_TYPE_FCM, null)
        retry.askNow()
        runCurrent()
        assertEquals(1, firebase.askedAt.size)
    }

    @Test
    fun `a route that came while Firebase was asked stays`() = runTest {
        val retry = retry()
        firebase.answer = { delay(20 * SEC); "late" }
        retry.askNow()
        pass(10 * SEC)
        session.savePushSettings(null, SessionManager.PUSH_TYPE_UNIFIED_PUSH, "https://push.example.org/1")
        pass(HOUR)
        assertEquals("https://push.example.org/1", session.getPushEndpoint())
        assertNull(session.getPushToken())
        assertEquals(1, firebase.askedAt.size)
    }

    // ===== A route that comes =====

    @Test
    fun `a route is registered as soon as it comes, whoever brought it`() = runTest {
        val retry = retry()
        val ways = mapOf<String, suspend () -> Unit>(
            "start" to { appStarts() },
            "asked again" to { retry.askNow() },
            "Firebase by itself" to { session.savePushToken("Firebase by itself") },
            "UnifiedPush" to { session.savePushSettings(null, SessionManager.PUSH_TYPE_UNIFIED_PUSH, "UnifiedPush") },
        )
        for ((way, comes) in ways) {
            session.clearPushToken()
            session.setDeviceRegistered(false)
            registrations.clear()
            firebase.answer = { way }
            comes()
            runCurrent()
            assertEquals(listOf(way), registrations)

            session.setPushRouteRefused(true)
            session.setPushRouteRefused(false)
            pass(HOUR)
            assertEquals("$way, and once", 1, registrations.size)
        }
    }

    @Test
    fun `nothing is registered without a route, or for nobody`() = runTest {
        retry()
        session.setPushRouteRefused(true)
        runCurrent()
        assertEquals("no route", emptyList<String?>(), registrations)

        session.keepRegistrationReview(pending = true, rejected = false)
        session.savePushToken("held back")
        runCurrent()
        session.clearSession()
        session.savePushToken("signed out")
        runCurrent()
        assertEquals(emptyList<String?>(), registrations)
    }

    @Test
    fun `a token that comes while a screen is busy with the changes before is registered all the same`() = runTest {
        retry()
        backgroundScope.launch { session.pushSettingsChanged.collect { awaitCancellation() } }
        runCurrent()
        for (refused in listOf(true, false, true)) {
            session.setPushRouteRefused(refused)
            runCurrent()
        }
        session.savePushToken("token")
        runCurrent()
        assertEquals(listOf<String?>("token"), registrations)
    }

    @Test
    fun `a registration that fails ends nothing, and one that takes long hides no change from anybody`() = runTest {
        retry()
        for (failure in listOf(IOException("offline"), NoClassDefFoundError())) {
            register = { throw failure }
            session.savePushToken("first")
            runCurrent()
        }
        register = { awaitCancellation() }
        val seen = AtomicInteger()
        backgroundScope.launch { session.pushSettingsChanged.collect { seen.incrementAndGet() } }
        runCurrent()
        for (token in listOf("second", "third", "fourth", "fifth")) {
            session.savePushToken(token)
            runCurrent()
        }
        assertEquals("the one after the failures is under way", listOf<String?>("first", "first", "second"), registrations)
        assertEquals("the settings screen, the map and the sign see all of them", 4, seen.get())
    }

    @Test
    fun `a session that can't be read is waited for, and takes nothing down`() = runTest {
        val retry = retry()
        appStarts()
        storeOpens = false
        retry.askNow()
        pass(HOUR)
        assertEquals(1, firebase.askedAt.size)

        storeOpens = true
        retry.askNow()
        runCurrent()
        assertEquals(2, firebase.askedAt.size)
    }

    // ===== As the app puts it together =====

    private fun eventually(what: String, holds: () -> Boolean) {
        val deadline = System.currentTimeMillis() + BACKGROUND_WAIT_MS
        while (!holds()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("not in time: $what")
            Thread.sleep(5)
        }
    }

    /** The scopes of what runs on threads of its own, which end with the test. */
    private val scopes = mutableListOf<CoroutineScope>()

    private fun <T : Any> T.endsWithTheTest(): T = also {
        scopes += it.javaClass.getDeclaredField("scope").apply { isAccessible = true }.get(it) as CoroutineScope
    }

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    /** The app's own, on its own threads, and with the phone's own network. */
    private fun appsOwn(push: PushNotificationManager = this.push): PushTokenRetry {
        val repository = mockk<LocationRepository> {
            coEvery { ensureDeviceRegistered() } answers {
                registrations += session.getPushToken()
                session.setDeviceRegistered(true)
                true
            }
        }
        val network = ConnectivityMonitor(context, mockk(relaxed = true)).endsWithTheTest().also { it.start() }
        return PushTokenRetry(session, push, network) { repository }.endsWithTheTest().also { it.start() }
    }

    @Test
    fun `Firebase answers once the network is back, and the server knows the phone`() {
        appsOwn()
        Thread.sleep(200)
        firebase.answer = { "token" }
        val callbacks = shadowOf(context.getSystemService(ConnectivityManager::class.java)).networkCallbacks
        val network = ShadowNetwork.newInstance(7)
        // Off and on again until the retry listens, which it does on a thread of its own.
        eventually("the token is registered") {
            callbacks.forEach { it.onLost(network) }
            Thread.sleep(20)
            callbacks.forEach { it.onAvailable(network) }
            Thread.sleep(50)
            registrations.isNotEmpty()
        }
        assertEquals(listOf<String?>("token"), registrations)
        assertEquals(1, firebase.askedAt.size)
    }

    @Test
    fun `a request for help asks for the token beside it, and goes whatever comes of that`() {
        val circle = "ca11ab1e-0000-4000-8000-0000000000c1"
        val alert = SosAlertEntity("0505abcd-0000-4000-8000-00000000abcd", circle, "me", "active", null, null, "", 0, null)
        val released = CountDownLatch(1)
        val ways = mapOf<String, suspend () -> String>(
            "fails" to { throw IOException("SERVICE_NOT_AVAILABLE") },
            "throws" to { throw NoClassDefFoundError("com/google/firebase/messaging/FirebaseMessaging") },
            "hangs" to { awaitCancellation() },
            "blocks its thread" to { released.await(); "late" },
            // Last: once this phone has its token, nobody asks for one.
            "answers" to { "token" },
        )
        for ((way, answer) in ways) {
            firebase.answer = answer
            firebase.askedAt.clear()
            val raises = AtomicInteger()
            val retry = appsOwn(PushNotificationManager(context, session, firebase))
            val dispatcher = dispatcher(alert, raises) { retry }
            dispatcher.sendNow(circle)
            eventually("$way: the request for help has gone") { dispatcher.outcome.value == SosDispatcher.Outcome.Sent(alert) }
            eventually("$way: Firebase is asked") { firebase.askedAt.isNotEmpty() }
            assertEquals(way, 1, raises.get())
            if (way == "answers") eventually("and the phone is registered with it") { registrations == listOf<String?>("token") }
            tearDown()
        }
        released.countDown()
    }

    /** The app's own, with a server that takes every raise. */
    private fun dispatcher(alert: SosAlertEntity, raises: AtomicInteger, retry: () -> PushTokenRetry): SosDispatcher {
        val server = mockk<SosRepository>(relaxed = true) {
            coEvery { triggerSos(any(), any(), any(), any(), any(), any()) } answers {
                raises.incrementAndGet()
                Result.success(alert)
            }
        }
        return SosDispatcher(
            context, server, mockk(relaxed = true),
            mockk(relaxed = true) { coEvery { forRaise(any(), any(), any()) } returns SosSeal.PENDING },
            { mockk(relaxed = true) }, { mockk(relaxed = true) }, session, mockk(relaxed = true), { retry() },
        ).endsWithTheTest()
    }

    @Test
    fun `a request for help goes when asking for the token can't even begin`() {
        val alert = SosAlertEntity("0505abcd-0000-4000-8000-00000000abcd", "circle", "me", "active", null, null, "", 0, null)
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val dispatcher = dispatcher(alert, AtomicInteger()) { throw IllegalStateException("not made") }
            dispatcher.sendNow("circle")
            eventually("the request for help has gone") { dispatcher.outcome.value == SosDispatcher.Outcome.Sent(alert) }
            Thread.sleep(200)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    private fun source(path: String) = File("src/main/java/com/pingolin/track/$path").readText()

    @Test
    fun `the app starts it, and asks at once from the front and from Send`() {
        val app = source("TrackApplication.kt")
        assertTrue(
            "once the network is known, and only signed in",
            app.indexOf("connectivityMonitor.get().start()") in 0 until
                app.indexOf("if (sessionManager.get().storeRefusal() == null && sessionManager.get().isLoggedIn()) pushTokenRetry.get().start()"),
        )
        val main = source("ui/main/MainActivity.kt")
        val start = main.substringAfter("            storeChecksReady = true\n").substringBefore("\n    }\n")
        assertTrue("after a sign-in, once its checks are through", "pushTokenRetry.start()\n            pushNotificationManager.autoDetectAndRegister()" in start)
        val front = main.substringAfter("override fun onResume() {").substringBefore("\n    }\n")
        assertTrue("\n        if (storeChecksReady) pushTokenRetry.askNow()\n" in front)
        val send = source("ui/map/MapFragment.kt").substringAfter("binding.fabSendLocation.setOnClickListener {").substringBefore("\n        }")
        assertTrue(send.indexOf("pushTokenRetry.askNow()") in 0 until send.indexOf("sendLocationNow()"))
    }
}
