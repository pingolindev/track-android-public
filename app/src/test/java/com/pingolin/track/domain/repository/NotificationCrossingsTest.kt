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

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.data.local.TrackDatabase
import com.pingolin.track.data.local.entity.NotificationEntity
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.NotificationResponse
import com.pingolin.track.data.remote.dto.NotificationsListResponse
import com.pingolin.track.domain.placealerts.CrossingKey
import com.pingolin.track.domain.placealerts.CrossingRows
import com.pingolin.track.testutil.EnglishWords
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData

/** The list over the real table: a crossing's rows arrive in any order, and are read and dismissed as one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NotificationCrossingsTest {

    private companion object {
        const val HOME = "a0e0aaaa-0000-4000-8000-0000000000aa"
        const val ALICE = "a11ce000-0000-4000-8000-00000000a11c"
        const val CIRCLE = "c0ffee00-0000-4000-8000-0000000000c1"
        const val T = 1_800_000_000_000L
        const val OWN = "local-place:own"
    }

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TrackDatabase::class.java)
        .allowMainThreadQueries().build()
    private val dao = db.notificationDao()
    private val api = mockk<TrackApi>()
    private val crypto = mockk<CryptoManager>()
    private var keyHeld = true
    private var online = true
    private val asked = mutableListOf<String>()
    /** What the server lists. */
    private val server = linkedMapOf<String, NotificationResponse>()

    private fun repository() = NotificationRepository(
        api, dao, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), EnglishWords, crypto,
    )
    private val repository = repository()

    private fun theirs(id: String, at: Long? = T, title: String = "A member arrived at a place") {
        server[id] = NotificationResponse(
            id = id, circleId = CIRCLE, notificationType = "place_alert", title = title, body = null,
            metadata = mapOf("place_id" to HOME, "target_user_id" to ALICE) +
                (at?.let { mapOf("encrypted_occurred_at" to "$it", "occurred_at_nonce" to "n") } ?: emptyMap()),
            isRead = false, createdDayBucket = (T / 86_400_000L).toInt(), createdAt = java.time.Instant.ofEpochMilli(T + 60_000).toString(),
        )
    }

    private suspend fun mine(at: Long = T + 15_000) = dao.insert(NotificationEntity(
        id = OWN, circleId = null, notificationType = "place_arrival", title = "Arrival", body = "Alice arrived at Home", metadata = null,
        createdDayBucket = (at / 86_400_000L).toInt(), createdAt = at, crossings = CrossingKey.write(listOf(CrossingKey(HOME, ALICE, true, at))),
    ))

    private suspend fun list() = repository.observeAll().first().map { it.id }
    private suspend fun unread() = repository.observeUnreadCount().first()
    private suspend fun refresh() = repository.refreshNotifications().getOrThrow()

    @Before
    fun setup() {
        every { crypto.decryptDataV2(CIRCLE, any(), "occurred_at") } answers {
            if (keyHeld) secondArg<EncryptedData>().ciphertext else throw IllegalStateException("no key")
        }
        fun ok() = Response.success(ApiResponse(success = true, data = Unit, error = null))
        fun call(what: String, id: String): Response<ApiResponse<Unit>> {
            if (!online) throw java.io.IOException("offline")
            asked += "$what $id"
            return if (id in server) ok() else Response.error(404, "".toResponseBody())
        }
        coEvery { api.getNotifications(any(), any(), any()) } answers {
            if (!online) throw java.io.IOException("offline")
            Response.success(ApiResponse(success = true, data = NotificationsListResponse(server.values.toList(), server.size.toLong()), error = null))
        }
        coEvery { api.markNotificationRead(any()) } answers {
            call("read", firstArg()).also { server.computeIfPresent(firstArg()) { _, row -> row.copy(isRead = true) } }
        }
        coEvery { api.deleteNotification(any()) } answers { call("delete", firstArg()).also { server.remove(firstArg<String>()) } }
    }

    @After
    fun close() = db.close()

    @Test
    fun `this phone's row first or the server's first, one shows, and the same after a restart`() = runTest {
        mine()
        theirs("n-1")
        theirs("n-2")
        refresh()
        assertEquals(listOf(OWN), list())
        assertEquals(1, unread())
        assertEquals(listOf(OWN), repository().observeAll().first().map { it.id })

        dao.deleteById(OWN)
        assertEquals("theirs alone: one of the two", 1, list().size)
        mine()
        assertEquals(listOf(OWN), list())
        assertEquals("nothing was deleted for it", 3, dao.getAll().size)
        assertEquals("nor said to the server", emptyList<String>(), asked)
    }

    @Test
    fun `without a time opened with the key, or a direction, both show, and a time once opened is kept`() = runTest {
        mine()
        theirs("no-time", at = null)
        theirs("no-way", title = "Place alert")
        refresh()
        assertEquals(3, list().size)

        server.clear()
        theirs("n-1")
        keyHeld = false
        refresh()
        assertEquals("the server's own time is no substitute", 2, list().size)
        keyHeld = true
        refresh()
        assertEquals(listOf(OWN), list())
        keyHeld = false
        refresh()
        assertEquals("and stays so", listOf(OWN), list())
    }

    @Test
    fun `reading the row reads the hidden ones, on the server too`() = runTest {
        mine()
        theirs("n-1")
        theirs("n-2")
        refresh()
        repository.markRead(OWN)
        assertEquals(setOf("read n-1", "read n-2"), asked.toSet())
        assertEquals(0, unread())

        // One more of the same crossing comes later: read already.
        theirs("n-3")
        refresh()
        assertEquals(0, unread())
        assertTrue("read n-3" in asked)
    }

    @Test
    fun `dismissing the row dismisses the hidden ones, and one that comes later`() = runTest {
        mine()
        theirs("n-1")
        refresh()
        repository.deleteNotification(OWN)
        assertEquals(emptyList<String>(), list())
        assertEquals(listOf("delete n-1"), asked)

        theirs("n-2")
        refresh()
        assertEquals(emptyList<String>(), list())
        assertTrue("on the server too", server.isEmpty())
    }

    @Test
    fun `a server row dismissed first keeps this phone's own away`() = runTest {
        theirs("n-1")
        refresh()
        repository.deleteNotification("n-1").getOrThrow()
        refresh()
        mine()
        assertEquals(emptyList<String>(), list())
        assertEquals(0, unread())
    }

    @Test
    fun `offline, the row goes here at once and the server is told at the next refresh`() = runTest {
        mine()
        theirs("n-1")
        refresh()
        online = false
        repository.deleteNotification(OWN)
        assertEquals(emptyList<String>(), list())
        online = true
        refresh()
        assertEquals(listOf("delete n-1"), asked)
        assertEquals(emptyList<String>(), list())
    }

    @Test
    fun `offline, a server row that shows comes back when it couldn't be dismissed`() = runTest {
        theirs("n-1")
        refresh()
        online = false
        assertTrue(repository.deleteNotification("n-1").isFailure)
        assertEquals(listOf("n-1"), list())
    }

    @Test
    fun `server rows alone are read and dismissed as one`() = runTest {
        theirs("n-1")
        theirs("n-2")
        refresh()
        val shown = list().single()
        assertEquals(1, unread())
        repository.markRead(shown).getOrThrow()
        assertEquals(0, unread())
        repository.deleteNotification(shown).getOrThrow()
        assertEquals(emptyList<String>(), list())
        assertTrue(server.isEmpty())
    }

    @Test
    fun `other rows are as they were`() = runTest {
        dao.insert(NotificationEntity("local-inact:1", null, "inactivity", "t", null, null, createdDayBucket = 1))
        repository.deleteNotification("local-inact:1")
        assertEquals("not kept", 0, dao.getAll().size)
    }

    @Test
    fun `a row told late shows when the crossing happened, if that time can be true`() = runTest {
        val told = T + 60_000
        val hour = 3_600_000L
        suspend fun shown(id: String) = CrossingRows.happenedAt(repository.observeAll().first().single { it.id == id })
        theirs("late", at = told - 2 * hour)
        theirs("fast clock", at = told + 1_000, title = "A member left a place")
        theirs("too old", at = told - 3 * hour - 1)
        theirs("unknown", at = null)
        refresh()

        assertEquals(told - 2 * hour, shown("late"))
        assertEquals("nobody crosses after the server was told", told, shown("fast clock"))
        assertEquals(told, shown("too old"))
        assertEquals(told, shown("unknown"))
        assertEquals("the order stays the server's", setOf(told), dao.getAll().map { it.createdAt }.toSet())
    }

    @Test
    fun `a row of this phone's own, and one about anything else, show their own time`() {
        fun row(id: String, crossings: String?) = NotificationEntity(
            id = id, circleId = null, notificationType = "check_in", title = "t", body = null, metadata = null,
            createdDayBucket = 0, createdAt = T, crossings = crossings,
        )
        assertEquals(T, CrossingRows.happenedAt(row("n-1", null)))
        assertEquals(T, CrossingRows.happenedAt(row(OWN, CrossingKey.write(listOf(CrossingKey(HOME, ALICE, true, T - 60_000))))))
        assertEquals(null, CrossingRows.happenedAt(row("n-2", null).copy(createdAt = null)))
    }

    @Test
    fun `a row that claims its time was opened here is not believed`() = runTest {
        mine()
        keyHeld = false
        theirs("n-1")
        server.computeIfPresent("n-1") { _, row ->
            row.copy(metadata = row.metadata.orEmpty() + mapOf("event_time_opened" to "true", "created_at" to java.time.Instant.ofEpochMilli(T).toString()))
        }
        refresh()

        assertEquals("not known to be this phone's crossing, so both show", setOf(OWN, "n-1"), list().toSet())
    }
}
