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

import android.app.Activity
import android.content.Context
import com.pingolin.track.data.remote.api.AuthApi
import com.pingolin.track.data.remote.dto.AuthConfigResponse
import com.pingolin.track.data.remote.dto.SignificantChangeResponse
import com.pingolin.track.data.remote.dto.StoreInstallRequest
import com.pingolin.track.util.SessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.File
import java.nio.file.Files

/**
 * When the app asks the store and what it does with the answer: the triggers, the first launch's answer
 * taken by a sign-in within 10 minutes, the hold and its screen's fresh looks, the install id
 * while auth wants it, and what is kept.
 */
class StoreAgeCheckTest {

    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val day = 24L * 60 * 60 * 1000
    private var now = 1_800_000_000_000L
    private var elapsed = 1_000_000L

    private lateinit var dir: File
    private lateinit var marks: StoreAgeMarks

    /** How the next ask goes (an ask that reached the store and shared nothing, unless a test says); how often. */
    private var next: StoreAsk = StoreAsk.NothingShared
    private var asked = 0
    private var asks = true

    private val signals = object : StoreAgeSignals {
        override val asks: Boolean get() = this@StoreAgeCheckTest.asks
        override suspend fun ask(activity: Activity): StoreAsk {
            asked++
            return next
        }
    }

    private var signedIn = true
    private var minor = false
    private var ageGroup: String? = null
    private var wanted = false
    private val session = mockk<SessionManager>(relaxed = true).also {
        every { it.isLoggedIn() } answers { signedIn }
        every { it.getUserId() } answers { if (signedIn) me else null }
        every { it.isMinor() } answers { minor }
        every { it.getMinorAgeGroup() } answers { ageGroup }
        every { it.isStoreInstallWanted() } answers { wanted }
    }

    private var changes: List<SignificantChangeResponse>? = emptyList()
    private val installs = mutableListOf<StoreInstallRequest>()

    /** What store-install answers: kept, or not yet. */
    private var keptAnswer = """{"success":true,"data":{"kept":true,"reason":null}}"""
    private val api = mockk<AuthApi>().also { api ->
        coEvery { api.getConfig() } answers {
            val list = changes
            if (list == null) Response.error(503, "{}".toResponseBody()) else Response.success(AuthConfigResponse(null, null, list))
        }
        val sent = slot<StoreInstallRequest>()
        coEvery { api.storeInstall(capture(sent)) } answers {
            installs += sent.captured
            Response.success(keptAnswer.toResponseBody())
        }
    }

    private var stops = 0
    private val activity = mockk<Activity>(relaxed = true)

    private fun check(): StoreAgeCheck = StoreAgeCheck(mockk<Context>(relaxed = true), signals, session, api).also {
        it.marks = marks
        it.clock = { now }
        it.elapsed = { elapsed }
        it.stopTracking = { stops++ }
    }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("store-age").toFile()
        marks = StoreAgeMarks { dir }
        StoreAgeCheck.signInPending = false
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        StoreAgeCheck.signInPending = false
    }

    private fun shared(lower: Int?, status: Int? = null, approvedAt: Long? = null, installId: String? = null) =
        StoreAsk.Answered(StoreAnswer(lower, status, approvedAt, installId))

    private fun change(id: String, at: Long) = SignificantChangeResponse(id, java.time.Instant.ofEpochMilli(at).toString())

    private val younger = StoreAgeMarks.Hold("aaaaaaaa-0000-4000-8000-000000000001", StoreAgeMarks.Hold.Kind.YOUNGER)

    // ---- the triggers ----

    @Test
    fun `T1 asks at the first launch, marks it, and doesn't ask again at the next`() = runTest {
        val check = check()
        assertTrue(check.dueBeforeStart())
        check.runDue(activity)
        assertEquals(1, asked)
        assertTrue(marks.launchedBefore())
        assertEquals(now, marks.lastAskAtMs())
        assertFalse(check.dueBeforeStart())
        now += day
        check.runDue(activity)
        assertEquals(1, asked)
    }

    @Test
    fun `T1 signed out keeps its answer for a sign-in within 10 minutes, which asks nothing more`() = runTest {
        signedIn = false
        next = shared(13)
        val check = check()
        check.runDue(activity)
        assertEquals(1, asked)
        // Signed out: nothing is held, the answer waits.
        assertNull(marks.youngerHold())
        assertNull(marks.changeHold())

        signedIn = true
        StoreAgeCheck.noteSignIn()
        next = StoreAsk.Failed
        elapsed += 5 * 60_000
        now += 5 * 60_000
        assertTrue(check.dueBeforeStart())
        val hold = check.runDue(activity)
        assertEquals("T2 took T1's answer", 1, asked)
        assertEquals(younger, hold)
        assertFalse(StoreAgeCheck.signInPending)
        assertEquals(1, stops)
    }

    @Test
    fun `a sign-in more than 10 minutes after T1 asks again`() = runTest {
        signedIn = false
        next = shared(13)
        val check = check()
        check.runDue(activity)
        signedIn = true
        StoreAgeCheck.noteSignIn()
        next = shared(18)
        elapsed += 11 * 60_000
        now += 11 * 60_000
        assertNull(check.runDue(activity))
        assertEquals(2, asked)
        assertEquals(now, marks.lastAskAtMs())
    }

    @Test
    fun `T3 asks a year after the last ask, on a return to the front`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - StoreAskSchedule.YEAR_MS + day)
        val check = check()
        check.runDue(activity)
        assertEquals(0, asked)
        now += day
        check.runDue(activity)
        assertEquals(1, asked)
    }

    @Test
    fun `T4 asks at the first launch after a change takes effect, and a supervised user's parent hasn't approved it`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - 3 * day)
        changes = listOf(change("privacy-1.1", now - day))
        minor = true
        ageGroup = "13_15"
        next = shared(13, status = 2)
        val check = check()
        // Not decided before the start (it needs the network): asked on the return.
        assertFalse(check.dueBeforeStart())
        val hold = check.runDue(activity)
        assertEquals(1, asked)
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), hold)
        assertEquals("privacy-1.1", marks.changeHold())
        assertEquals(1, stops)
        // Asked once: the next launch doesn't ask.
        check.runDue(activity)
        assertEquals(1, asked)
    }

    @Test
    fun `a change this process has read holds the start when it takes effect`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - 3 * day)
        changes = listOf(change("privacy-1.0", now - day), change("privacy-1.1", now + 60 * 60_000))
        val check = check()
        check.runDue(activity)
        assertEquals(1, asked)
        assertFalse(check.dueBeforeStart())
        // The next change takes effect while the list read is still fresh: the next start waits for its ask.
        now += 2 * 60 * 60_000
        elapsed += 30 * 60_000
        assertTrue(check.dueBeforeStart())
    }

    @Test
    fun `a dev build's supervised scenario brings a change of today, whether the list is read or kept`() = runTest {
        val context = mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it }
        every { context.noBackupFilesDir } returns dir
        File(dir, "store_age_dev_scenario").writeText(StoreAgeScenario.SUPERVISED_PENDING.wire)
        val check = StoreAgeCheck(context, signals, session, api).also {
            it.marks = marks
            it.clock = { now }
            it.elapsed = { elapsed }
            it.stopTracking = { stops++ }
        }
        marks.markLaunched()
        minor = true
        ageGroup = "13_15"
        // Auth's list is empty on dev; a first check reads it, and holds nothing for a person who isn't supervised.
        StoreAgeCheck.noteSignIn()
        next = shared(13)
        assertNull(check.runDue(activity))
        // The next check, the list kept: a supervised person with no approval waits for the change of today.
        StoreAgeCheck.noteSignIn()
        next = shared(13, status = 2)
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, StoreAgeScenario.TEST_CHANGE_ID), check.runDue(activity))
        // Approved today (the change's day): lifted.
        next = shared(13, status = 1, approvedAt = now)
        assertEquals(StoreAgeCheck.Look.Lifted, check.lookAgain(activity))
    }

    @Test
    fun `a build that never asks keeps nothing`() = runTest {
        asks = false
        val check = check()
        assertFalse(check.dueBeforeStart())
        assertNull(check.runDue(activity))
        assertEquals(0, asked)
        assertFalse(marks.launchedBefore())
        assertNull(marks.lastAskAtMs())
    }

    @Test
    fun `the significant changes are read with the triggers, and a failed read asks nothing for T4`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - 3 * day)
        changes = null
        assertNull(check().runDue(activity))
        assertEquals(0, asked)
        coVerify(atLeast = 1) { api.getConfig() }
    }

    // ---- what an answer does ----

    @Test
    fun `the same or older does nothing, and lifts a hold a check put up`() = runTest {
        marks.markLaunched()
        marks.holdYounger(me)
        StoreAgeCheck.noteSignIn()
        next = shared(18)
        assertNull(check().runDue(activity))
        assertNull(marks.youngerHold())
        assertEquals(0, stops)
    }

    @Test
    fun `no answer changes nothing, a hold included, and the next trigger asks again`() = runTest {
        for (outcome in listOf(StoreAsk.Failed, StoreAsk.NotEligible, StoreAsk.NothingShared, shared(null))) {
            marks.markLaunched()
            marks.holdYounger(me)
            StoreAgeCheck.noteSignIn()
            next = outcome
            asked = 0
            val check = check()
            assertEquals("$outcome", younger, check.runDue(activity))
            assertEquals(1, asked)
            StoreAgeCheck.noteSignIn()
            check.runDue(activity)
            assertEquals(2, asked)
        }
    }

    @Test
    fun `another account's younger-age hold holds nobody`() = runTest {
        marks.holdYounger("bbbbbbbb-0000-4000-8000-000000000002")
        assertNull(check().hold())
        assertNull(marks.holdFor(me))
    }

    // ---- what is kept of an ask ----

    @Test
    fun `an ask Play couldn't make keeps no time, and the next open checks again beside the app`() = runTest {
        marks.markLaunched()
        next = StoreAsk.NotEligible
        val check = check()
        // Never answered: the open doesn't wait on it.
        assertFalse(check.dueBeforeStart())
        assertNull(check.runDue(activity))
        assertEquals(1, asked)
        assertNull("not an ask: no time", marks.lastAskAtMs())
        // The next open (a law that starts later is seen at once).
        now += 60_000
        check.runDue(activity)
        assertEquals(2, asked)
        assertNull(marks.lastAskAtMs())
        assertEquals(0, stops)
    }

    @Test
    fun `a failed ask keeps no time either, and nothing new holds`() = runTest {
        marks.markLaunched()
        next = StoreAsk.Failed
        val check = check()
        assertNull(check.runDue(activity))
        assertNull(marks.lastAskAtMs())
        check.runDue(activity)
        assertEquals(2, asked)
    }

    @Test
    fun `an ask that reached the store keeps its time, whether it shared nothing or answered`() = runTest {
        marks.markLaunched()
        next = StoreAsk.NothingShared
        val check = check()
        check.runDue(activity)
        assertEquals(now, marks.lastAskAtMs())
        // Asked: not again until the year, or a sign-in.
        now += day
        check.runDue(activity)
        assertEquals(1, asked)
        assertTrue("a recorded ask's year is waited for", run {
            now += StoreAskSchedule.YEAR_MS
            check.dueBeforeStart()
        })
        next = shared(18)
        check.runDue(activity)
        assertEquals(2, asked)
        assertEquals(now, marks.lastAskAtMs())
    }

    @Test
    fun `T1 that Play couldn't make keeps no time, and a sign-in within 10 minutes takes it`() = runTest {
        signedIn = false
        next = StoreAsk.NotEligible
        val check = check()
        check.runDue(activity)
        assertTrue(marks.launchedBefore())
        assertNull(marks.lastAskAtMs())
        signedIn = true
        StoreAgeCheck.noteSignIn()
        elapsed += 60_000
        now += 60_000
        check.runDue(activity)
        assertEquals("T2 took T1's", 1, asked)
        // Still never answered: the next open checks again.
        check.runDue(activity)
        assertEquals(2, asked)
    }

    @Test
    fun `T1 that failed is no answer for the sign-in, which asks again`() = runTest {
        signedIn = false
        next = StoreAsk.Failed
        val check = check()
        check.runDue(activity)
        signedIn = true
        StoreAgeCheck.noteSignIn()
        next = shared(13)
        elapsed += 60_000
        assertEquals(younger, check.runDue(activity))
        assertEquals(2, asked)
    }

    // ---- the significant change ----

    @Test
    fun `a change awaiting a parent holds whoever is signed in, stops sharing, and a sign-out leaves it`() = runTest {
        marks.markLaunched()
        StoreAgeCheck.noteSignIn()
        changes = listOf(change("privacy-1.1", now - day))
        minor = true
        ageGroup = "13_15"
        next = shared(13, status = 2)
        val check = check()
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), check.runDue(activity))
        assertEquals(1, stops)
        // Signed out, then another account: still held, with no ask.
        marks.releaseYounger()
        val other = "bbbbbbbb-0000-4000-8000-000000000002"
        every { session.getUserId() } returns other
        assertEquals(StoreAgeMarks.Hold(other, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), check().hold())
    }

    @Test
    fun `with a younger group and a change awaiting a parent, moving the account down leaves the change holding`() = runTest {
        marks.markLaunched()
        StoreAgeCheck.noteSignIn()
        changes = listOf(change("privacy-1.1", now - day))
        next = shared(13, status = 2)
        val check = check()
        // An adult's account: younger first.
        assertEquals(younger, check.runDue(activity))
        assertEquals("privacy-1.1", marks.changeHold())
        check.lowered()
        assertEquals(StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1"), check.hold())
    }

    @Test
    fun `not supervised any more lifts the change, and with the changes unread it stays`() = runTest {
        marks.markLaunched()
        marks.holdChange("privacy-1.1")
        minor = true
        ageGroup = "13_15"
        StoreAgeCheck.noteSignIn()
        changes = null
        next = shared(13, status = 1, approvedAt = now)
        val check = check()
        assertEquals("unread: can't be judged", StoreAgeMarks.Hold.Kind.CHANGE, check.runDue(activity)?.kind)
        StoreAgeCheck.noteSignIn()
        next = shared(13)
        assertNull("no status: not supervised", check.runDue(activity))
        assertNull(marks.changeHold())
    }

    // ---- the held screen's looks ----

    @Test
    fun `the screen a check opened takes its group from that check, then asks the store at each look`() = runTest {
        marks.markLaunched()
        StoreAgeCheck.noteSignIn()
        next = shared(13)
        val check = check()
        assertEquals(younger, check.runDue(activity))
        assertEquals(1, asked)
        // The screen's first look: the group handed over, no second ask.
        assertEquals(StoreAgeCheck.Look.Younger(AgeGroup.FROM_13_TO_15), check.lookAgain(activity))
        assertEquals(1, asked)
        // A minute on: the store again, whose answer gives the words.
        next = shared(8)
        assertEquals(StoreAgeCheck.Look.Younger(AgeGroup.UNDER_13), check.lookAgain(activity))
        assertEquals(2, asked)
        assertEquals(me, marks.youngerHold())
    }

    @Test
    fun `a look with no answer keeps the hold and says it can't check, a look that says older lifts it`() = runTest {
        marks.holdYounger(me)
        val check = check()
        for (outcome in listOf(StoreAsk.Failed, StoreAsk.NotEligible, StoreAsk.NothingShared, shared(null))) {
            next = outcome
            assertEquals("$outcome", StoreAgeCheck.Look.NoAnswer, check.lookAgain(activity))
            assertEquals(me, marks.youngerHold())
        }
        next = shared(18)
        assertEquals(StoreAgeCheck.Look.Lifted, check.lookAgain(activity))
        assertNull(marks.youngerHold())
    }

    @Test
    fun `the change screen's look lifts the hold once a parent approved, and not on no answer or unread changes`() = runTest {
        marks.holdChange("privacy-1.1")
        minor = true
        ageGroup = "13_15"
        val check = check()
        // The changes can't be read (and none were before): an approval can't be judged, the hold stays.
        changes = null
        next = shared(13, status = 1, approvedAt = now)
        assertEquals(StoreAgeCheck.Look.ChangeNeedsParent, check.lookAgain(activity))
        changes = listOf(change("privacy-1.1", now - day))
        next = StoreAsk.Failed
        assertEquals(StoreAgeCheck.Look.ChangeNeedsParent, check.lookAgain(activity))
        next = shared(13, status = 1, approvedAt = now - 2 * day)
        assertEquals("approved before the change took effect", StoreAgeCheck.Look.ChangeNeedsParent, check.lookAgain(activity))
        next = shared(13, status = 1, approvedAt = now)
        assertEquals(StoreAgeCheck.Look.Lifted, check.lookAgain(activity))
        assertNull(marks.changeHold())
    }

    @Test
    fun `Play's approval at 00 00 UTC of the change's day lifts a change published later that day`() = runTest {
        val day0 = java.time.Instant.parse("2027-01-12T00:00:00Z").toEpochMilli()
        now = java.time.Instant.parse("2027-01-12T18:00:00Z").toEpochMilli()
        marks.holdChange("privacy-1.1")
        minor = true
        ageGroup = "13_15"
        changes = listOf(change("privacy-1.1", java.time.Instant.parse("2027-01-12T15:30:00Z").toEpochMilli()))
        next = shared(13, status = 1, approvedAt = day0)
        assertEquals(StoreAgeCheck.Look.Lifted, check().lookAgain(activity))
        assertNull(marks.changeHold())
    }

    @Test
    fun `a moved-down account's hold goes`() = runTest {
        marks.holdYounger(me)
        val check = check()
        check.lowered()
        assertNull(marks.youngerHold())
        assertEquals(StoreAgeCheck.Look.Lifted, check.lookAgain(activity))
    }

    // ---- the install id ----

    @Test
    fun `while auth wants it, a check sends the install id and keeps only that it was kept`() = runTest {
        marks.markLaunched()
        minor = true
        ageGroup = "13_15"
        wanted = true
        StoreAgeCheck.noteSignIn()
        next = shared(13, status = 1, approvedAt = now, installId = "install-1")
        check().runDue(activity)
        assertEquals(listOf(StoreInstallRequest("google", "install-1")), installs)
        assertEquals(StoreAgeMarks.InstallSent.KEPT, marks.installSent(me))
        // Nothing of the id on the phone.
        assertFalse(dir.walkTopDown().filter { it.isFile }.any { it.readText().contains("install-1") })
    }

    @Test
    fun `not wanted, nothing is sent, an adult's included`() = runTest {
        marks.markLaunched()
        StoreAgeCheck.noteSignIn()
        next = shared(13, status = 1, approvedAt = now, installId = "install-1")
        minor = true
        ageGroup = "13_15"
        wanted = false
        check().runDue(activity)
        assertTrue(installs.isEmpty())
    }

    @Test
    fun `wanted and never sent, one extra ask gets it, and no other launch asks for it`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - day)
        minor = true
        ageGroup = "13_15"
        wanted = true
        keptAnswer = """{"success":true,"data":{"kept":false,"reason":"parent_notice_pending"}}"""
        next = shared(13, status = 1, approvedAt = now, installId = "install-1")
        val check = check()
        check.runDue(activity)
        assertEquals("the one extra ask", 1, asked)
        assertEquals(1, installs.size)
        assertEquals(StoreAgeMarks.InstallSent.TRIED, marks.installSent(me))
        // Not kept ("not yet"): no extra ask at the next launches; the next check sends it again.
        now += day
        check.runDue(activity)
        assertEquals(1, asked)
        StoreAgeCheck.noteSignIn()
        keptAnswer = """{"success":true,"data":{"kept":true,"reason":null}}"""
        check.runDue(activity)
        assertEquals(2, asked)
        assertEquals(2, installs.size)
        assertEquals(StoreAgeMarks.InstallSent.KEPT, marks.installSent(me))
    }

    @Test
    fun `when auth stops wanting it the mark goes, so the next time it is wanted asks again`() = runTest {
        marks.markLaunched()
        marks.setLastAskAtMs(now - day)
        marks.setInstallSent(me, StoreAgeMarks.InstallSent.KEPT)
        minor = true
        ageGroup = "13_15"
        val check = check()
        wanted = false
        check.runDue(activity)
        assertNull(marks.installSent(me))
        assertEquals(0, asked)
        wanted = true
        next = shared(13, status = 1, approvedAt = now, installId = "install-2")
        check.runDue(activity)
        assertEquals(1, asked)
        assertEquals(listOf(StoreInstallRequest("google", "install-2")), installs)
    }

    @Test
    fun `store-install's answer is read as kept only when it says so`() {
        assertTrue(StoreAgeCheck.kept("""{"success":true,"data":{"kept":true,"reason":null}}"""))
        assertFalse(StoreAgeCheck.kept("""{"success":true,"data":{"kept":false,"reason":"parent_notice_pending"}}"""))
        assertFalse(StoreAgeCheck.kept("""{"success":true,"data":{"kept":false,"reason":"not_a_minor"}}"""))
        assertFalse(StoreAgeCheck.kept("not json"))
        assertFalse(StoreAgeCheck.kept(null))
    }
}
