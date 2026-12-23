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
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.CircleKeyBundleResponse
import com.pingolin.track.util.ServerTime
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.hasKeyInUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.RetiredCopyKeep
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The personal keys this account has replaced, kept on this phone to read with.
 *
 * An account's devices replace its personal key by themselves, and what was sealed under the one before is not sealed
 * again: the account's places, its privacy zones, its own history, its picture's key. A phone that held that key keeps it.
 * One that signs in later is handed the new key alone and could open none of it. The server lists the replaced copies, and
 * the SDK checks each one and keeps its key (`keepRetiredPersonalCopy`).
 *
 * One pass over that list is enough in a process, for as long as nothing it depended on changes ([Basis]). Only a pass
 * that came to the end of the list counts. No answer, an answer that isn't the list, or a phone that is behind on the
 * account's current key says nothing about the copies: the pass is made again later, from a new list.
 */
internal class ReplacedPersonalKeys(
    private val tracksApi: TrackApi,
    private val cryptoManager: CryptoManager,
    private val sessionManager: SessionManager,
    /** Time since boot, in ms. */
    private val now: () -> Long,
    /** At least one key came that this phone lacked. Whoever waits in [keep] waits for this too. */
    private val onKept: suspend () -> Unit,
) {
    /**
     * Where a pass runs, with what it sets off: a caller that goes away, like a screen closing, leaves it whole, and
     * [forget] stops all of it. Tests run it on their own.
     */
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What the outcome of a pass depends on besides the list: a change in any of it is a reason to look again. */
    private data class Basis(
        val account: String,
        /** The key in use in each personal slot, by the pseudonym it gives. Each slot keeps the replaced keys for itself. */
        val keysInUse: List<String?>,
        /** A copy made for an identity from before a password reset opens once that identity is restored here. */
        val restoredIdentities: UInt,
        /** Without the account's root the server leaves out the copies that are a seal alone. */
        val sealsToo: Boolean,
        /** Counts [askAgain]. */
        val asked: Int,
    )

    /** How the last pass ended: every copy looked at when [again] is null, else when to make another. */
    private class Outcome(val basis: Basis, val again: Long?, val misses: Int)

    private enum class End {
        DONE,

        /** Offline, too slow, or a server that can't answer now. */
        NO_ANSWER,

        /** An answer that isn't the list or the record, or a phone that can't take the copies yet. */
        NOT_NOW,
    }

    /** One pass at a time; [last] is written inside it. */
    private val mutex = Mutex()

    @Volatile
    private var last: Outcome? = null

    private val asked = AtomicInteger()

    /**
     * Keep what this phone lacks, unless that is done or was tried only just now ([AGAIN_MS]). Never fails. Returns once it
     * was tried, after [PATIENCE_MS] at the latest while it goes on, or at once without [wait]. Every location send asks:
     * when it is done, that costs a comparison.
     */
    suspend fun keep(wait: Boolean = true) {
        if (dueOn() == null) return
        val pass = scope.launch { mutex.withLock { dueOn()?.let { pass(it) } } }
        if (wait) withTimeoutOrNull(PATIENCE_MS) { pass.join() }
    }

    /** Whatever the passes so far found, one under way included, the next [keep] looks again. */
    fun askAgain() {
        asked.incrementAndGet()
    }

    /** Sign-out: what is under way stops, and nothing found for this account counts for the next sign-in. */
    fun forget() {
        askAgain()
        last = null
        scope.coroutineContext.cancelChildren()
    }

    /** What a pass made now would depend on; null when none is due. */
    private fun dueOn(): Basis? {
        // A replaced key is kept beside the one in use.
        if (!cryptoManager.hasKeyInUse(LocationRepository.SELF_CIRCLE_ID)) return null
        val basis = basis() ?: return null
        val last = last?.takeIf { it.basis == basis } ?: return basis
        return basis.takeIf { last.again != null && now() >= last.again }
    }

    private fun basis(): Basis? {
        val account = runCatching { sessionManager.getUserId() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return Basis(
            account = account,
            keysInUse = listOf(LocationRepository.SELF_CIRCLE_ID, LocationRepository.SELF_CIRCLE_UUID).map { slot ->
                runCatching { cryptoManager.deriveUserPseudonym(slot, account) }.getOrNull()
            },
            restoredIdentities = runCatching { cryptoManager.previousIdentityCount() }.getOrDefault(0u),
            sealsToo = runCatching { cryptoManager.hasPqRoot() }.getOrDefault(false),
            asked = asked.get(),
        )
    }

    private suspend fun pass(basis: Basis) {
        var kept = 0
        val end = try {
            look(basis) { kept++ }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            End.NO_ANSWER
        } catch (e: Exception) {
            Log.w(TAG, "Looking at the replaced personal keys failed: ${e.javaClass.simpleName}")
            End.NOT_NOW
        }
        // Signed out meanwhile: nothing is read again for it.
        currentCoroutineContext().ensureActive()
        last = outcome(basis, end)
        if (kept > 0) {
            Log.i(TAG, "Replaced personal keys that this phone lacked: $kept, now kept to read with")
            onKept()
        }
    }

    /**
     * Each miss in a row doubles the pause. While nothing answers it stays short: the network or the server may be
     * back any moment, and a phone without its privacy zones sends circles only an own SOS's positions until then.
     */
    private fun outcome(basis: Basis, end: End): Outcome {
        val misses = if (end == End.NOT_NOW) (last?.takeIf { it.basis == basis }?.misses ?: 0) + 1 else 0
        val pause = AGAIN_MS shl (misses - 1).coerceIn(0, MAX_DOUBLINGS)
        if (end == End.NOT_NOW) Log.w(TAG, "The replaced personal keys were not all looked at; again in ${pause / 1000} s")
        return Outcome(basis, again = if (end == End.DONE) null else now() + pause, misses = misses)
    }

    /** Offer the SDK every copy on the list, the one replaced last first; [kept] is called for each key this phone lacked. */
    private suspend fun look(basis: Basis, kept: () -> Unit): End {
        val seals = 1.takeIf { basis.sealsToo }
        val copies = dataOf { tracksApi.listRetiredSelfKeys(seals) } ?: return End.NOT_NOW
        if (copies.isEmpty()) return End.DONE
        // Asked for after the list: a key that is on record again by now is not a replaced one.
        val recorded = dataOf { tracksApi.getSelfKey(seals) }?.userPseudonym ?: return End.NOT_NOW
        var all = true
        var unusable = 0
        cryptoManager.beginBulkKeyImport()
        try {
            for (copy in copies.sortedByDescending { replacedAt(it) }) {
                currentCoroutineContext().ensureActive()
                when (offer(basis.account, copy, recorded)) {
                    RetiredCopyKeep.ADDED -> kept()
                    RetiredCopyKeep.ALREADY_HELD -> Unit
                    RetiredCopyKeep.CANNOT_OPEN, RetiredCopyKeep.REFUSED -> unusable++
                    // This phone doesn't hold the key on record yet, and then no copy is taken.
                    RetiredCopyKeep.NOT_YET -> return End.NOT_NOW
                    null -> all = false
                }
            }
        } finally {
            runCatching { cryptoManager.endBulkKeyImport() }
        }
        if (unusable > 0) Log.w(TAG, "$unusable of ${copies.size} replaced personal keys can't be used here")
        return if (all) End.DONE else End.NOT_NOW
    }

    /** Null when the SDK failed on this copy: the others are offered all the same. */
    private fun offer(account: String, copy: CircleKeyBundleResponse, recorded: String): RetiredCopyKeep? = try {
        cryptoManager.keepRetiredPersonalCopy(
            userId = account,
            // Both empty for a copy that is a seal alone.
            encryptedKey = copy.encryptedCircleKey?.let { "${it.nonce}${it.ciphertext}" }.orEmpty(),
            senderPublicKey = copy.ephemeralPublicKey.orEmpty(),
            keyVersion = copy.keyVersion,
            wrapSignatureHex = copy.wrapSignature,
            pqWrapHex = copy.pqWrap,
            pqWrapSignatureHex = copy.pqWrapSignature,
            pqWrapSignatureMldsaHex = copy.pqWrapSignatureMldsa,
            retiredAt = replacedAt(copy),
            recordedPseudonym = recorded,
        )
    } catch (e: Exception) {
        Log.w(TAG, "A replaced personal key was not looked at: ${e.javaClass.simpleName}")
        null
    }

    /** In unix seconds. A copy whose time doesn't read counts as the oldest one; it is never left out for that. */
    private fun replacedAt(copy: CircleKeyBundleResponse): Long = (ServerTime.epochMs(copy.retiredAt) ?: 0L) / 1000

    /** What the server answered with. Null for an answer without it, which is not "there is none". */
    private suspend fun <T> dataOf(request: suspend () -> Response<ApiResponse<T>>): T? {
        val response = withTimeoutOrNull(PATIENCE_MS) { request() } ?: throw InterruptedIOException("no answer in time")
        val body = response.body()
        if (response.isSuccessful && body?.success == true && body.data != null) return body.data
        val code = response.code()
        Log.w(TAG, "The replaced personal keys were not read: HTTP $code")
        if (code == 429 || code >= 500) throw IOException("the server can't answer now")
        return null
    }

    companion object {
        private const val TAG = "ReplacedPersonalKeys"

        /** The pause before another pass. Each miss in a row after the first doubles it, up to 32 minutes. */
        internal const val AGAIN_MS = 60_000L
        private const val MAX_DOUBLINGS = 5

        /** The longest wait for one answer, and the longest a caller waits for a whole pass: it can be a location send. */
        private const val PATIENCE_MS = 15_000L
    }
}
