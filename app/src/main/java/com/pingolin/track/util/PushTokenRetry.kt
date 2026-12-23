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

import android.os.SystemClock
import android.util.Log
import com.pingolin.track.domain.repository.LocationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gets this phone a push route, and registers it.
 *
 * The server registers a phone only with a push route, and takes no position from one without it. Firebase
 * doesn't try again after a request for a token failed, so one lost at a sign-in would leave the phone sharing
 * with nobody until the app's next start. While this phone waits for a token
 * ([PushNotificationManager.waitsForFirebase]), Firebase is asked again: 30 seconds after a failed request, then
 * after pauses that grow to 5 minutes, and without a pause when something speaks for it ([askNow]).
 *
 * A route that comes, a token or a UnifiedPush endpoint, is registered at once, not with the next position.
 */
@Singleton
class PushTokenRetry internal constructor(
    private val session: SessionManager,
    private val push: PushNotificationManager,
    private val online: StateFlow<Boolean>,
    private val register: suspend () -> Unit,
    private val scope: CoroutineScope,
    /** Real time: a coroutine's own pause stands still while the phone sleeps. */
    private val now: () -> Long,
) {
    @Inject
    constructor(
        session: SessionManager,
        push: PushNotificationManager,
        connectivity: ConnectivityMonitor,
        locationRepository: dagger.Lazy<LocationRepository>,
    ) : this(
        session,
        push,
        connectivity.isOnline,
        { locationRepository.get().ensureDeviceRegistered() },
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        SystemClock::elapsedRealtime,
    )

    companion object {
        private const val TAG = "PushTokenRetry"

        /** From a failed request to the next one. Each one after that waits twice as long as the one before it. */
        const val FIRST_PAUSE_MS = 30_000L
        const val LONGEST_PAUSE_MS = 5 * 60_000L

        /** How often a pause looks at the clock: soon after a phone that slept wakes up. */
        private const val LOOK_MS = 1_000L
    }

    private enum class Call { NOW, AFTER_A_PAUSE }

    /** What asked for a request and hasn't been dealt with yet. */
    private val call = MutableStateFlow<Call?>(null)

    private val started = AtomicBoolean()

    /**
     * Asks Firebase without the pause, if this phone waits for a token: the network is back, the app came to the front,
     * somebody sends their location or asks for help. It only leaves word, so it returns at once, and nothing that comes
     * of the request reaches the caller.
     */
    fun askNow() {
        call.value = Call.NOW
    }

    /** From now on, for as long as the app runs. Called at its start and after a sign-in; the first call does it. */
    fun start() {
        if (started.getAndSet(true)) return
        // The first value is how things are now, not a network that came back.
        scope.launch { online.drop(1).collect { if (it) askNow() } }
        // The app's own first request, or one from Settings.
        scope.launch { push.firebaseFailures.collect { call.value = Call.AFTER_A_PAUSE } }
        scope.launch { session.pushSettingsChanged.collect { registerNewRoute() } }
        scope.launch { keepAsking() }
    }

    private suspend fun keepAsking() {
        var pause = FIRST_PAUSE_MS
        while (true) {
            val called = if (push.waitsForFirebase()) callWithin(pause) else nextCall()
            // The pauses start again after a call: what kept Firebase from answering may be over.
            pause = if (called == null) minOf(pause * 2, LONGEST_PAUSE_MS) else FIRST_PAUSE_MS
            if (called != Call.AFTER_A_PAUSE) push.askFirebaseAgain()
        }
    }

    /** The next call, or null once [pause] is over and there is a network. Without one it goes on: its return is a call. */
    private suspend fun callWithin(pause: Long): Call? {
        val until = now() + pause
        while (call.value == null && now() < until) withTimeoutOrNull(LOOK_MS) { call.first { it != null } }
        return if (call.value == null && online.value) null else nextCall()
    }

    private suspend fun nextCall(): Call = call.filterNotNull().first().also { call.compareAndSet(it, null) }

    private suspend fun registerNewRoute() {
        try {
            val due = session.isLoggedIn() && !session.isHeldBack() && session.hasPushRoute() && !session.isDeviceRegistered()
            if (due) register()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            // The next position registers it, or the app's next start.
            Log.w(TAG, "The new push route isn't registered yet: ${e.javaClass.simpleName}")
        }
    }
}
