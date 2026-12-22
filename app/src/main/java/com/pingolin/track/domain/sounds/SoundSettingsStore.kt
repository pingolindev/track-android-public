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

package com.pingolin.track.domain.sounds

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pingolin.track.util.AccountEntries
import com.pingolin.track.util.SecurePrefs
import com.pingolin.track.util.StoreUnreadable

/**
 * The account's sound choices on this phone: which sound a kind of alert, a circle
 * and a person get, in the rule's own format, `{"v":1,"owner":<account>,"types":{},"circles":{},"people":{}}`.
 *
 * Kept on this phone only, in its own encrypted file: never sent, synced, logged or exported. It holds other people's
 * ids, so every sign-out deletes it (AuthRepository.clearLocalData). A file written for another account reads as
 * none ([SoundRule.usable]).
 */
interface SoundSettingsStore {
    /** The settings as the rule reads them; null when there are none for this account. */
    fun read(): JsonObject?

    /** [kind]'s own choice: "default", "silent" or a routine sound. */
    fun typeChoice(kind: String): String = SoundRule.typeChoice(read(), kind)

    /** [circleId]'s choice ("silent" or a routine sound), or null to follow the kinds'. */
    fun circleChoice(circleId: String): String? = choice("circles", circleId)

    /** [personId]'s choice ("silent" or a routine sound), or null to follow the circle's and the kinds'. */
    fun personChoice(personId: String): String? = choice("people", personId)

    private fun choice(table: String, id: String): String? {
        val key = SoundRule.canonical(id) ?: return null
        val value = read()?.get(table)?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        return value?.takeIf { it == SoundRule.SILENT || it in SoundRule.ROUTINE }
    }

    /** Sets [kind]'s choice; false when the value isn't one it may take or nothing was written. */
    fun setType(kind: String, value: String): Boolean

    /** Sets [circleId]'s choice, or clears it with null. */
    fun setCircle(circleId: String, value: String?): Boolean

    /** Sets [personId]'s choice, or clears it with null. */
    fun setPerson(personId: String, value: String?): Boolean

    /**
     * After a whole circle list: keeps only [circles]' choices, and [people]'s, or every person's when [people] is null
     * (SoundSettingsPrune).
     */
    fun keepOnly(circles: Set<String>, people: Set<String>?)

    /** Sign-out and erasure: the file goes. */
    fun wipe()

    companion object {
        /** The most circles and people kept; a choice past them isn't written. */
        const val MAX_CIRCLES = 500
        const val MAX_PEOPLE = 2_000
    }
}

class SecurePrefsSoundSettingsStore(
    private val context: Context,
    private val ownerUserId: () -> String?,
    /** Tests pass plain preferences: EncryptedSharedPreferences needs the Android Keystore. */
    private val prefsProvider: (Context) -> SharedPreferences = { SecurePrefs.open(it, FILE_NAME) },
) : SoundSettingsStore {

    private val prefs by lazy { prefsProvider(context) }

    override fun read(): JsonObject? = synchronized(LOCK) { readLocked() }

    private fun readLocked(): JsonObject? {
        val text = try {
            StoreUnreadable.reading(STORE) { prefs.getString(KEY, null) }
        } catch (e: StoreUnreadable) {
            Log.w(TAG, "${e.message}: the sound choices on this phone don't read")
            null
        } ?: return null
        val parsed = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null
        return SoundRule.usable(parsed, ownerUserId())
    }

    override fun setType(kind: String, value: String): Boolean {
        // "Notify my circle" sounds as its channel does on Android: no choice is stored for it.
        if (kind !in SoundRule.KINDS || kind == SoundRule.SOS) return false
        if (value != SoundRule.DEFAULT && value != SoundRule.SILENT && value !in SoundRule.ROUTINE) return false
        return edit { settings -> table(settings, "types").addProperty(kind, value); true }
    }

    override fun setCircle(circleId: String, value: String?): Boolean =
        setOverride("circles", circleId, value, SoundSettingsStore.MAX_CIRCLES)

    override fun setPerson(personId: String, value: String?): Boolean {
        // This account's own alerts take no person's choice (the rule skips "me").
        if (SoundRule.canonical(personId) == SoundRule.canonical(ownerUserId())) return false
        return setOverride("people", personId, value, SoundSettingsStore.MAX_PEOPLE)
    }

    private fun setOverride(name: String, id: String, value: String?, limit: Int): Boolean {
        val key = SoundRule.canonical(id) ?: return false
        if (value != null && value != SoundRule.SILENT && value !in SoundRule.ROUTINE) return false
        return edit { settings ->
            val table = table(settings, name)
            when {
                value == null -> { table.remove(key); true }
                !table.has(key) && table.size() >= limit -> false
                else -> { table.addProperty(key, value); true }
            }
        }
    }

    override fun keepOnly(circles: Set<String>, people: Set<String>?) {
        val keptCircles = circles.mapNotNull(SoundRule::canonical).toSet()
        val keptPeople = people?.mapNotNull(SoundRule::canonical)?.toSet()
        edit { settings ->
            val c = table(settings, "circles")
            val p = table(settings, "people")
            val goneCircles = c.keySet().filter { it !in keptCircles }
            val gonePeople = if (keptPeople == null) emptyList() else p.keySet().filter { it !in keptPeople }
            goneCircles.forEach(c::remove)
            gonePeople.forEach(p::remove)
            goneCircles.isNotEmpty() || gonePeople.isNotEmpty()
        }
    }

    override fun wipe() {
        synchronized(LOCK) { AccountEntries.wipe(context, { prefs }, FILE_NAME) }
    }

    /** Runs [change] on this account's settings (new ones when none read) and writes them when it says so. */
    private fun edit(change: (JsonObject) -> Boolean): Boolean = synchronized(LOCK) {
        val owner = SoundRule.canonical(ownerUserId()) ?: return false
        val settings = readLocked() ?: JsonObject().apply {
            addProperty("v", 1)
            addProperty("owner", owner)
        }
        if (!change(settings)) return false
        runCatching { prefs.edit().putString(KEY, settings.toString()).commit() }
            .onFailure { Log.w(TAG, "$STORE not written: ${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

    private fun table(settings: JsonObject, name: String): JsonObject =
        settings.get(name)?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject().also { settings.add(name, it) }

    companion object {
        private const val TAG = "SoundSettingsStore"
        private const val STORE = "sound choices"
        const val FILE_NAME = "notification_sounds"
        private const val KEY = "settings"

        /** One lock for every instance: AlertHandler reads through its own, the screens write through theirs. */
        private val LOCK = Any()
    }
}
