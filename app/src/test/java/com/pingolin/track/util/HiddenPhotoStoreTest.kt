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
import com.pingolin.track.testutil.InMemoryPrefs
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Whom an account hides on this phone: per viewing account and member, in every circle. */
class HiddenPhotoStoreTest {

    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val other = "07070000-0000-4000-8000-000000000070"
    private val ann = "a0000000-0000-4000-8000-0000000000a1"
    private val ben = "b0000000-0000-4000-8000-0000000000b1"

    private val context = mockk<Context>(relaxed = true)
    private val prefs = InMemoryPrefs()
    private val original = HiddenPhotoStore.prefsFor

    @Before
    fun setUp() {
        HiddenPhotoStore.prefsFor = { prefs }
    }

    @After
    fun tearDown() {
        HiddenPhotoStore.prefsFor = original
    }

    private fun hidden(owner: String) = HiddenPhotoStore.hidden(context, owner)
    private fun set(owner: String, user: String, hide: Boolean) = HiddenPhotoStore.setHidden(context, owner, user, hide, 1_000L)

    @Test
    fun `hidden and shown again, for one member and one account`() {
        assertEquals(emptySet<String>(), hidden(me))
        set(me, ann, true)
        set(me, ben, true)
        set(other, ann, true)
        assertEquals(setOf(ann, ben), hidden(me))
        assertEquals(setOf(ann), hidden(other))
        set(me, ann, false)
        assertEquals(setOf(ben), hidden(me))
        assertEquals("another account's stands", setOf(ann), hidden(other))
    }

    @Test
    fun `a member is one, in any spelling of their id`() {
        set(me, ann.uppercase(), true)
        assertEquals(setOf(ann), hidden(me))
        set(me, "{$ann}", false)
        assertEquals(emptySet<String>(), hidden(me))
    }

    @Test
    fun `what was kept under another spelling of the account is this account's`() {
        prefs.data["${me.uppercase()}|$ann"] = 5L
        assertEquals(setOf(ann), hidden(me))
        assertEquals(setOf("$me|$ann"), prefs.data.keys)
    }

    @Test
    fun `another account signing in drops everyone else's, and an erasure this account's`() {
        set(me, ann, true)
        set(other, ben, true)
        HiddenPhotoStore.keepOnly(context, other)
        assertEquals(emptySet<String>(), hidden(me))
        assertEquals(setOf(ben), hidden(other))

        set(me, ann, true)
        HiddenPhotoStore.forget(context, other)
        assertEquals(setOf(ann), hidden(me))
        assertEquals(emptySet<String>(), hidden(other))
    }

    @Test
    fun `a store that can't be read says so, and nothing fails`() {
        set(me, ann, true)
        HiddenPhotoStore.prefsFor = { throw SecurityException("the keystore is busy") }
        assertNull("not the same as nobody", hidden(me))
        set(me, ben, true)
        HiddenPhotoStore.keepOnly(context, other)
        HiddenPhotoStore.forget(context, me)
        HiddenPhotoStore.prefsFor = { prefs }
        assertEquals("left as it was", setOf(ann), hidden(me))
    }

    @Test
    fun `encrypted at rest`() {
        val src = File("src/main/java/com/pingolin/track/util/HiddenPhotoStore.kt").readText()
        assertTrue(src.contains("SecurePrefs.open(context.applicationContext, FILE_NAME)"))
    }
}
