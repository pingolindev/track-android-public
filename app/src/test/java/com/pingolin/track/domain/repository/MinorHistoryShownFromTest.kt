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
import com.pingolin.track.data.local.dao.CircleDao
import com.pingolin.track.data.local.dao.PendingLocationDao
import com.pingolin.track.data.local.dao.PrivacySettingDao
import com.pingolin.track.data.local.entity.CircleEntity
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.data.local.entity.LocationEntity
import com.pingolin.track.data.remote.api.AuthApi
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.domain.placealerts.PlaceAlertEvaluator
import com.pingolin.track.location.LocationProvider
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.startOnIpv4Loopback
import com.pingolin.track.util.ApproximateMembersStore
import com.pingolin.track.util.QueueMonitor
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.UxEventBus
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import uniffi.pingolin_mobile.BoundLocation
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import uniffi.pingolin_mobile.Location

/**
 * A minor's location history from the moment they turned it on: the member list carries the moment
 * (`history_shown_from`), and a point of theirs sealed before it, which the server can't tell from the rest, is
 * neither shown nor kept here. The rule is [com.pingolin.track.domain.history.HistoryShownFrom], pinned to the shared
 * vectors in HistoryShownFromVectorsTest; this is its place in the history read.
 *
 * End to end as HiddenHistoryCacheTest is: the rows as the server writes them (MockWebServer, a real Retrofit
 * [TrackApi]), the real [LocationRepository], and a real in-memory Room. Only the crypto is a stand-in: each row's
 * sealed payload says its fix time.
 */
@RunWith(RobolectricTestRunner::class)
// Plain Application: TrackApplication loads SQLCipher and the Rust SDK, which cannot load on the JVM.
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class MinorHistoryShownFromTest {

    private companion object {
        const val CIRCLE = "c0ffee00-0000-4000-8000-0000000000c1"
        const val ME = "5e1f0000-0000-4000-8000-0000000000e1"
        const val KID = "c1d00000-0000-4000-8000-0000000000c1"
        const val ADULT = "a0000000-0000-4000-8000-0000000000a1"
        const val RETIRED_VERSION = 1
    }

    private lateinit var server: MockWebServer
    private lateinit var db: TrackDatabase
    private lateinit var repository: LocationRepository

    private val cryptoManager: CryptoManager = mockk(relaxed = true)
    private val sessionManager: SessionManager = mockk(relaxed = true)
    private val circleRepository: CircleRepository = mockk(relaxed = true)

    @Before
    fun setup() {
        server = MockWebServer()
        server.startOnIpv4Loopback()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(TrackApi::class.java)

        every { cryptoManager.hasCircleKey(any()) } returns true
        every { cryptoManager.isCurrentKeyVersion(any(), any()) } returns true
        every { cryptoManager.isCurrentKeyVersion(any(), RETIRED_VERSION) } returns false
        every { cryptoManager.decryptLocationBoundForUser(any(), any(), any()) } answers {
            val parts = arg<EncryptedData>(1).ciphertext.split(":")
            BoundLocation(
                Location(37.3349, -122.009, null, null, null, null, parts[0].toLong(), null, null),
                true,
                parts.getOrNull(1)?.toInt() ?: 0,
            )
        }
        every { sessionManager.getUserId() } returns ME
        every { sessionManager.getDeviceId() } returns "d-1"

        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TrackDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        kotlinx.coroutines.runBlocking {
            db.circleDao().insert(CircleEntity(id = CIRCLE, name = "Family", encryptedKey = null, createdAt = 0, updatedAt = 0))
        }
        // The member list as last stored, which the latest and history reads purge against.
        coEvery { circleRepository.storedMembers(CIRCLE) } coAnswers { db.circleMemberDao().getByCircle(CIRCLE) }

        repository = LocationRepository(
            locationProvider = mockk<LocationProvider>(relaxed = true),
            locationDao = db.locationDao(),
            pendingLocationDao = mockk<PendingLocationDao>(relaxed = true),
            circleDao = mockk<CircleDao>(relaxed = true),
            privacySettingDao = mockk<PrivacySettingDao>(relaxed = true),
            tracksApi = api,
            authApi = mockk<AuthApi>(relaxed = true),
            sessionManager = sessionManager,
            tokenRefresher = com.pingolin.track.util.TokenRefresher(sessionManager) { mockk(relaxed = true) },
            cryptoManager = cryptoManager,
            uxEventBus = mockk<UxEventBus>(relaxed = true),
            queueMonitor = mockk<QueueMonitor>(relaxed = true),
            circleRepository = dagger.Lazy { circleRepository },
            boundaryRepository = mockk<dagger.Lazy<BoundaryRepository>>(relaxed = true),
            placeAlertEvaluator = mockk<PlaceAlertEvaluator>(relaxed = true),
            currentKeyGate = CurrentKeyGate(mockk<CircleDao>(relaxed = true), cryptoManager, mockk(relaxed = true), sessionManager, EnglishWords),
            queuedCircleLocationDao = mockk(relaxed = true),
            approximateMembers = ApproximateMembersStore.inMemory(),
            newestOwnFix = com.pingolin.track.location.NewestOwnFix(sessionManager),
            pauseIntervals = com.pingolin.track.util.PauseIntervals.inMemory(),
            approximateIntervals = com.pingolin.track.util.ApproximateIntervals.inMemory(),
            words = EnglishWords,
        )
    }

    @After
    fun teardown() {
        server.shutdown()
        db.close()
    }

    private val now = System.currentTimeMillis()
    private val moment = now - 1_800_000L

    private suspend fun member(user: String, shownFrom: String?) =
        db.circleMemberDao().insert(
            CircleMemberEntity(
                circleId = CIRCLE, userId = user, displayName = user.take(4), role = "member", joinedAt = 0,
                historyShownFrom = shownFrom,
            )
        )

    /** One of [user]'s rows as the server writes it, sealed at [at]. */
    private fun row(at: Long, user: String) =
        """{"user_id":"$user","encrypted_user_id":null,"encrypted_device_id":null,"day_bucket":${at / 86_400_000L},""" +
            """"encrypted_payload":{"nonce":"bm9uY2U=","ciphertext":"$at"}}"""

    private suspend fun historyWith(vararg rows: String): List<LocationEntity> {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"data":{"locations":[${rows.joinToString(",")}],"history_days_allowed":365},"error":null}"""
            )
        )
        return repository.fetchLocationHistory(CIRCLE).getOrThrow().locations
    }

    private suspend fun storedTimes(user: String): List<Long> =
        db.locationDao().getByTimeRange(CIRCLE, 0L, Long.MAX_VALUE).filter { it.userId == user }.map { it.timestamp }.sorted()

    private val around = listOf(moment - 3_600_000L, moment - 1, moment, moment + 60_000L)

    @Test
    fun `a minor's points sealed before their moment are neither shown nor kept`() = runTest {
        member(KID, java.time.Instant.ofEpochMilli(moment).toString())

        val shown = historyWith(*around.map { row(it, KID) }.toTypedArray())

        assertEquals(listOf(moment, moment + 60_000L), shown.filter { it.userId == KID }.map { it.timestamp }.sorted())
        assertEquals(listOf(moment, moment + 60_000L), storedTimes(KID))
    }

    @Test
    fun `a member with no moment keeps every point, an adult in the same read`() = runTest {
        member(KID, java.time.Instant.ofEpochMilli(moment).toString())
        member(ADULT, null)

        val shown = historyWith(*(around.map { row(it, KID) } + around.map { row(it, ADULT) }).toTypedArray())

        assertEquals(around, shown.filter { it.userId == ADULT }.map { it.timestamp }.sorted())
        assertEquals(around, storedTimes(ADULT))
        assertEquals(listOf(moment, moment + 60_000L), storedTimes(KID))
    }

    @Test
    fun `a moment that is not an instant hides every point of that member`() = runTest {
        member(KID, "yesterday")
        member(ADULT, null)

        val shown = historyWith(row(moment + 60_000L, KID), row(moment + 60_000L, ADULT))

        assertTrue(shown.none { it.userId == KID })
        assertEquals(emptyList<Long>(), storedTimes(KID))
        assertEquals(listOf(moment + 60_000L), storedTimes(ADULT))
    }

    @Test
    fun `the member list carries the moment, and its absence is none`() {
        val gson = com.google.gson.Gson()
        val withIt = gson.fromJson(
            """{"user_id":"$KID","display_name":null,"role":"member","history_shown_from":"2026-12-13T09:14:05.120Z"}""",
            com.pingolin.track.data.remote.dto.MemberResponse::class.java,
        )
        val without = gson.fromJson(
            """{"user_id":"$ADULT","display_name":null,"role":"member"}""",
            com.pingolin.track.data.remote.dto.MemberResponse::class.java,
        )
        assertEquals("2026-12-13T09:14:05.120Z", withIt.historyShownFrom)
        assertEquals(null, without.historyShownFrom)
    }
}
