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

package com.pingolin.track.domain.vermont

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import com.pingolin.track.BuildConfig
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.PatchDeviceBySessionRequest
import com.pingolin.track.location.NewestOwnFix
import com.pingolin.track.util.AccountIds
import com.pingolin.track.util.JwtClaims
import com.pingolin.track.util.SessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Whether this phone is in Vermont, for an account auth says is a minor, and what
 * follows from it:
 *  - the answer: the newest own fix under 24 hours old against the bundled boundary ([VermontRule]), else the
 *    region Worker's yes or no, asked at most every 30 minutes. Can't tell: the last answer stands. Never known: not
 *    in Vermont. An adult's app never checks.
 *  - kept on the phone: the last answer and when it was checked. Sent: a change, on this session's push rows
 *    (`PATCH /api/v1/devices/by-session/{sid}`), and the answer with every registration ([forRegistration]). No
 *    longer a minor: `false` once, then nothing.
 *  - the gate for this app's own notifications ([holds]): nothing in [00:00, 06:01) America/New_York, and nothing of
 *    a kind the minor hasn't turned on (`minor_pushes_on`, kept here as the server last said it).
 */
@Singleton
class VermontStatus internal constructor(
    private val prefs: () -> SharedPreferences,
    private val sessionManager: SessionManager,
    private val tracksApi: TrackApi,
    /** The region Worker's answer: true, false, or null for none. */
    private val askRegion: suspend () -> Boolean?,
    /** The bundled boundary, read when first needed. */
    private val rule: () -> VermontRule?,
    /** The newest fix this phone took for the account signed in, with its age. */
    private val newestFix: () -> Fix?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        sessionManager: SessionManager,
        tracksApi: TrackApi,
        /** The app's plain client (no credentials, no interceptors; the compromised-key trust), for the Worker. */
        @Named("mapLibreClient") plainClient: OkHttpClient,
        newestOwnFix: NewestOwnFix,
    ) : this(
        prefs = { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) },
        sessionManager = sessionManager,
        tracksApi = tracksApi,
        askRegion = regionAsker(plainClient),
        rule = assetRule(context),
        newestFix = {
            newestOwnFix.newest()?.let { fix ->
                Fix(fix.latitude, fix.longitude, (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000L)
            }
        },
    )

    internal var clock: () -> Long = System::currentTimeMillis

    private val checking = Mutex()

    /** The last answer: true or false, or null when never known. */
    fun lastAnswer(): Boolean? = prefs().takeIf { it.contains(KEY_ANSWER) }?.getBoolean(KEY_ANSWER, false)

    /** A minor whose phone is in Vermont, by the last answer. */
    fun inVermont(): Boolean = sessionManager.isMinor() && lastAnswer() == true

    /** What a push registration carries: the answer for a minor (never known: not in Vermont), nothing for an adult. */
    fun forRegistration(): Boolean? = if (sessionManager.isMinor()) lastAnswer() ?: false else null

    /**
     * Looks where the phone is (at each start and return to the front, after a sign-in, and with the location
     * uploads) and sends a change. Cheap: the network is asked at most every 30 minutes. [wait] false: nothing when a
     * look is running already.
     */
    suspend fun check(wait: Boolean = true) {
        if (!wait && checking.isLocked) return
        // Off the main thread: the boundary is read from the app's files the first time.
        withContext(Dispatchers.IO) {
            checking.withLock {
                try {
                    look()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Vermont check failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private suspend fun look() {
        if (!sessionManager.isLoggedIn()) return
        val now = clock()
        if (!sessionManager.isMinor()) {
            // No longer a minor: false once, and no more looks.
            if (reported() == true) report(false)
            return
        }
        val answer = fixAnswer() ?: networkAnswer(now)
        if (answer != null) prefs().edit().putBoolean(KEY_ANSWER, answer).putLong(KEY_CHECKED_AT, now).apply()
        val current = lastAnswer() ?: false
        if (reported() != current) report(current)
        // The kinds turned on, from wherever the minor turned them on (the web too).
        if (current && now - prefs().getLong(KEY_KINDS_AT, 0L) !in 0 until KINDS_EVERY_MS) refreshKinds()
    }

    /** The newest own fix, when under 24 hours old, against the boundary; null without one. */
    private fun fixAnswer(): Boolean? {
        val fix = newestFix()?.takeIf { it.ageMs in 0 until FIX_MAX_AGE_MS } ?: return null
        return rule()?.inVermont(fix.lat, fix.lon)
    }

    /** The region Worker's answer, at most every 30 minutes; null when not asked now or with no answer. */
    private suspend fun networkAnswer(now: Long): Boolean? {
        val last = prefs().getLong(KEY_NETWORK_AT, 0L)
        if (last != 0L && now - last in 0 until NETWORK_EVERY_MS) return null
        prefs().edit().putLong(KEY_NETWORK_AT, now).apply()
        return askRegion()
    }

    /** What this session's push rows were last told, or null: nothing yet, or another session's. */
    private fun reported(): Boolean? {
        val p = prefs()
        val session = sessionId() ?: return null
        if (p.getString(KEY_REPORTED_SESSION, null) != session || !p.contains(KEY_REPORTED)) return null
        return p.getBoolean(KEY_REPORTED, false)
    }

    private suspend fun report(value: Boolean) {
        val session = sessionId() ?: return
        val p = prefs()
        val now = clock()
        // Refused a moment ago: not asked again with every upload.
        val attempt = "$session:$value"
        if (p.getString(KEY_REFUSED, null) == attempt && now - p.getLong(KEY_REFUSED_AT, 0L) in 0 until NETWORK_EVERY_MS) return
        val response = tracksApi.patchDeviceBySession(session, PatchDeviceBySessionRequest(vermont = value))
        when {
            // 404: no push row for this session, and its registration will carry the answer.
            response.isSuccessful || response.code() == 404 -> remember(session, value)
            else -> p.edit().putString(KEY_REFUSED, attempt).putLong(KEY_REFUSED_AT, now).apply()
        }
    }

    /** A registration carried [value] for this session: no PATCH is owed for it. */
    fun registered(value: Boolean?) {
        val session = sessionId() ?: return
        if (value != null) remember(session, value)
    }

    private fun remember(session: String, value: Boolean) {
        prefs().edit().putString(KEY_REPORTED_SESSION, session).putBoolean(KEY_REPORTED, value).apply()
    }

    private fun sessionId(): String? = JwtClaims.sessionId(sessionManager.getAccessToken())

    // ---- The kinds the minor turned on, and the gate ----

    /** The kinds turned on, as the server last said, for the account signed in; none when not known. */
    fun kindsOn(): Set<String> {
        val p = prefs()
        val account = AccountIds.canonical(sessionManager.getUserId()) ?: return emptySet()
        if (p.getString(KEY_KINDS_ACCOUNT, null) != account) return emptySet()
        return p.getStringSet(KEY_KINDS, emptySet()).orEmpty().toSet()
    }

    /** Keeps the kinds the server says are on (`minor_pushes_on`), for the account signed in. */
    fun keepKindsOn(kinds: Collection<String>) {
        val account = AccountIds.canonical(sessionManager.getUserId()) ?: return
        prefs().edit()
            .putString(KEY_KINDS_ACCOUNT, account)
            .putStringSet(KEY_KINDS, kinds.toSet())
            .putLong(KEY_KINDS_AT, clock())
            .apply()
    }

    /** The kinds the server has on now, kept; null when it can't say (offline, or a server without them). */
    suspend fun refreshKinds(): Set<String>? {
        val kinds = kindsIn(tracksApi.getNotificationPreferences().takeIf { it.isSuccessful }?.body()?.data)
            ?: return null
        keepKindsOn(kinds)
        return kinds
    }

    /**
     * Turns [kind] on or off (`PUT` replaces the whole list, so it is read first), and keeps the new list. Turning
     * a kind on is the minor's own choice; nothing in this app turns one on otherwise.
     */
    suspend fun setKind(kind: String, on: Boolean): Result<Set<String>> = settingKinds.withLock {
        try {
            val current = refreshKinds() ?: throw IllegalStateException("kinds not read")
            val next = if (on) current + kind else current - kind
            val put = tracksApi.updateNotificationPreferences(mapOf(KINDS_FIELD to next.toList()))
            if (!put.isSuccessful) throw IllegalStateException("HTTP ${put.code()}")
            // The list sent is the list now: a PUT replaces it.
            keepKindsOn(next)
            Result.success(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** One change of the kinds at a time: each reads the list the one before it wrote. */
    private val settingKinds = Mutex()

    /**
     * Whether this app holds back a notification of [kind] it would post now: a minor whose phone is in Vermont, in
     * [00:00, 06:01) America/New_York or with that kind off. The ongoing sharing notification never asks.
     */
    fun holds(kind: String, nowMs: Long = clock()): Boolean =
        inVermont() && (VermontNight.holds(nowMs) || kind !in kindsOn())

    // ---- The once-only line ----

    /**
     * Whether setting up a feature that needs [kind] may say, once, that it is off ("Alerts need notifications on."):
     * a minor whose phone is in Vermont, that kind off, and not said before for it on this phone.
     */
    fun lineDue(kind: String): Boolean = inVermont() && kind !in kindsOn() && !prefs().getBoolean(KEY_LINE + kind, false)

    /** The line for [kind] was shown: never again on this phone, whatever the answer. */
    fun lineShown(kind: String) {
        prefs().edit().putBoolean(KEY_LINE + kind, true).apply()
    }

    /** A position this phone took, and how long ago. */
    data class Fix(val lat: Double, val lon: Double, val ageMs: Long)

    companion object {
        private const val TAG = "VermontStatus"
        internal const val PREFS = "vermont_status"
        private const val KEY_ANSWER = "answer"
        private const val KEY_CHECKED_AT = "checked_at"
        private const val KEY_NETWORK_AT = "network_at"
        private const val KEY_REPORTED = "reported"
        private const val KEY_REPORTED_SESSION = "reported_session"
        private const val KEY_REFUSED = "refused"
        private const val KEY_REFUSED_AT = "refused_at"
        private const val KEY_KINDS = "kinds_on"
        private const val KEY_KINDS_ACCOUNT = "kinds_on_account"
        private const val KEY_KINDS_AT = "kinds_on_at"
        private const val KEY_LINE = "line_shown_"

        /** The preferences field: the kinds turned on. */
        internal const val KINDS_FIELD = "minor_pushes_on"

        internal const val FIX_MAX_AGE_MS = 24L * 60 * 60 * 1000
        internal const val NETWORK_EVERY_MS = 30L * 60 * 1000
        internal const val KINDS_EVERY_MS = 30L * 60 * 1000

        /** The kinds a preferences answer names, or null when it names none (a server without them). */
        internal fun kindsIn(data: Map<String, Any?>?): Set<String>? =
            (data?.get(KINDS_FIELD) as? List<*>)?.filterIsInstance<String>()?.toSet()

        /**
         * At sign-out: the answer, what was reported and the kinds go with the account. Whether the once-only line was
         * shown stays: it is never shown again on this phone.
         */
        fun forget(context: Context) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val editor = p.edit()
            p.all.keys.filterNot { it.startsWith(KEY_LINE) }.forEach(editor::remove)
            editor.apply()
        }

        private fun assetRule(context: Context): () -> VermontRule? {
            var cached: VermontRule? = null
            return {
                cached ?: runCatching {
                    context.assets.open(VermontRule.ASSET).use { VermontRule.parse(it.readBytes().decodeToString()) }
                }.getOrNull()?.also { cached = it }
            }
        }

        /** `GET {region}/v1/vermont`, with no credential or identifier: `{"vermont": true|false}`. */
        private fun regionAsker(plainClient: OkHttpClient): suspend () -> Boolean? {
            val client by lazy { plainClient.newBuilder().callTimeout(10, TimeUnit.SECONDS).build() }
            return {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val request = Request.Builder().url(BuildConfig.REGION_BASE_URL.trimEnd('/') + "/v1/vermont").build()
                        client.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) return@use null
                            com.google.gson.JsonParser.parseString(response.body.string()).asJsonObject.get("vermont")
                                ?.takeIf { it.isJsonPrimitive }?.asBoolean
                        }
                    }.getOrNull()
                }
            }
        }
    }
}
