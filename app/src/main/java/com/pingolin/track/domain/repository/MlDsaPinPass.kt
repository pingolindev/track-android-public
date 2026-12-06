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

package com.pingolin.track.domain.repository

import android.util.Log
import com.pingolin.track.data.remote.api.TrackApi
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MlDsaPinState

/**
 * The pass that pins a circle's confirmed members' ML-DSA keys (post-quantum signatures),
 * after the roster pass pinned their classical keys.
 *
 * It asks for the members' account statements only when someone just pinned has no ML-DSA key
 * pinned yet, and at most once an hour per circle in a process (a member who never published one
 * would otherwise be asked about on every pass): member-public-keys with include_mldsa=1 is about
 * 10 KB of hex a member. Each key goes through the SDK's pinMemberMldsaKey, which takes it only
 * beside a matching classical pin and only when the statement verifies with the pinned signing
 * key. Nothing here fails the roster pass: a refusal or a failure waits for the next one.
 */
class MlDsaPinPass(
    private val tracksApi: TrackApi,
    private val cryptoManager: CryptoManager,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val asked = HashMap<String, Long>()

    /** What one run did, for the log and the tests. */
    data class Outcome(
        val asked: Boolean,
        val pinned: List<String> = emptyList(),
        val matched: List<String> = emptyList(),
        /** Another key than the one pinned: refused, the pinned key stays. */
        val changed: List<String> = emptyList(),
        val refused: List<String> = emptyList(),
    )

    /** Pins the ML-DSA keys of [members] (canonical ids, this account left out) of [circleId]. */
    suspend fun run(circleId: String, members: List<String>): Outcome {
        val missing = members.filter { runCatching { cryptoManager.pinnedMldsaKey(circleId, it) }.getOrNull() == null }.toSet()
        if (missing.isEmpty()) return Outcome(asked = false)
        synchronized(asked) {
            val last = asked[circleId]
            if (last != null && now() - last < ASK_INTERVAL_MS) return Outcome(asked = false)
            asked[circleId] = now()
        }
        val listed = try {
            tracksApi.getMemberPublicKeysWithMldsa(circleId).body()?.data
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (listed == null) {
            Log.w(TAG, "Members' ML-DSA keys not read for $circleId")
            return Outcome(asked = true)
        }
        val pinned = mutableListOf<String>(); val matched = mutableListOf<String>()
        val changed = mutableListOf<String>(); val refused = mutableListOf<String>()
        for (m in listed) {
            if (m.userId !in missing) continue
            val signing = m.signingPublicKey ?: continue
            val kem = m.kemPublicKey ?: continue
            val mldsa = m.mldsaPublicKey ?: continue
            val ed25519 = m.pqKeysSignature ?: continue
            val mldsaSignature = m.pqKeysMldsaSignature ?: continue
            try {
                when (cryptoManager.pinMemberMldsaKey(circleId, m.userId, m.sharingPublicKey, signing, kem, mldsa, ed25519, mldsaSignature)) {
                    MlDsaPinState.NEW_PINNING -> pinned += m.userId
                    MlDsaPinState.MATCHED -> matched += m.userId
                    MlDsaPinState.CHANGED -> {
                        changed += m.userId
                        Log.w(TAG, "${m.userId}'s ML-DSA key in $circleId differs from the one pinned; the pinned one stays")
                    }
                }
            } catch (e: Exception) {
                refused += m.userId
                Log.w(TAG, "ML-DSA key of ${m.userId} in $circleId not pinned (${e.javaClass.simpleName})")
            }
        }
        return Outcome(asked = true, pinned = pinned, matched = matched, changed = changed, refused = refused)
    }

    companion object {
        private const val TAG = "MlDsaPinPass"
        const val ASK_INTERVAL_MS = 60L * 60 * 1000
    }
}
