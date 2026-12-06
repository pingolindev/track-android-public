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

import com.pingolin.track.data.remote.dto.ApiResponse
import com.pingolin.track.data.remote.dto.EjectAndRotateResponse
import com.pingolin.track.data.remote.dto.RefreshRecordsResponse
import com.pingolin.track.data.remote.dto.RotateKeysResponse
import com.pingolin.track.domain.repository.AvatarRepository.RosterPicture
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.File

/**
 * Where profile pictures hang on the rest of the app: the member lists name them, every way a circle's key
 * moves looks at what this account shares, a sign-out drops them, and nothing but the app's own screens
 * fetches one.
 */
class AvatarWiringTest {

    @After
    fun tearDown() = clearAllMocks()

    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val ann = "a0000000-0000-4000-8000-0000000000a1"
    private val eve = "e0e00000-0000-4000-8000-0000000000ee"
    private val ghost = "90057000-0000-4000-8000-000000000057"
    private val fam = "fa0c1e00-0000-4000-8000-0000000000fa"
    private val mine = "11111111-aaaa-4000-8000-00000000000a"
    private val hers = "22222222-aaaa-4000-8000-00000000000a"

    private fun TestScope.harness(): TrustHarness {
        val h = TrustHarness(self = me, selfRole = "owner", canonicalIds = true, circleId = fam)
        h.repository.deliveryScope = this
        h.earlierSeed(me, ann, eve)
        // Its approvals are kept for "c-1": this circle's, from the same seed.
        h.approvalPrefs.edit().putStringSet("$me|$fam", setOf(me, ann, eve)).putBoolean("$me|$fam#seeded", true).apply()
        coEvery { h.tracksApi.refreshRecords(any()) } returns
            Response.success(ApiResponse(success = true, data = RefreshRecordsResponse(emptyList(), more = false), error = null))
        return h
    }

    @Test
    fun `a member list names the pictures of the members this device shows, and looks at what this account shares`() = runTest {
        val h = harness()
        h.serverLists(
            listOf(
                h.rosterMember(me, role = "owner").copy(avatarId = mine),
                h.rosterMember(ann).copy(avatarId = hers.uppercase()),
                h.rosterMember(eve),
                // Listed by the server, and nobody this device confirms.
                h.rosterMember(ghost).copy(avatarId = "33333333-aaaa-4000-8000-00000000000a"),
            ),
        )
        val noted = slot<List<RosterPicture>>()
        every { h.avatars.noteRoster(fam, capture(noted)) } returns Unit

        assertTrue(h.repository.refreshMembers(fam).isSuccess)

        assertEquals(
            listOf(RosterPicture(me, mine), RosterPicture(ann, hers), RosterPicture(eve, null)),
            noted.captured.sortedBy { listOf(me, ann, eve).indexOf(it.userId) },
        )
        verify(exactly = 1) { h.avatars.scheduleShareCheck() }
    }

    @Test
    fun `a member list that couldn't be had names nothing`() = runTest {
        val h = harness()
        coEvery { h.tracksApi.getCircleMembers(fam, any(), any()) } returns Response.error(500, "".toResponseBody(null))
        h.repository.refreshMembers(fam)
        verify(exactly = 0) { h.avatars.noteRoster(any(), any()) }
    }

    @Test
    fun `pictures that fail fail no member list`() = runTest {
        val h = harness()
        h.serverLists(listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann)))
        every { h.avatars.noteRoster(any(), any()) } throws IllegalStateException("can't")
        every { h.avatars.scheduleShareCheck() } throws IllegalStateException("can't")
        assertTrue(h.repository.refreshMembers(fam).isSuccess)
    }

    /** What happened, in order: the server's answer to a rotation, and each look at what is shared. */
    private fun TrustHarness.record(): MutableList<String> {
        val events = mutableListOf<String>()
        every { avatars.scheduleShareCheck() } answers { events += "look" }
        return events
    }

    private fun MutableList<String>.after(event: String) = drop(indexOf(event) + 1)

    @Test
    fun `this phone's own rotation, landed, looks at what this account shares - a refused one doesn't`() = runTest {
        for ((answer, looks) in listOf(200 to true, 500 to false)) {
            val h = harness()
            h.serverLists(listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann)))
            val events = h.record()
            coEvery { h.tracksApi.rotateCircleKeys(fam, any()) } answers {
                events += "rotated"
                if (answer == 200) Response.success(ApiResponse(success = true, data = RotateKeysResponse(newKeyVersion = 4), error = null))
                else Response.error(answer, "".toResponseBody(null))
            }
            h.repository.autoRotateIfNeeded(fam)
            assertTrue("$answer", "rotated" in events)
            assertEquals("$answer", looks, "look" in events.after("rotated"))
        }
    }

    @Test
    fun `an eject, landed, does too - a refused one doesn't`() = runTest {
        for ((answer, looks) in listOf(200 to true, 409 to false)) {
            val h = harness()
            h.serverLists(listOf(h.rosterMember(me, role = "owner"), h.rosterMember(ann), h.rosterMember(eve)))
            val events = h.record()
            coEvery { h.tracksApi.ejectAndRotate(fam, any()) } answers {
                events += "ejected"
                if (answer == 200) Response.success(ApiResponse(success = true, data = EjectAndRotateResponse(4, eve), error = null))
                else Response.error(answer, "".toResponseBody(null))
            }
            assertEquals("$answer", looks, h.repository.ejectMember(fam, eve).isSuccess)
            assertTrue("$answer", "ejected" in events)
            assertEquals("$answer", looks, "look" in events.after("ejected"))
        }
    }

    @Test
    fun `a circle left or gone takes what its list named`() = runTest {
        val h = harness()
        coEvery { h.circleDao.deleteById(fam) } returns Unit
        h.repository.deleteLocalCircle(fam)
        verify(exactly = 1) { h.avatars.forgetCircle(fam) }
        h.repository.forgetCircleHere(fam)
        verify(exactly = 2) { h.avatars.forgetCircle(fam) }
    }

    // ---- read where it is ----

    private fun source(path: String) = File("src/main/java/com/pingolin/track/$path").readText()

    /** [text] without its comments. */
    private fun code(text: String) = text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")

    private val circles = source("domain/repository/CircleRepository.kt")

    /** [signature]'s body in [circles], up to the next member. */
    private fun body(signature: String): String {
        val start = circles.indexOf(signature)
        assertTrue("$signature not found", start >= 0)
        val next = Regex("""\n    (?:suspend |private |internal |override )*fun """).find(circles, start + signature.length)
        return circles.substring(start, next?.range?.first ?: circles.length)
    }

    @Test
    fun `every way a circle's key moves here looks at what this account shares`() {
        // An import that moved a circle's version, beside the sealed name's.
        assertTrue(circles.contains("                    scheduleOwnNameSeal(moved)\n                    // And its picture's key; the pictures there that didn't open are tried again.\n                    runCatching { avatars.get().keysMoved(moved) }\n"))
        // This phone's own rotation, and an eject.
        assertTrue(circles.contains("            scheduleOwnNameSeal(listOf(circleId))\n            // And its picture's key.\n            scheduleAvatarShares()\n"))
        assertTrue(body("suspend fun ejectMember(").contains("scheduleAvatarShares()"))
        // A circle made or joined, and the end of every circle list read.
        assertTrue(body("suspend fun createCircle(").contains("try { uploadEncryptedDisplayNames() } catch (_: Exception) {}\n                scheduleAvatarShares()"))
        assertTrue(body("suspend fun acceptInvite(").contains("uploadEncryptedDisplayNames()\n                scheduleAvatarShares()"))
        for (list in listOf("suspend fun refreshCircles(", "suspend fun loadInitialCircles(", "suspend fun loadMoreCircles(")) {
            assertTrue(list, body(list).contains("            scheduleAvatarShares()\n\n            Result.success(circles)"))
        }
        assertTrue(body("private suspend fun refreshMembersAndJudge(").contains("scheduleAvatarShares()"))
    }

    @Test
    fun `a sign-out, chosen or forced, drops the opened pictures - whom this account hides stays`() {
        val auth = source("domain/repository/AuthRepository.kt")
        val chosen = code(auth.substring(auth.indexOf("suspend fun clearLocalData()"))).substringBefore("suspend fun getCurrentUser()")
        assertTrue(chosen.contains("runCatching { avatarRepository.get().wipeInMemory() }"))
        assertTrue("before the session goes", chosen.indexOf("avatarRepository.get().wipeInMemory()") < chosen.indexOf("sessionManager.clearSession()"))
        val app = source("TrackApplication.kt")
        val forced = app.substring(app.indexOf("setForceLogoutStopCallback {")).substringBefore("\n        }\n")
        assertTrue(forced.contains("runCatching { avatarRepository.get().wipeInMemory() }"))
        for (text in listOf(chosen, forced)) assertFalse(text.contains("HiddenPhotoStore"))
        // Dropped for another account, and with this one's erasure (RetainedTrustTest).
        val users = File("src/main/java").walkTopDown().filter { it.extension == "kt" && code(it.readText()).contains("HiddenPhotoStore.") }.map { it.name }.toSet()
        assertEquals(setOf("AvatarRepository.kt", "RetainedTrust.kt"), users)
    }

    @Test
    fun `pictures are fetched only for the app's own screens, while one is in front`() {
        val main = code(source("ui/main/MainActivity.kt"))
        fun part(from: String) = main.substring(main.indexOf(from)).substringBefore("\n    }\n")
        assertTrue(part("override fun onStart()").contains("avatarRepository.get().setInFront(this, !isAppLocked)"))
        assertTrue(part("override fun onStop()").contains("avatarRepository.get().setInFront(this, false)"))
        assertTrue(part("private fun onUnlockSuccess()").contains("avatarRepository.get().setInFront(this, true)"))
        // Read once the session is validated, never before.
        val validated = part("private fun validateSessionAndInitialize()")
        assertTrue(validated.indexOf("authRepository.validateSession()") in 0 until validated.indexOf("avatarRepository.get().start()"))

        // Nothing that runs without a screen knows of them.
        val users = File("src/main/java/com/pingolin/track").walkTopDown()
            .filter { it.extension == "kt" && Regex("""\b(AvatarRepository|avatarRepository|avatars)\b""").containsMatchIn(code(it.readText())) }
            .map { it.relativeTo(File("src/main/java/com/pingolin/track")).path.substringBeforeLast('/') }.toSet()
        for (background in listOf("service", "worker", "receiver")) assertFalse(background, users.any { it.startsWith(background) })
        val calls = File("src/main/java").walkTopDown().filter { it.extension == "kt" && !it.path.contains("/data/remote/") }
            .filter { Regex("""\.(getOwnAvatar|getCircleAvatars|getMemberAvatar|putAvatar|putAvatarShare|deleteAvatar)\(""").containsMatchIn(code(it.readText())) }
            .map { it.name }.toSet()
        assertEquals("the one place that asks the server", setOf("AvatarRepository.kt"), calls)
    }

    @Test
    fun `pictures are in memory only - no file, no preference, no table`() {
        val holders = listOf("domain/repository/AvatarRepository.kt", "ui/photo/OwnPhotoViewModel.kt", "ui/photo/MemberPicture.kt") +
            listOf("ChosenPhotos", "SavedPicture", "ReceivedPicture", "JpegHeader").map { "domain/avatars/$it.kt" }
        for (holder in holders) {
            val text = code(source(holder))
            for (kept in listOf("cacheDir", "filesDir", "externalCacheDir", "openFileOutput", "FileOutputStream", "createTempFile", "getSharedPreferences", "DiskLruCache", "@Entity", "diskCache")) {
                assertFalse("$holder: $kept", text.contains(kept))
            }
        }
        assertFalse(Regex("avatar", RegexOption.IGNORE_CASE).containsMatchIn(code(source("data/local/entity/Entities.kt"))))
        assertFalse(Regex("avatar", RegexOption.IGNORE_CASE).containsMatchIn(code(source("data/local/TrackDatabase.kt"))))
    }
}
