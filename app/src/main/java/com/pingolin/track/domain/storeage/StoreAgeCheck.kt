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

package com.pingolin.track.domain.storeage

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.pingolin.track.data.remote.api.AuthApi
import com.pingolin.track.data.remote.dto.StoreInstallRequest
import com.pingolin.track.service.TrackingStop
import com.pingolin.track.util.AccountIds
import com.pingolin.track.util.SessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Asks the store when a trigger is due, in the foreground only: the activities that open the app call
 * [runDue] when they come to the front. What the answer does: a younger store group holds the account
 * behind the younger-age screen; a supervised user whose parent hasn't approved the latest significant
 * change is held behind its own screen, whoever is signed in; anything else does nothing. Either screen
 * asks again ([lookAgain]) at each open and every minute it's up: the hold keeps no group, so the screen takes its
 * words from a fresh answer.
 *
 * Only an ask that reached the store ([StoreAsk.counted]) keeps its time: one Play couldn't make (not a state whose
 * law makes it share, not installed by Play) or that failed keeps nothing, so the next open checks again, beside the
 * app rather than before it.
 *
 * The answer is then dropped. Only T1's stays in memory, up to 10 minutes, for a sign-in that follows it; and the
 * group a check just found, for the screen it opens, up to a minute.
 */
@Singleton
class StoreAgeCheck @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val signals: StoreAgeSignals,
    private val sessionManager: SessionManager,
    private val authApi: AuthApi,
) {
    internal var marks: StoreAgeMarks = StoreAgeMarks.of(context)
    internal var clock: () -> Long = System::currentTimeMillis
    internal var elapsed: () -> Long = SystemClock::elapsedRealtime

    /** A hold stops sharing and all that brings it back, as an account waiting for a parent is stopped. */
    internal var stopTracking: () -> Unit = { TrackingStop.all(context) }

    /** One check at a time: a second waits for the first, then finds what is still due. */
    private val running = Mutex()

    /** T1's ask and when it was made (elapsed), while T2 may take it. In memory only. */
    private var firstLaunch: Pair<Long, StoreAsk>? = null

    /** The younger group a check just found, and when (elapsed), for the screen it opens: in memory only. */
    @Volatile
    private var justFound: Pair<Long, AgeGroup>? = null

    /** The significant changes as last read, and when (elapsed). */
    private var changesRead: Pair<Long, List<SignificantChange>>? = null

    /** The hold over the account signed in now, or null. */
    fun hold(): StoreAgeMarks.Hold? = marks.holdFor(sessionManager.getUserId())

    /**
     * Whether the app waits for a check before it starts: T1, T2, T3 after an ask whose time was kept, or T4 for a
     * change already read in this process. Decided on the phone, without the network, so nothing is sent before the
     * answer is known. An install the store never answered (no ask kept: Play couldn't ask here so far) is checked at
     * each open beside the app, as are a change not read yet and the install id's one ask ([runDue] once it runs):
     * an open never waits on those.
     */
    fun dueBeforeStart(): Boolean {
        if (!signals.asks) return false
        val lastAsk = marks.lastAskAtMs()
        val known = changesRead?.takeIf { elapsed() - it.first in 0 until CHANGES_FRESH_MS }?.second.orEmpty()
        val trigger = StoreAskSchedule.due(
            nowMs = clock(),
            signedIn = sessionManager.isLoggedIn(),
            launchedBefore = marks.launchedBefore(),
            lastAskAtMs = lastAsk,
            signInPending = signInPending,
            changesEffectiveAtMs = known.map { it.effectiveAtMs },
        ) ?: return false
        return !(trigger == StoreTrigger.YEARLY && lastAsk == null)
    }

    /**
     * Asks the store if a trigger is due now, from [activity] in the foreground, and acts on the answer. Returns the
     * hold over the account signed in afterwards (null: none), for the caller to show its screen in place of its own.
     */
    suspend fun runDue(activity: Activity): StoreAgeMarks.Hold? {
        if (!signals.asks) return hold()
        running.lock()
        try {
            val now = clock()
            val signedIn = sessionManager.isLoggedIn()
            val launchedBefore = marks.launchedBefore()
            val changes = if (signedIn) significantChanges() else null
            val trigger = StoreAskSchedule.due(
                nowMs = now,
                signedIn = signedIn,
                launchedBefore = launchedBefore,
                lastAskAtMs = marks.lastAskAtMs(),
                signInPending = signInPending,
                changesEffectiveAtMs = changes.orEmpty().map { it.effectiveAtMs },
            )
            if (trigger == null) {
                dropStaleFirstLaunch()
                // No trigger, but the install id is wanted and this install never sent it: the one extra ask.
                if (signedIn && installIdOwed()) {
                    val asked = ask(activity)
                    record(asked, now)
                    (asked as? StoreAsk.Answered)?.let { act(it.answer, changes, now, sendInstall = true) }
                    // Failed: asked again at the next open.
                    if (asked != StoreAsk.Failed) afterInstallAsk()
                }
                return hold()
            }
            val reused = firstLaunch?.takeIf { trigger == StoreTrigger.SIGN_IN && StoreAskSchedule.reusesFirstLaunch(elapsed(), it.first) }
            val asked = reused?.second ?: ask(activity)
            if (reused == null) record(asked, now)
            when (trigger) {
                StoreTrigger.FIRST_LAUNCH -> {
                    marks.markLaunched()
                    // Signed out: kept for the sign-in that may follow, unless it failed. Signed in (the first launch
                    // of this version on a phone that had an older one), it is used now.
                    firstLaunch = if (signedIn || asked == StoreAsk.Failed) null else elapsed() to asked
                }
                StoreTrigger.SIGN_IN -> {
                    signInPending = false
                    firstLaunch = null
                }
                else -> Unit
            }
            if (signedIn) {
                // T1 to T3 send the install id while it is wanted; T4 only when this install never did.
                val owed = installIdOwed()
                (asked as? StoreAsk.Answered)?.let { act(it.answer, changes, now, sendInstall = trigger != StoreTrigger.CHANGE || owed) }
                if (owed && asked != StoreAsk.Failed) afterInstallAsk()
            }
            return hold()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Store check failed: ${e.javaClass.simpleName}")
            return hold()
        } finally {
            running.unlock()
        }
    }

    /** What a held screen's look found. */
    sealed interface Look {
        /** The store says younger than the account: the screen's words and its change. */
        data class Younger(val group: AgeGroup) : Look

        /** A parent hasn't approved the latest significant change. */
        data object ChangeNeedsParent : Look

        /** No answer (offline, an error): the hold stays. */
        data object NoAnswer : Look

        /** Nothing holds the account any more: the app opens. */
        data object Lifted : Look
    }

    /**
     * A held screen's look, at each open and every minute it's up: the store is asked again, and a successful
     * answer decides the hold. No answer leaves it as it is, never lifted. A check that put the hold up just now
     * hands its group over instead of a second ask.
     */
    suspend fun lookAgain(activity: Activity): Look {
        val held = hold() ?: return Look.Lifted
        justFound?.let { (at, group) ->
            justFound = null
            if (held.kind == StoreAgeMarks.Hold.Kind.YOUNGER && elapsed() - at in 0 until HANDOVER_MS) return Look.Younger(group)
        }
        if (!signals.asks) return still(held)
        running.lock()
        try {
            val now = clock()
            val asked = ask(activity)
            record(asked, now)
            // Not asked, nothing shared, or failed: the hold stays as it is.
            val answer = (asked as? StoreAsk.Answered)?.answer ?: return still(held)
            act(answer, significantChanges(fresh = true), now, sendInstall = false)
            val after = hold() ?: return Look.Lifted
            if (after.kind == StoreAgeMarks.Hold.Kind.CHANGE) return Look.ChangeNeedsParent
            val account = AgeGroup.ofAccount(sessionManager.isMinor(), sessionManager.getMinorAgeGroup())
            // Held, and this answer names no younger group (no age in it): its screen can't say which.
            return StoreAgeRule.younger(answer, account)?.let { Look.Younger(it) } ?: Look.NoAnswer
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Store look failed: ${e.javaClass.simpleName}")
            return still(held)
        } finally {
            running.unlock()
        }
    }

    /** The store's ask, or a failed one when it doesn't come in time: a start never waits on it for long. */
    private suspend fun ask(activity: Activity): StoreAsk =
        withTimeoutOrNull(ASK_TIMEOUT_MS) { signals.ask(activity) } ?: StoreAsk.Failed

    /** An ask that reached the store keeps its time (the 12-month rule); one that didn't keeps nothing. */
    private fun record(asked: StoreAsk, atMs: Long) {
        if (asked.counted) marks.setLastAskAtMs(atMs)
    }

    private fun still(held: StoreAgeMarks.Hold): Look =
        if (held.kind == StoreAgeMarks.Hold.Kind.CHANGE) Look.ChangeNeedsParent else Look.NoAnswer

    /**
     * The account was moved to the store's group (or found as young already): the younger-age hold goes. A change
     * awaiting a parent still holds.
     */
    fun lowered() {
        marks.releaseYounger()
        justFound = null
    }

    /**
     * Whether this install owes the install id: `/auth/me` wants it and this install hasn't kept it, nor made its
     * one extra ask for it, for this account. A mark left from when it wasn't wanted goes, so the next time it is
     * wanted asks again.
     */
    private fun installIdOwed(): Boolean {
        val accountId = sessionManager.getUserId()
        if (!sessionManager.isStoreInstallWanted()) {
            if (marks.installSent(accountId) != null) marks.clearInstallSent()
            return false
        }
        return marks.installSent(accountId) == null
    }

    /** The one extra ask for the install id was made: not again until a check, unless it was kept. */
    private fun afterInstallAsk() {
        val accountId = AccountIds.canonical(sessionManager.getUserId()) ?: return
        if (marks.installSent(accountId) == null) marks.setInstallSent(accountId, StoreAgeMarks.InstallSent.TRIED)
    }

    /**
     * What [answer] does for the account signed in. [changes]: auth's significant
     * changes, null when they couldn't be read. [sendInstall]: whether this ask may send the install id.
     */
    private suspend fun act(answer: StoreAnswer, changes: List<SignificantChange>?, now: Long, sendInstall: Boolean) {
        val accountId = AccountIds.canonical(sessionManager.getUserId()) ?: return
        // The significant change: the Google account's consent, whoever is signed in. Not supervised lifts it;
        // with the changes unread, it stays as it is.
        if (!answer.supervised) {
            marks.releaseChange()
        } else if (changes != null) {
            val waiting = StoreAgeRule.changeAwaitingParent(answer, changes, now)
            if (waiting != null) {
                marks.holdChange(waiting.id)
                stopTracking()
            } else {
                marks.releaseChange()
            }
        }
        // The age: younger holds this account; the same or older lifts its hold. No age in the answer, or a group
        // this app doesn't know, leaves the hold as it is.
        val account = AgeGroup.ofAccount(sessionManager.isMinor(), sessionManager.getMinorAgeGroup())
        val younger = StoreAgeRule.younger(answer, account)
        if (younger != null) {
            justFound = elapsed() to younger
            marks.holdYounger(accountId)
            stopTracking()
        } else if (StoreAgeRule.sameOrOlder(answer, account)) {
            marks.releaseYounger()
        }
        if (sendInstall && StoreAgeRule.sendsInstallId(answer, sessionManager.isStoreInstallWanted())) {
            answer.installId?.let { sendInstallId(accountId, it) }
        }
    }

    /**
     * Best effort: a failure is ignored, and the next check sends it again. The id is never kept or logged: only
     * that auth kept it.
     */
    private suspend fun sendInstallId(accountId: String, installId: String) {
        try {
            val response = authApi.storeInstall(StoreInstallRequest(platform = PLATFORM, installId = installId))
            val body = response.body()?.string()
            if (!response.isSuccessful) {
                Log.w(TAG, "Store install not taken: HTTP ${response.code()}")
                return
            }
            if (kept(body)) marks.setInstallSent(accountId, StoreAgeMarks.InstallSent.KEPT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Store install not sent: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The significant changes from auth's public config, read at most every [CHANGES_FRESH_MS] (or now, [fresh]).
     * Null when they couldn't be read and none were before. A dev build's supervised scenario adds a change of today
     * (auth's list is empty on dev).
     */
    private suspend fun significantChanges(fresh: Boolean = false): List<SignificantChange>? =
        authChanges(fresh)?.let { it + StoreAgeScenario.testChanges(context, clock()) }

    private suspend fun authChanges(fresh: Boolean): List<SignificantChange>? {
        val now = elapsed()
        changesRead?.takeIf { !fresh && now - it.first in 0 until CHANGES_FRESH_MS }?.let { return it.second }
        val read = try {
            val response = withTimeoutOrNull(CHANGES_TIMEOUT_MS) { authApi.getConfig() }
            if (response == null || !response.isSuccessful) null else response.body()?.significantChanges.orEmpty().mapNotNull { change ->
                val id = change.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val at = change.effectiveAt
                    ?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
                    ?: return@mapNotNull null
                SignificantChange(id, at)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (read != null) changesRead = now to read
        return read ?: changesRead?.second
    }

    private fun dropStaleFirstLaunch() {
        val kept = firstLaunch ?: return
        if (!StoreAskSchedule.reusesFirstLaunch(elapsed(), kept.first)) firstLaunch = null
    }

    companion object {
        private const val TAG = "StoreAgeCheck"
        private const val PLATFORM = "google"
        private const val CHANGES_FRESH_MS = 60L * 60 * 1000

        /** The changes' read never holds a start up longer than this. */
        private const val CHANGES_TIMEOUT_MS = 5_000L

        /** The store's answer gets this long. */
        private const val ASK_TIMEOUT_MS = 8_000L

        /** A check's group is handed to the screen it opened for this long. */
        private const val HANDOVER_MS = 60_000L

        /** A sign-in (password and code; not a token refresh) the next foreground asks the store for (T2). */
        @Volatile
        internal var signInPending = false

        /** Called by a sign-in that completed. */
        fun noteSignIn() {
            signInPending = true
        }

        /** Whether store-install's answer says auth kept the id: `{"success":true,"data":{"kept":true,...}}`. */
        internal fun kept(body: String?): Boolean = runCatching {
            val data = com.google.gson.JsonParser.parseString(body ?: return false).asJsonObject.get("data")
            data?.takeIf { it.isJsonObject }?.asJsonObject?.get("kept")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        }.getOrDefault(false)
    }
}
