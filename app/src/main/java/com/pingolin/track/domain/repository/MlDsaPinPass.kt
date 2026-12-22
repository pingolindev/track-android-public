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
import uniffi.pingolin_mobile.PqOnlyKeep
import uniffi.pingolin_mobile.PqOnlyKept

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
 *
 * The same pass keeps members' post-quantum-only statements. The
 * roster says, cheaply, which members have made one; for one
 * of them whose statement this device has not kept, the same list is asked for, under the same
 * hourly limit, and the statement goes through the SDK's keepMemberPqOnly, which keeps it only
 * when it verifies under the keys pinned for the member, the ML-DSA key just pinned included. The
 * roster's word is only the reason to ask: a member it does not name loses nothing that was kept,
 * and the writers' rule (CopyRule) acts on a kept statement.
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
        /** Members whose post-quantum-only statement was verified and kept on this run. */
        val keptOnly: List<String> = emptyList(),
        /** Members listed with such a statement that was not kept, with what came of it. */
        val notKept: List<Pair<String, String>> = emptyList(),
    )

    /**
     * What this device has kept about a member as pinned in the circle. A read that fails is
     * "cannot say", never "nothing kept": only NONE lets a statement be asked for and kept.
     */
    private fun kept(circleId: String, userId: String): PqOnlyKept =
        runCatching { cryptoManager.memberPqOnly(circleId, userId) }.getOrDefault(PqOnlyKept.UNREADABLE)

    /**
     * Pins the ML-DSA keys of [members] (canonical ids, this account left out) of [circleId], and
     * keeps the post-quantum-only statements of those among them the roster named ([saidPqOnly],
     * canonical ids) that are not kept yet.
     */
    suspend fun run(circleId: String, members: List<String>, saidPqOnly: Set<String> = emptySet()): Outcome {
        val missing = members.filter { runCatching { cryptoManager.pinnedMldsaKey(circleId, it) }.getOrNull() == null }.toSet()
        val unkept = saidPqOnly.filter { it in members && kept(circleId, it) == PqOnlyKept.NONE }
        if (missing.isEmpty() && unkept.isEmpty()) return Outcome(asked = false)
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
        val keptOnly = mutableListOf<String>(); val notKept = mutableListOf<Pair<String, String>>()
        for (m in listed) {
            if (m.userId in missing) pinOne(circleId, m, pinned, matched, changed, refused)
            // After the pin: a statement is verified under the ML-DSA key pinned for the member,
            // so one pinned a line above counts. Kept for any listed member of this pass who has
            // made one and has none kept here, whether or not the roster named them.
            val signature = m.pqOnlySignature ?: continue
            val statementMldsa = m.pqOnlyMldsaSignature ?: continue
            if (m.userId !in members || kept(circleId, m.userId) != PqOnlyKept.NONE) continue
            try {
                when (val outcome = cryptoManager.keepMemberPqOnly(circleId, m.userId, signature, statementMldsa)) {
                    PqOnlyKeep.KEPT, PqOnlyKeep.ALREADY -> keptOnly += m.userId
                    else -> {
                        notKept += m.userId to outcome.name
                        Log.w(TAG, "Post-quantum-only statement of ${m.userId} in $circleId not kept (${outcome.name})")
                    }
                }
            } catch (e: Exception) {
                notKept += m.userId to "error"
                Log.w(TAG, "Post-quantum-only statement of ${m.userId} in $circleId not kept (${e.javaClass.simpleName})")
            }
        }
        return Outcome(
            asked = true, pinned = pinned, matched = matched, changed = changed, refused = refused,
            keptOnly = keptOnly, notKept = notKept,
        )
    }

    /** One listed member's ML-DSA key through the SDK's pinMemberMldsaKey, recorded in the lists. */
    private fun pinOne(
        circleId: String,
        m: com.pingolin.track.data.remote.dto.MemberPublicKeyResponse,
        pinned: MutableList<String>,
        matched: MutableList<String>,
        changed: MutableList<String>,
        refused: MutableList<String>,
    ) {
        val signing = m.signingPublicKey ?: return
        val kem = m.kemPublicKey ?: return
        val mldsa = m.mldsaPublicKey ?: return
        val ed25519 = m.pqKeysSignature ?: return
        val mldsaSignature = m.pqKeysMldsaSignature ?: return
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

    companion object {
        private const val TAG = "MlDsaPinPass"
        const val ASK_INTERVAL_MS = 60L * 60 * 1000
    }
}
