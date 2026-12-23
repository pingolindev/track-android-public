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

package com.pingolin.track.domain.privacyzones

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.pingolin.track.util.AccountEntries
import com.pingolin.track.util.SecurePrefs
import com.pingolin.track.util.StoreUnreadable

/**
 * This phone's copy of the account's privacy zones, as last read or saved: what the lock uses between syncs and
 * offline. [highest] is the highest revision this phone has seen under the personal key in use, so a server that
 * hands an older list back is not believed. It can be below [revision]: a list under a key the account has replaced
 * doesn't raise it (PrivacyZoneRepository). Per account, in its own encrypted file (zone centres say where someone
 * lives or goes).
 */
data class StoredPrivacyZones(val revision: Long, val highest: Long, val zones: List<PrivacyZone>)

interface PrivacyZoneStore {
    /** This account's copy; null when none (never read here since sign-in) or the file doesn't read. */
    fun read(): StoredPrivacyZones?

    fun write(stored: StoredPrivacyZones)

    /** Sign-out and erasure: every account's copy goes. */
    fun wipeAll()
}

class SecurePrefsPrivacyZoneStore(
    private val context: Context,
    private val ownerUserId: () -> String?,
    /** Tests pass plain preferences: EncryptedSharedPreferences needs the Android Keystore. */
    private val prefsProvider: (Context) -> SharedPreferences = { SecurePrefs.open(it, FILE_NAME) },
) : PrivacyZoneStore {

    private val prefs by lazy { prefsProvider(context) }

    private val account = AccountEntries.Owner(STORE, { prefs }, ownerUserId)

    private fun key(): String? = account.get()?.let { "$it|zones" }

    override fun read(): StoredPrivacyZones? {
        val key = key() ?: return null
        val line = try {
            StoreUnreadable.reading(STORE) { prefs.getString(key, null) }
        } catch (e: StoreUnreadable) {
            Log.w(TAG, "${e.message}: the zones on this phone don't read")
            null
        } ?: return null
        val parts = line.split('\t', limit = 2)
        if (parts.size != 2) return null
        val highest = parts[0].toLongOrNull() ?: return null
        // Revision 0 is "none was ever saved", stored so it counts as read; the codec wants 1 and up.
        if (parts[1] == EMPTY) return StoredPrivacyZones(0, highest, emptyList())
        val list = PrivacyZoneCodec.decode(parts[1]) ?: return null
        return StoredPrivacyZones(list.revision, highest, list.zones)
    }

    override fun write(stored: StoredPrivacyZones) {
        val key = key() ?: return
        val body = if (stored.revision == 0L) EMPTY else PrivacyZoneCodec.encode(PrivacyZoneList(stored.revision, stored.zones))
        runCatching {
            prefs.all
            prefs.edit().putString(key, "${stored.highest}\t$body").commit()
        }.onFailure { Log.w(TAG, "$STORE not written: ${it.javaClass.simpleName}") }
    }

    override fun wipeAll() {
        AccountEntries.wipe(context, { prefs }, FILE_NAME)
    }

    companion object {
        private const val TAG = "PrivacyZoneStore"
        private const val STORE = "privacy zones"
        const val FILE_NAME = "privacy_zones"
        private const val EMPTY = "-"
    }
}
