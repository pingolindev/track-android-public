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
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The account's sound choices on this phone: in the rule's own format, for one
 * account, ids in one spelling, within their limits, pruned only after a whole list, and gone at every sign-out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SoundSettingsStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val me = "11111111-1111-4111-8111-111111111111"
    private val mum = "22222222-2222-4222-8222-222222222222"
    private val dad = "33333333-3333-4333-8333-333333333333"
    private val family = "44444444-4444-4444-8444-444444444444"
    private val work = "55555555-5555-4555-8555-555555555555"
    private var owner: String? = me

    private fun store() = SecurePrefsSoundSettingsStore(context, { owner }) { it.getSharedPreferences("sounds-test", Context.MODE_PRIVATE) }

    @Before
    fun setUp() {
        context.getSharedPreferences("sounds-test", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `nothing picked reads as none, and every kind as Default`() {
        assertNull(store().read())
        for (kind in SoundRule.KINDS - SoundRule.SOS) assertEquals(SoundRule.DEFAULT, store().typeChoice(kind))
    }

    @Test
    fun `choices are written in the rule's format and the rule reads them`() {
        val store = store()
        assertTrue(store.setType(SoundRule.CHECK_IN, "chime"))
        assertTrue(store.setCircle(family.uppercase(), SoundRule.SILENT))
        assertTrue(store.setPerson(mum, "bell"))
        val settings = store.read()!!
        assertEquals(1, settings.get("v").asInt)
        assertEquals(me, settings.get("owner").asString)
        assertEquals("chime", settings.getAsJsonObject("types").get("check_in").asString)
        assertEquals("silent", settings.getAsJsonObject("circles").get(family).asString)
        assertEquals("bell", settings.getAsJsonObject("people").get(mum).asString)
        assertEquals("bell", SoundRule.resolve("check_in", settings, family, mum, me))
        assertEquals(SoundRule.SILENT, SoundRule.resolve("check_in", settings, family, dad, me))
        assertEquals("chime", SoundRule.resolve("check_in", settings, work, dad, me))
        assertEquals("bell", store.personChoice(mum.uppercase()))
        assertNull(store.personChoice(dad))
    }

    @Test
    fun `only values the rule takes, never a choice for Notify my circle, never one for this account`() {
        val store = store()
        assertFalse(store.setType(SoundRule.SOS, "chime"))
        assertFalse(store.setType("nonsense", "chime"))
        assertFalse(store.setType(SoundRule.CHECK_IN, SoundRule.CIRCLE))
        assertFalse(store.setType(SoundRule.CHECK_IN, "siren"))
        assertFalse(store.setCircle(family, SoundRule.DEFAULT))
        assertFalse(store.setCircle("not-a-uuid", "chime"))
        assertFalse(store.setPerson(me.uppercase(), "chime"))
        assertNull(store.read())
    }

    @Test
    fun `another account's file reads as none, and the next write is this account's alone`() {
        store().setPerson(mum, "bell")
        owner = dad
        assertNull(store().read())
        assertTrue(store().setCircle(family, "drop"))
        val settings = store().read()!!
        assertEquals(dad, settings.get("owner").asString)
        assertFalse(settings.has("people") && settings.getAsJsonObject("people").has(mum))
        owner = null
        assertNull(store().read())
        assertFalse(store().setCircle(work, "drop"))
    }

    @Test
    fun `Default clears a circle's or a person's choice`() {
        val store = store()
        store.setCircle(family, "rise")
        store.setPerson(mum, "pulse")
        assertTrue(store.setCircle(family, null))
        assertTrue(store.setPerson(mum, null))
        assertNull(store.circleChoice(family))
        assertNull(store.personChoice(mum))
    }

    @Test
    fun `at most 500 circles and 2000 people, and a choice already kept can still change`() {
        val store = store()
        fun id(n: Int) = "%08x-0000-4000-8000-%012x".format(n, n)
        val circles = (1..SoundSettingsStore.MAX_CIRCLES).map(::id)
        // One write for the lot: the store's limit is what is tested, not 500 commits.
        val settings = com.google.gson.JsonObject().apply {
            addProperty("v", 1)
            addProperty("owner", me)
            add("circles", com.google.gson.JsonObject().apply { circles.forEach { addProperty(it, "chime") } })
            add("people", com.google.gson.JsonObject().apply { (1..SoundSettingsStore.MAX_PEOPLE).forEach { addProperty(id(100_000 + it), "bell") } })
        }
        context.getSharedPreferences("sounds-test", Context.MODE_PRIVATE).edit().putString("settings", settings.toString()).commit()
        assertFalse(store.setCircle(id(9_999), "chime"))
        assertTrue(store.setCircle(circles.first(), "drop"))
        assertFalse(store.setPerson(id(99_999), "chime"))
        assertTrue(store.setPerson(id(100_001), "drop"))
    }

    @Test
    fun `after a whole list only its circles stay, and people only when every roster is here`() = runBlocking {
        val store = store()
        store.setCircle(family, "chime")
        store.setCircle(work, "bell")
        store.setPerson(mum, "drop")
        store.setPerson(dad, "knock")
        SoundSettingsPrune.afterWholeList(store, setOf(family), membersOf = { emptyList() })
        assertEquals("chime", store.circleChoice(family))
        assertNull(store.circleChoice(work))
        assertEquals("rosters missing: nobody dropped", "knock", store.personChoice(dad))
        SoundSettingsPrune.afterWholeList(store, setOf(family), membersOf = { listOf(me, mum.uppercase()) })
        assertEquals("drop", store.personChoice(mum))
        assertNull(store.personChoice(dad))
    }

    @Test
    fun `a wipe leaves nothing`() {
        store().setPerson(mum, "bell")
        store().wipe()
        assertNull(store().read())
    }

    @Test
    fun `kept on the phone only, and gone at every sign-out`() {
        val remote = File("src/main/java/com/pingolin/track/data/remote").walk().filter { it.isFile }.toList()
        assertTrue(remote.isNotEmpty())
        assertTrue(remote.none { it.readText().contains("SoundSettings") || it.readText().contains("notification_sounds") })
        val auth = File("src/main/java/com/pingolin/track/domain/repository/AuthRepository.kt").readText()
        val wipe = auth.substring(auth.indexOf("    suspend fun clearLocalData() {"))
        val body = wipe.substring(0, wipe.indexOf("\n    }\n"))
        assertTrue(body.contains("NotificationSounds.store(context)"))
        assertTrue(body.contains("SecurePrefsSoundSettingsStore(context, { null })).wipe()"))
    }
}
