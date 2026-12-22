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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The store age checks' rules: the ask schedule, the groups, what an answer says. */
class StoreAgeTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    // ---- Groups ----

    @Test
    fun `the store's group is the one holding the lower bound`() {
        assertEquals(AgeGroup.UNDER_13, AgeGroup.ofLowerBound(0))
        assertEquals(AgeGroup.UNDER_13, AgeGroup.ofLowerBound(12))
        assertEquals(AgeGroup.FROM_13_TO_15, AgeGroup.ofLowerBound(13))
        assertEquals(AgeGroup.FROM_13_TO_15, AgeGroup.ofLowerBound(15))
        assertEquals(AgeGroup.FROM_16_TO_17, AgeGroup.ofLowerBound(16))
        assertEquals(AgeGroup.FROM_16_TO_17, AgeGroup.ofLowerBound(17))
        assertEquals(AgeGroup.ADULT, AgeGroup.ofLowerBound(18))
        assertEquals(AgeGroup.ADULT, AgeGroup.ofLowerBound(21))
        // A band that spans two groups (another region's 14-17) gives the younger one.
        assertEquals(AgeGroup.FROM_13_TO_15, AgeGroup.ofLowerBound(14))
    }

    @Test
    fun `the account's group is 18 plus without a minor, else its age group`() {
        assertEquals(AgeGroup.ADULT, AgeGroup.ofAccount(minor = false, ageGroup = null))
        assertEquals(AgeGroup.ADULT, AgeGroup.ofAccount(minor = false, ageGroup = "13_15"))
        assertEquals(AgeGroup.UNDER_13, AgeGroup.ofAccount(minor = true, ageGroup = "under_13"))
        assertEquals(AgeGroup.FROM_13_TO_15, AgeGroup.ofAccount(minor = true, ageGroup = "13_15"))
        assertEquals(AgeGroup.FROM_16_TO_17, AgeGroup.ofAccount(minor = true, ageGroup = "16_17"))
        // A minor with a group this app doesn't know, or none: nothing is compared.
        assertNull(AgeGroup.ofAccount(minor = true, ageGroup = null))
        assertNull(AgeGroup.ofAccount(minor = true, ageGroup = "18_plus"))
        assertNull(AgeGroup.ofAccount(minor = true, ageGroup = "12_14"))
    }

    // ---- The ask schedule ----

    private fun due(
        signedIn: Boolean = true,
        launchedBefore: Boolean = true,
        lastAsk: Long? = now - day,
        signIn: Boolean = false,
        changes: List<Long> = emptyList(),
    ) = StoreAskSchedule.due(now, signedIn, launchedBefore, lastAsk, signIn, changes)

    @Test
    fun `T1 the first launch after install asks, signed in or not`() {
        assertEquals(StoreTrigger.FIRST_LAUNCH, due(launchedBefore = false, signedIn = false, lastAsk = null))
        assertEquals(StoreTrigger.FIRST_LAUNCH, due(launchedBefore = false, signedIn = true, lastAsk = null))
        // T1 comes first even with a sign-in pending.
        assertEquals(StoreTrigger.FIRST_LAUNCH, due(launchedBefore = false, signIn = true))
    }

    @Test
    fun `signed out, only T1 asks`() {
        assertNull(due(signedIn = false, lastAsk = null))
        assertNull(due(signedIn = false, signIn = true))
        assertNull(due(signedIn = false, lastAsk = now - 2 * StoreAskSchedule.YEAR_MS))
    }

    @Test
    fun `T2 each sign-in asks`() {
        assertEquals(StoreTrigger.SIGN_IN, due(signIn = true, lastAsk = now - 1000))
    }

    @Test
    fun `T3 asks once the last ask is a year old, never sooner`() {
        assertNull(due(lastAsk = now - StoreAskSchedule.YEAR_MS + 1))
        assertEquals(StoreTrigger.YEARLY, due(lastAsk = now - StoreAskSchedule.YEAR_MS))
        assertEquals(StoreTrigger.YEARLY, due(lastAsk = null))
        assertNull(due(lastAsk = now - 1000))
    }

    @Test
    fun `a last ask far ahead of the clock is a clock that went back - asked again`() {
        assertNull(due(lastAsk = now + 1000))
        assertEquals(StoreTrigger.YEARLY, due(lastAsk = now + 2 * day))
    }

    @Test
    fun `T4 asks at the first launch on or after a change takes effect`() {
        // Took effect since the last ask: asked.
        assertEquals(StoreTrigger.CHANGE, due(lastAsk = now - 3 * day, changes = listOf(now - day)))
        assertEquals(StoreTrigger.CHANGE, due(lastAsk = now - 3 * day, changes = listOf(now)))
        // Asked since, or not in effect yet: not.
        assertNull(due(lastAsk = now - day, changes = listOf(now - 3 * day)))
        assertNull(due(lastAsk = now - day, changes = listOf(now + day)))
        // Exactly at the last ask: that ask read it.
        assertNull(due(lastAsk = now - day, changes = listOf(now - day)))
    }

    @Test
    fun `T2 takes T1's answer within 10 minutes in the same process`() {
        assertTrue(StoreAskSchedule.reusesFirstLaunch(nowElapsedMs = 100_000, firstAskElapsedMs = 100_000))
        assertTrue(StoreAskSchedule.reusesFirstLaunch(nowElapsedMs = 100_000 + 9 * 60_000, firstAskElapsedMs = 100_000))
        assertFalse(StoreAskSchedule.reusesFirstLaunch(nowElapsedMs = 100_000 + 10 * 60_000, firstAskElapsedMs = 100_000))
        assertFalse(StoreAskSchedule.reusesFirstLaunch(nowElapsedMs = 100_000, firstAskElapsedMs = null))
        // A clock that went back (another boot): not this process's.
        assertFalse(StoreAskSchedule.reusesFirstLaunch(nowElapsedMs = 50_000, firstAskElapsedMs = 100_000))
    }

    // ---- What an answer says ----

    private fun answer(lower: Int?, status: Int? = null, approvedAt: Long? = null, installId: String? = null) =
        StoreAnswer(lower, status, approvedAt, installId)

    @Test
    fun `a younger store group holds the app, the same or older does nothing`() {
        // Younger.
        assertEquals(AgeGroup.FROM_13_TO_15, StoreAgeRule.younger(answer(13), AgeGroup.ADULT))
        assertEquals(AgeGroup.UNDER_13, StoreAgeRule.younger(answer(8), AgeGroup.FROM_16_TO_17))
        assertEquals(AgeGroup.FROM_16_TO_17, StoreAgeRule.younger(answer(16), AgeGroup.ADULT))
        assertFalse(StoreAgeRule.sameOrOlder(answer(13), AgeGroup.ADULT))
        // The same.
        assertNull(StoreAgeRule.younger(answer(13), AgeGroup.FROM_13_TO_15))
        assertTrue(StoreAgeRule.sameOrOlder(answer(13), AgeGroup.FROM_13_TO_15))
        assertTrue(StoreAgeRule.sameOrOlder(answer(18), AgeGroup.ADULT))
        // Older: a store never moves anyone up.
        assertNull(StoreAgeRule.younger(answer(18), AgeGroup.FROM_13_TO_15))
        assertNull(StoreAgeRule.younger(answer(16), AgeGroup.UNDER_13))
        assertTrue(StoreAgeRule.sameOrOlder(answer(16), AgeGroup.UNDER_13))
    }

    @Test
    fun `no age in the answer, or an account group this app doesn't know, decides nothing`() {
        assertNull(StoreAgeRule.younger(answer(null), AgeGroup.ADULT))
        assertFalse(StoreAgeRule.sameOrOlder(answer(null), AgeGroup.ADULT))
        assertNull(answer(-1).group)
        assertNull(StoreAgeRule.younger(answer(8), null))
        assertFalse(StoreAgeRule.sameOrOlder(answer(18), null))
    }

    @Test
    fun `a supervised user whose parent hasn't approved the latest change is held, with each status`() {
        val changes = listOf(SignificantChange("privacy-1.0", now - 30 * day), SignificantChange("privacy-1.1", now - day))
        fun waiting(answer: StoreAnswer, list: List<SignificantChange> = changes) =
            StoreAgeRule.changeAwaitingParent(answer, list, now)?.id
        // Pending (2) and declined (3), no approval date: held for the latest change.
        assertEquals("privacy-1.1", waiting(answer(13, status = 2)))
        assertEquals("privacy-1.1", waiting(answer(13, status = 3)))
        // Approved (1) before the latest change took effect: an earlier one's approval, still held.
        assertEquals("privacy-1.1", waiting(answer(13, status = 1, approvedAt = now - 10 * day)))
        // Approved on or after it: nothing.
        assertNull(waiting(answer(13, status = 1, approvedAt = now - day)))
        assertNull(waiting(answer(13, status = 1, approvedAt = now)))
        // With no age in the answer, the change is still judged.
        assertEquals("privacy-1.1", waiting(answer(null, status = 2)))
    }

    @Test
    fun `Play's approval is the change's day at 00 00 UTC, so days are compared, not instants`() {
        val day0 = java.time.Instant.parse("2027-01-12T00:00:00Z").toEpochMilli()
        val sameDay = listOf(SignificantChange("privacy-1.1", java.time.Instant.parse("2027-01-12T15:30:00Z").toEpochMilli()))
        val at = java.time.Instant.parse("2027-01-13T09:00:00Z").toEpochMilli()
        // Approved at 00:00Z of the day the change took effect, later that day: approved.
        assertNull(StoreAgeRule.changeAwaitingParent(answer(13, status = 1, approvedAt = day0), sameDay, at))
        // Approved through the day before: still waiting.
        assertEquals(
            "privacy-1.1",
            StoreAgeRule.changeAwaitingParent(answer(13, status = 1, approvedAt = day0 - day), sameDay, at)?.id,
        )
        // The last moment of the day before, read in UTC whatever the phone's zone: still waiting.
        assertEquals(
            "privacy-1.1",
            StoreAgeRule.changeAwaitingParent(answer(13, status = 1, approvedAt = day0 - 1), sameDay, at)?.id,
        )
    }

    @Test
    fun `not supervised, or no change in effect, is nothing`() {
        val changes = listOf(SignificantChange("privacy-1.1", now - day))
        assertNull(StoreAgeRule.changeAwaitingParent(answer(13), changes, now))
        assertNull(StoreAgeRule.changeAwaitingParent(answer(13, status = 2), listOf(SignificantChange("later", now + day)), now))
        assertNull(StoreAgeRule.changeAwaitingParent(answer(13, status = 2), emptyList(), now))
    }

    @Test
    fun `the install id goes only while auth wants it, for a store answer under 18 with an id`() {
        assertTrue(StoreAgeRule.sendsInstallId(answer(13, status = 1, installId = "i-1"), wanted = true))
        assertFalse(StoreAgeRule.sendsInstallId(answer(13, status = 1, installId = "i-1"), wanted = false))
        assertFalse(StoreAgeRule.sendsInstallId(answer(18, installId = "i-1"), wanted = true))
        assertFalse("no age: not known to be under 18", StoreAgeRule.sendsInstallId(answer(null, installId = "i-1"), wanted = true))
        assertFalse(StoreAgeRule.sendsInstallId(answer(13), wanted = true))
        assertFalse(StoreAgeRule.sendsInstallId(answer(13, installId = " "), wanted = true))
    }

    @Test
    fun `only an ask that reached the store counts`() {
        assertTrue(StoreAsk.Answered(answer(13)).counted)
        assertTrue(StoreAsk.NothingShared.counted)
        assertFalse(StoreAsk.NotEligible.counted)
        assertFalse(StoreAsk.Failed.counted)
    }

    @Test
    fun `an answer says nothing of itself when printed`() {
        val answer = answer(13, status = 1, approvedAt = now, installId = "secret-install")
        assertEquals("StoreAnswer", answer.toString())
        assertEquals("StoreAsk.Answered", StoreAsk.Answered(answer).toString())
        assertEquals("Hold(younger)", StoreAgeMarks.Hold("a", StoreAgeMarks.Hold.Kind.YOUNGER).toString())
        assertEquals("Hold(change)", StoreAgeMarks.Hold("a", StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1").toString())
    }

    // ---- The confirm's words ----

    @Test
    fun `the confirm says what the change does, by what the account is now`() {
        // An adult.
        assertEquals(LowerConfirm.PARENT_AND_LEAVE, LowerConfirm.of(null, AgeGroup.FROM_16_TO_17))
        assertEquals(LowerConfirm.PARENT_AND_LEAVE, LowerConfirm.of(null, AgeGroup.UNDER_13))
        // An approved minor moving to under 13.
        assertEquals(LowerConfirm.PARENT_AND_LEAVE, LowerConfirm.of("approved", AgeGroup.UNDER_13))
        // Waiting for a parent already, whatever the target, a state this app doesn't know included.
        assertEquals(LowerConfirm.PARENT, LowerConfirm.of("awaiting_parent", AgeGroup.UNDER_13))
        assertEquals(LowerConfirm.PARENT, LowerConfirm.of("awaiting_parent", AgeGroup.FROM_13_TO_15))
        assertEquals(LowerConfirm.PARENT, LowerConfirm.of("unknown", AgeGroup.FROM_13_TO_15))
        // An approved 16 or 17 moving to 13 to 15.
        assertEquals(LowerConfirm.APPROVAL_STAYS, LowerConfirm.of("approved", AgeGroup.FROM_13_TO_15))
    }
}
