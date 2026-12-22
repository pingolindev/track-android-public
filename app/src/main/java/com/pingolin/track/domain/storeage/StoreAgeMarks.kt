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

import android.content.Context
import android.util.Log
import com.pingolin.track.util.AccountIds
import java.io.File

/**
 * What this phone keeps of the store checks: the "launched before" mark (T1) and the time of
 * the last ask (T3). Both in files of their own in noBackupFilesDir, so a restore onto another phone brings neither
 * back and that phone asks at its first launch.
 *
 * And marks that say nothing of an answer:
 *  - the younger-age hold, while its screen is up: the account it holds, never the store's group (the
 *    screen asks the store again for its words). It goes when the person changes the group, signs out, or an answer
 *    says the same or older.
 *  - the significant-change hold: the change a parent hasn't approved, and nothing else. It is the Google
 *    account's consent, so it holds whoever is signed in, a sign-out leaves it, and it goes only when Play's
 *    approval reaches that change or the person is no longer supervised.
 *  Either holds the app (SessionManager.isHeldBack): no sharing, boot restart, push wake or worker.
 *  - whether this install's store install id was kept for an account ([InstallSent]): never the id.
 */
class StoreAgeMarks(private val dir: () -> File) {

    /** Why the app is held, for [accountId] (canonical). [changeId]: the significant change, for [Kind.CHANGE] only. */
    data class Hold(val accountId: String, val kind: Kind, val changeId: String? = null) {
        enum class Kind(val wire: String) {
            /** The store's group is younger than the account's. */
            YOUNGER("younger"),

            /** A parent hasn't approved a significant change. */
            CHANGE("change"),
        }

        override fun toString(): String = "Hold(${kind.wire})"
    }

    /** What became of this install's store install id for an account, while `/auth/me` wants it. */
    enum class InstallSent(val wire: String) {
        /** Auth kept it. */
        KEPT("kept"),

        /** The one extra ask for it was made, and nothing was kept: the next check (T1 to T3) sends it. */
        TRIED("tried"),
    }

    private fun file(name: String): File = File(dir(), name)

    /** T1: whether this install has been launched before. A look that fails reads as no: the store is asked. */
    fun launchedBefore(): Boolean = runCatching { file(LAUNCHED).exists() }.getOrDefault(false)

    fun markLaunched() {
        runCatching { file(LAUNCHED).let { it.exists() || it.createNewFile() } }
            .onFailure { Log.w(TAG, "The first-launch mark wasn't written: ${it.javaClass.simpleName}") }
    }

    /** When this phone last asked the store, or null: never, or a file that doesn't read. */
    fun lastAskAtMs(): Long? = runCatching { file(LAST_ASK).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() }.getOrNull()

    fun setLastAskAtMs(atMs: Long) {
        runCatching { write(file(LAST_ASK), atMs.toString()) }
            .onFailure { Log.w(TAG, "The last ask wasn't written: ${it.javaClass.simpleName}") }
    }

    /** Forgets the last ask: the next foreground asks again (the dev scenarios' "ask now"). */
    fun forgetLastAsk() {
        runCatching { file(LAST_ASK).delete() }
    }

    /** The account the younger-age screen holds, and the change awaiting a parent: read once, then kept here. */
    private class Holds(val younger: String?, val change: String?)

    @Volatile
    private var holds: Holds? = null

    private fun holds(): Holds {
        holds?.let { return it }
        synchronized(this) {
            holds?.let { return it }
            val line = runCatching { file(HOLD).takeIf { it.exists() }?.readText() }.getOrNull()
            val held = line?.let(::decode)
            var change = runCatching { file(CHANGE_HOLD).takeIf { it.exists() }?.readText()?.let(::decodeChange) }.getOrNull()
            if (held?.kind == Hold.Kind.CHANGE) {
                // A change held in the younger-age file, where an earlier build put it: moved to its own file.
                change = change ?: held.changeId
                change?.let { id -> runCatching { write(file(CHANGE_HOLD), encodeChange(id)) } }
                runCatching { file(HOLD).delete() }
            }
            val younger = held?.takeIf { it.kind == Hold.Kind.YOUNGER }?.accountId
            return Holds(younger, change).also { holds = it }
        }
    }

    /** The account the younger-age screen holds, or null. */
    fun youngerHold(): String? = holds().younger

    /** The significant change a parent hasn't approved, or null. It holds whoever is signed in. */
    fun changeHold(): String? = holds().change

    /**
     * What holds [accountId]'s account: the younger-age screen first (the account is set right before anything
     * else), then a change awaiting a parent. Null: nothing, or nobody signed in.
     */
    fun holdFor(accountId: String?): Hold? {
        val account = AccountIds.canonical(accountId) ?: return null
        val now = holds()
        if (now.younger != null && AccountIds.same(now.younger, account)) return Hold(account, Hold.Kind.YOUNGER)
        return now.change?.let { Hold(account, Hold.Kind.CHANGE, it) }
    }

    fun holdYounger(accountId: String) {
        val account = AccountIds.canonical(accountId) ?: return
        synchronized(this) {
            val now = holds()
            if (now.younger == account) return
            runCatching { write(file(HOLD), encode(Hold(account, Hold.Kind.YOUNGER))) }
                .onFailure { Log.w(TAG, "The hold wasn't written: ${it.javaClass.simpleName}") }
            holds = Holds(account, now.change)
        }
    }

    /** The younger-age hold goes (the group changed, a sign-out, or an answer the same or older). */
    fun releaseYounger() {
        synchronized(this) {
            val now = holds()
            runCatching { file(HOLD).delete() }
            holds = Holds(null, now.change)
        }
    }

    fun holdChange(changeId: String) {
        val id = changeId.trim().takeIf { it.isNotEmpty() && '\t' !in it && '\n' !in it } ?: return
        synchronized(this) {
            val now = holds()
            if (now.change == id) return
            runCatching { write(file(CHANGE_HOLD), encodeChange(id)) }
                .onFailure { Log.w(TAG, "The change hold wasn't written: ${it.javaClass.simpleName}") }
            holds = Holds(now.younger, id)
        }
    }

    /** The significant-change hold goes: Play's approval reached the change, or the person is no longer supervised. */
    fun releaseChange() {
        synchronized(this) {
            val now = holds()
            runCatching { file(CHANGE_HOLD).delete() }
            holds = Holds(now.younger, null)
        }
    }

    /** What became of the install id for [accountId] on this install, or null: nothing yet. */
    fun installSent(accountId: String?): InstallSent? {
        val account = AccountIds.canonical(accountId) ?: return null
        val parts = runCatching { file(INSTALL).takeIf { it.exists() }?.readText()?.trim()?.split('\t') }.getOrNull() ?: return null
        if (parts.size != 2 || AccountIds.canonical(parts[0]) != account) return null
        return InstallSent.entries.firstOrNull { it.wire == parts[1] }
    }

    fun setInstallSent(accountId: String, sent: InstallSent) {
        val account = AccountIds.canonical(accountId) ?: return
        if (installSent(account) == sent) return
        runCatching { write(file(INSTALL), "$account\t${sent.wire}") }
            .onFailure { Log.w(TAG, "The install mark wasn't written: ${it.javaClass.simpleName}") }
    }

    fun clearInstallSent() {
        runCatching { file(INSTALL).delete() }
    }

    /** Whole, or not at all: a new file renamed over the old one. */
    private fun write(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".new")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            error("rename failed")
        }
    }

    companion object {
        private const val TAG = "StoreAgeMarks"
        internal const val LAUNCHED = "store_age_launched"
        internal const val LAST_ASK = "store_age_last_ask"
        internal const val HOLD = "store_age_hold"
        internal const val CHANGE_HOLD = "store_age_change_hold"
        internal const val INSTALL = "store_age_install_sent"
        private const val VERSION = "1"

        internal fun encode(hold: Hold): String =
            listOfNotNull(VERSION, hold.accountId, hold.kind.wire, hold.changeId).joinToString("\t")

        internal fun encodeChange(changeId: String): String = "$VERSION\t$changeId"

        internal fun decodeChange(line: String): String? {
            val parts = line.trim().split('\t')
            if (parts.size != 2 || parts[0] != VERSION) return null
            return parts[1].takeIf { it.isNotBlank() }
        }

        internal fun decode(line: String): Hold? {
            val parts = line.trim().split('\t')
            if (parts.size !in 3..4 || parts[0] != VERSION) return null
            val account = AccountIds.canonical(parts[1]) ?: return null
            return when (Hold.Kind.entries.firstOrNull { it.wire == parts[2] }) {
                Hold.Kind.YOUNGER -> Hold(account, Hold.Kind.YOUNGER).takeIf { parts.size == 3 }
                Hold.Kind.CHANGE -> parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { Hold(account, Hold.Kind.CHANGE, it) }
                null -> null
            }
        }

        @Volatile
        private var shared: StoreAgeMarks? = null

        /** The process's one copy, in noBackupFilesDir: the checks and SessionManager read the same hold. */
        fun of(context: Context): StoreAgeMarks = shared ?: synchronized(this) {
            shared ?: StoreAgeMarks { context.applicationContext.noBackupFilesDir }.also { shared = it }
        }
    }
}
