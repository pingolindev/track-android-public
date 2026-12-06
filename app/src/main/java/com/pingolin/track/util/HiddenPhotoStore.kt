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

import android.content.Context
import android.content.SharedPreferences

/**
 * "Hide photo": the people whose picture this account doesn't want to see on this phone, in every circle.
 *
 * Kept per viewing account as "{owner}|{member}", both canonical ([AccountIds]), with the time it was set.
 * Like [MemberVerificationStore] it stays across a sign-out of the same account, goes when a different
 * account signs in ([keepOnly]) and with the account's erasure ([forget]), and is encrypted at rest: whom
 * somebody hides is nobody else's to read.
 */
object HiddenPhotoStore {
    private const val STORE = "hidden photos"
    private const val FILE_NAME = "member_hidden_photo"

    @Volatile
    private var opened: SharedPreferences? = null

    /** The account whose entries under another spelling of its id were moved to its canonical id. */
    @Volatile
    private var adopted: String? = null

    /** Tests swap in plain preferences: EncryptedSharedPreferences needs the Android Keystore. */
    @Volatile
    internal var prefsFor: (Context) -> SharedPreferences = { context ->
        opened ?: synchronized(this) {
            opened ?: SecurePrefs.open(context.applicationContext, FILE_NAME).also { opened = it }
        }
    }
        set(value) {
            field = value
            adopted = null
        }

    private fun prefs(context: Context, ownerUserId: String): SharedPreferences {
        if (adopted != ownerUserId) synchronized(this) {
            if (adopted != ownerUserId && AccountEntries.adopt({ prefsFor(context) }, ownerUserId, STORE)) adopted = ownerUserId
        }
        return prefsFor(context)
    }

    private fun key(ownerUserId: String, userId: String) = "$ownerUserId|${AccountIds.storeKey(userId)}"

    /** The members whose picture [ownerUserId] hides; null while that can't be read. */
    fun hidden(context: Context, ownerUserId: String): Set<String>? = runCatching {
        prefs(context, ownerUserId).all.keys
            .filter { '|' in it && AccountEntries.ownerOf(it) == ownerUserId }
            .mapTo(mutableSetOf()) { it.substringAfter('|') }
    }.getOrNull()

    /** Hide [userId]'s picture from [ownerUserId], or show it again. */
    fun setHidden(context: Context, ownerUserId: String, userId: String, hide: Boolean, nowMs: Long) {
        runCatching {
            prefs(context, ownerUserId).edit().apply {
                if (hide) putLong(key(ownerUserId, userId), nowMs) else remove(key(ownerUserId, userId))
            }.apply()
        }
    }

    /** Drop every entry that isn't [ownerUserId]'s, under any spelling of its id (another account signed in). */
    fun keepOnly(context: Context, ownerUserId: String) {
        AccountEntries.keepOnly({ prefsFor(context) }, ownerUserId, STORE)
    }

    /** Drop [ownerUserId]'s entries, under any spelling of its id (their account was deleted). */
    fun forget(context: Context, ownerUserId: String) {
        runCatching {
            val prefs = prefsFor(context)
            val doomed = prefs.all.keys.filter { AccountEntries.isOwners(it, ownerUserId) }
            if (doomed.isNotEmpty()) prefs.edit().apply { doomed.forEach { remove(it) } }.apply()
        }
    }
}
