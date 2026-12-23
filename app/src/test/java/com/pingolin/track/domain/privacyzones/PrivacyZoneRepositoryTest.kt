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

package com.pingolin.track.domain.privacyzones

import android.location.Location
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.PrivacyZonesBlob
import com.pingolin.track.data.remote.dto.SavePrivacyZonesRequest
import com.pingolin.track.data.remote.dto.SavedPrivacyZones
import com.pingolin.track.testutil.InMemoryPrefs
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.EncryptedData
import uniffi.pingolin_mobile.OpenedText

/**
 * The account's privacy zones on this phone: read from the server and opened with the personal key, never
 * believed when they don't open or go backwards, saved naming the revision read, and applied to a fix.
 */
// A plain Application on purpose: booting TrackApplication pulls in SQLCipher's native lib.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PrivacyZoneRepositoryTest {

    private val api = mockk<TrackApi>()
    private val crypto = mockk<CryptoManager>()
    private val session = mockk<SessionManager>()
    private lateinit var repository: PrivacyZoneRepository

    /** What the store holds, in memory. */
    private class Memory : PrivacyZoneStore {
        var stored: StoredPrivacyZones? = null
        override fun read() = stored
        override fun write(stored: StoredPrivacyZones) { this.stored = stored }
        override fun wipeAll() { stored = null }
    }

    private val memory = Memory()
    private val home = PrivacyZone("0f1e2d3c-0000-4000-8000-000000000001", "Home", 52.52, 13.405, 500)
    private val office = PrivacyZone("0f1e2d3c-0000-4000-8000-000000000002", "", 52.53, 13.38, 200)

    /**
     * The server's list: [list] sealed (as the fake opens it back), or nothing saved. [replacedKey]: under a personal
     * key the account has replaced since, which this phone keeps to read with.
     */
    private fun serves(list: PrivacyZoneList?, revision: Long? = list?.revision, replacedKey: Boolean = false) {
        val nonce = if (replacedKey) REPLACED else "n"
        coEvery { api.getPrivacyZones() } returns Response.success(
            ApiResponse(success = true, error = null, data = list?.let { PrivacyZonesBlob(revision!!, nonce, PrivacyZoneCodec.encode(it)) }),
        )
    }

    @Before
    fun setup() {
        every { session.getUserId() } returns "a0a0a0a0-0000-4000-8000-0000000000a0"
        every { crypto.hasCircleKeyInUse(PrivacyZoneRepository.PERSONAL_KEY) } returns true
        opens()
        every { crypto.encryptDataV2(PrivacyZoneRepository.PERSONAL_KEY, any(), PrivacyZoneRepository.FIELD_TAG) } answers {
            EncryptedData(nonce = "nn", ciphertext = secondArg())
        }
        repository = PrivacyZoneRepository(mockk(relaxed = true), api, crypto, session).also { it.store = memory }
    }

    /**
     * The fake seal: the ciphertext is the plaintext, opened only with the personal key's id and the zones' tag. The key
     * in use is version 1, and the replaced ones are below it.
     */
    private fun opens() {
        every { crypto.decryptDataV2Opened(PrivacyZoneRepository.PERSONAL_KEY, any(), PrivacyZoneRepository.FIELD_TAG) } answers {
            val sealed = secondArg<EncryptedData>()
            OpenedText(sealed.ciphertext, if (sealed.nonce == REPLACED) -2 else 1)
        }
    }

    private fun fix(lat: Double, lng: Double, accuracy: Float = 8f) = Location("test").apply {
        latitude = lat
        longitude = lng
        this.accuracy = accuracy
        speed = 3f
        bearing = 90f
        altitude = 40.0
        time = 1_700_000_000_000L
    }

    @Test
    fun `no list saved is known, and no zones`() = runTest {
        serves(null)
        assertFalse(repository.known())
        assertTrue(repository.sync())
        assertTrue(repository.known())
        assertEquals(emptyList<PrivacyZone>(), repository.zones.value)
    }

    @Test
    fun `a list that doesn't open, or no answer, is not no zones`() = runTest {
        coEvery { api.getPrivacyZones() } throws java.io.IOException("offline")
        assertFalse("no answer", repository.sync())
        serves(PrivacyZoneList(2, listOf(home)))
        every { crypto.hasCircleKeyInUse(PrivacyZoneRepository.PERSONAL_KEY) } returns false
        assertFalse("no personal key in use yet", repository.sync())
        every { crypto.hasCircleKeyInUse(PrivacyZoneRepository.PERSONAL_KEY) } returns true
        serves(PrivacyZoneList(2, listOf(home)), revision = 3)
        assertFalse("relabelled as another revision", repository.sync())
        assertFalse(repository.known())
        serves(PrivacyZoneList(2, listOf(home)))
        assertTrue(repository.sync())
        assertEquals(listOf(home), repository.zones.value)
    }

    @Test
    fun `whether the zones are known can be followed, from the first look at this phone's copy to sign-out`() = runTest {
        serves(PrivacyZoneList(2, listOf(home)))
        every { crypto.decryptDataV2Opened(PrivacyZoneRepository.PERSONAL_KEY, any(), PrivacyZoneRepository.FIELD_TAG) } throws IllegalStateException("sealed under a key not held here")
        repository.sync()
        assertFalse("a list that doesn't open leaves them unknown", repository.knownNow.value)
        opens()
        repository.sync()
        assertTrue(repository.knownNow.value)
        // The next start: this phone's copy says it, with no answer from the server.
        val next = PrivacyZoneRepository(mockk(relaxed = true), api, crypto, session).also { it.store = memory }
        coEvery { api.getPrivacyZones() } throws java.io.IOException("offline")
        assertTrue(next.known())
        assertTrue(next.knownNow.value)
        next.wipe()
        assertFalse("signed out", next.knownNow.value)
    }

    @Test
    fun `a server without privacy zones holds none, and a 5xx is no answer`() = runTest {
        coEvery { api.getPrivacyZones() } returns Response.error(503, "{}".toResponseBody(null))
        assertFalse(repository.sync())
        coEvery { api.getPrivacyZones() } returns Response.error(404, "{}".toResponseBody(null))
        assertTrue(repository.sync())
        assertEquals(emptyList<PrivacyZone>(), repository.zones.value)
    }

    @Test
    fun `an older list than this phone has seen is not believed`() = runTest {
        serves(PrivacyZoneList(5, listOf(home, office)))
        repository.sync()
        serves(PrivacyZoneList(4, listOf(home)))
        assertTrue(repository.sync())
        assertEquals(listOf(home, office), repository.zones.value)
        serves(null)
        repository.sync()
        assertEquals("none saved, after this phone saw five", listOf(home, office), repository.zones.value)
        coEvery { api.getPrivacyZones() } returns Response.error(404, "{}".toResponseBody(null))
        repository.sync()
        assertEquals("no zones on the server at all, after this phone saw five", listOf(home, office), repository.zones.value)
        serves(PrivacyZoneList(6, listOf(office)))
        repository.sync()
        assertEquals(listOf(office), repository.zones.value)
    }

    // ===== A list under a personal key the account has replaced =====

    /** This phone with the store it has on a phone; with [restarts], each look at the app is a new start of it. */
    private inner class Phone(private val restarts: Boolean) {
        val prefs = InMemoryPrefs()
        private var running = start()

        private fun start() = PrivacyZoneRepository(mockk(relaxed = true), api, crypto, session).also {
            it.store = SecurePrefsPrivacyZoneStore(mockk(), { session.getUserId() }, { prefs })
            it.background = CoroutineScope(Dispatchers.Unconfined)
        }

        fun app(): PrivacyZoneRepository {
            if (restarts) running = start()
            return running
        }

        /** The zones this phone goes by, as it has them now. */
        fun zones(): List<PrivacyZone> = app().run { if (known()) zones.value else throw AssertionError("not known here") }
    }

    /** [case] in one run of the app, and again with a restart before every step. */
    private fun inOneRunAndOverRestarts(case: suspend Phone.() -> Unit) = runTest {
        for (restarts in listOf(false, true)) Phone(restarts).case()
    }

    @Test
    fun `a list under a replaced key, whatever its revision, never shuts out one under the key in use`() = inOneRunAndOverRestarts {
        serves(PrivacyZoneList(900, listOf(office)), replacedKey = true)
        assertTrue(app().sync())
        assertEquals(listOf(office), zones())

        serves(PrivacyZoneList(6, listOf(home)))
        app().sync()
        assertEquals(listOf(home), zones())
    }

    @Test
    fun `a newer list under a replaced key counts at once, and the one before it is accepted afterwards`() = inOneRunAndOverRestarts {
        serves(PrivacyZoneList(6, listOf(home)))
        app().sync()
        serves(PrivacyZoneList(7, listOf(home, office)), replacedKey = true)
        app().sync()
        assertEquals("a zone added on a device that still has the older key", listOf(home, office), zones())

        serves(PrivacyZoneList(6, listOf(home)))
        app().sync()
        assertEquals(listOf(home), zones())
    }

    @Test
    fun `a list below the highest one seen under the key in use is refused, whichever key opens it`() = inOneRunAndOverRestarts {
        serves(PrivacyZoneList(6, listOf(home)))
        app().sync()
        for (replacedKey in listOf(true, false)) {
            serves(PrivacyZoneList(5, listOf(office)), replacedKey = replacedKey)
            app().sync()
            assertEquals(listOf(home), zones())
        }
    }

    @Test
    fun `an older list under a replaced key never comes over a newer one`() = inOneRunAndOverRestarts {
        serves(PrivacyZoneList(7, listOf(home, office)), replacedKey = true)
        app().sync()

        serves(PrivacyZoneList(6, listOf(home)), replacedKey = true)
        app().sync()
        assertEquals("a zone added since stays", listOf(home, office), zones())
        assertEquals("nor does an edit start from it", PrivacyZoneRepository.SaveResult.NOT_LOADED, app().save { it })

        serves(PrivacyZoneList(7, listOf(office)), replacedKey = true)
        app().sync()
        assertEquals("one as new as the one held is taken", listOf(office), zones())

        serves(PrivacyZoneList(6, listOf(home)))
        app().sync()
        assertEquals("under the key in use only the highest one seen under it counts", listOf(home), zones())
    }

    @Test
    fun `that none was saved is believed only by a phone that holds no list`() = inOneRunAndOverRestarts {
        serves(null)
        assertTrue(app().sync())
        assertEquals(emptyList<PrivacyZone>(), zones())

        serves(PrivacyZoneList(3, listOf(home)), replacedKey = true)
        app().sync()
        serves(null)
        app().sync()
        assertEquals("no list under the key in use was ever seen here, and still", listOf(home), zones())
        coEvery { api.getPrivacyZones() } returns Response.error(404, "{}".toResponseBody(null))
        app().sync()
        assertEquals(listOf(home), zones())

        // Saved over "none", an edit would leave the list held here behind.
        assertEquals(PrivacyZoneRepository.SaveResult.NOT_LOADED, app().save { it + office })
        coVerify(exactly = 0) { api.savePrivacyZones(any()) }
    }

    @Test
    fun `a person's first zone is saved where none was`() = inOneRunAndOverRestarts {
        serves(null)
        app().sync()
        val sent = slot<SavePrivacyZonesRequest>()
        coEvery { api.savePrivacyZones(capture(sent)) } returns Response.success(ApiResponse(success = true, error = null, data = SavedPrivacyZones(1)))

        assertEquals(PrivacyZoneRepository.SaveResult.SAVED, app().save { it + home })

        assertEquals(0L, sent.captured.expectedRevision)
        assertEquals(PrivacyZoneList(1, listOf(home)), PrivacyZoneCodec.decode(sent.captured.ciphertext))
        assertEquals(listOf(home), zones())
    }

    @Test
    fun `a list under a replaced key is saved again only with a person's edit, under the key in use`() = inOneRunAndOverRestarts {
        val sent = mutableListOf<SavePrivacyZonesRequest>()
        coEvery { api.savePrivacyZones(capture(sent)) } answers {
            Response.success(ApiResponse(success = true, error = null, data = SavedPrivacyZones(sent.last().expectedRevision + 1)))
        }
        serves(PrivacyZoneList(7, listOf(home)), replacedKey = true)
        app().sync()
        app().syncIfDue()
        assertEquals("never by itself", emptyList<SavePrivacyZonesRequest>(), sent)

        assertEquals(PrivacyZoneRepository.SaveResult.SAVED, app().save { it + office })
        assertEquals(7L, sent.single().expectedRevision)
        assertEquals("sealed anew", "nn", sent.single().nonce)
        assertEquals(PrivacyZoneList(8, listOf(home, office)), PrivacyZoneCodec.decode(sent.single().ciphertext))
        assertEquals(listOf(home, office), zones())

        for (replacedKey in listOf(true, false)) {
            serves(PrivacyZoneList(7, listOf(home)), replacedKey = replacedKey)
            app().sync()
            assertEquals("the save counts as one seen under the key in use", listOf(home, office), zones())
        }
    }

    @Test
    fun `a copy an earlier version of the app kept still says what this phone has seen`() = runTest {
        val phone = Phone(restarts = false)
        phone.prefs.edit().putString("${session.getUserId()}|zones", "7\t" + PrivacyZoneCodec.encode(PrivacyZoneList(7, listOf(home)))).commit()
        assertEquals(listOf(home), phone.zones())
        serves(PrivacyZoneList(6, listOf(office)))
        phone.app().sync()
        assertEquals(listOf(home), phone.zones())
    }

    @Test
    fun `the highest revision seen counts where the list held is below it, whichever key opens the next one`() = runTest {
        val phone = Phone(restarts = false)
        phone.prefs.edit().putString("${session.getUserId()}|zones", "9\t" + PrivacyZoneCodec.encode(PrivacyZoneList(7, listOf(home)))).commit()
        for (replacedKey in listOf(true, false)) {
            serves(PrivacyZoneList(8, listOf(office)), replacedKey = replacedKey)
            phone.app().sync()
            assertEquals(listOf(home), phone.zones())
        }
    }

    @Test
    fun `an edit is saved from the revision read, and once more when another device saved in between`() = runTest {
        serves(PrivacyZoneList(1, listOf(home)))
        val sent = mutableListOf<SavePrivacyZonesRequest>()
        coEvery { api.savePrivacyZones(capture(sent)) } answers {
            if (sent.size == 1) {
                // Another device saved revision 2 meanwhile.
                serves(PrivacyZoneList(2, listOf(home, office)))
                Response.error(409, """{"success":false,"error_code":"privacy_zones_changed"}""".toResponseBody(null))
            } else {
                Response.success(ApiResponse(success = true, error = null, data = SavedPrivacyZones(3)))
            }
        }
        val extra = home.copy(id = "0f1e2d3c-0000-4000-8000-000000000003", name = "Gym", radiusM = 300)
        assertEquals(PrivacyZoneRepository.SaveResult.SAVED, repository.save { it + extra })
        assertEquals(listOf(1L, 2L), sent.map { it.expectedRevision })
        val saved = PrivacyZoneCodec.decode(sent.last().ciphertext)!!
        assertEquals(3, saved.revision)
        assertEquals("the edit applied to the newest list", listOf(home, office, extra), saved.zones)
        assertEquals(listOf(home, office, extra), repository.zones.value)
    }

    @Test
    fun `nothing is saved over a list that doesn't open`() = runTest {
        serves(PrivacyZoneList(2, listOf(home)), revision = 7)
        assertEquals(PrivacyZoneRepository.SaveResult.NOT_LOADED, repository.save { it + office })
        coVerify(exactly = 0) { api.savePrivacyZones(any()) }
    }

    @Test
    fun `a fix in a zone becomes its center, accuracy at least the zone, no speed or heading, the same time`() = runTest {
        serves(PrivacyZoneList(1, listOf(home)))
        repository.sync()
        val inside = fix(52.5195, 13.4061)
        val locked = repository.lockedLive(inside)
        assertNotSame(inside, locked)
        assertEquals(home.lat, locked.latitude, 0.0)
        assertEquals(home.lng, locked.longitude, 0.0)
        assertEquals(500f, locked.accuracy, 0f)
        assertFalse(locked.hasSpeed() || locked.hasBearing() || locked.hasAltitude())
        assertEquals(inside.time, locked.time)
        // 30 m past the edge: still locked while live, not when stateless.
        val justOut = fix(52.52 - 530.0 / 111_195.0, 13.405)
        assertNotSame(justOut, repository.lockedLive(justOut))
        assertSame(justOut, repository.lockedStateless(justOut))
        // Well outside: itself.
        val far = fix(52.60, 13.405)
        assertSame(far, repository.lockedLive(far))
        assertSame("the margin let go", justOut, repository.lockedLive(justOut))
    }

    @Test
    fun `check-ins and arrivals get the center, or no position before the zones are known`() = runTest {
        coEvery { api.getPrivacyZones() } throws java.io.IOException("offline")
        assertEquals(null, repository.forCircle(52.5195, 13.4061))
        serves(PrivacyZoneList(1, listOf(home)))
        assertEquals(home.lat to home.lng, repository.forCircle(52.5195, 13.4061))
        assertEquals(52.6 to 13.405, repository.forCircle(52.6, 13.405))
    }

    @Test
    fun `sign-out forgets the zones and the lock`() = runTest {
        serves(PrivacyZoneList(1, listOf(home)))
        repository.sync()
        repository.lockedLive(fix(52.5195, 13.4061))
        repository.wipe()
        assertFalse(repository.known())
        assertFalse(repository.liveLocked())
        assertEquals(emptyList<PrivacyZone>(), repository.zones.value)
    }

    private companion object {
        /** The nonce of a list sealed under a replaced personal key, for the fake seal to tell. */
        const val REPLACED = "old"
    }
}
