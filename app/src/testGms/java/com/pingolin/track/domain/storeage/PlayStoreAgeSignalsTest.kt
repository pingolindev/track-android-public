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
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.ApplicableAgeFeaturesResult
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.model.ApplicableAgeFeature
import com.google.android.play.agesignals.model.SignificantChangeStatus
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

/**
 * Play Age Signals through Google's own FakeAgeSignalsManager: each answer,
 * each error, and a supervised user with each significant-change status, read as the app reads it (as Note Android
 * does: not eligible, nothing shared, failed, answered) and judged against an account's group.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlayStoreAgeSignalsTest {

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val now = 1_800_000_000_000L

    private fun mandatory() = ApplicableAgeFeaturesResult.builder().setFeatures(setOf(ApplicableAgeFeature.MANDATORY_SHARING)).build()

    private fun access(status: Int) = AgeSignalsAccessResult.builder().setAgeSignalsStatus(status).build()

    /** A fake where sharing is mandatory and the access is [status], answering [result]. */
    private fun fake(status: Int = AgeSignalsStatus.SHARED, result: AgeSignalsResult? = null) = FakeAgeSignalsManager().apply {
        setNextApplicableAgeFeaturesResult(mandatory())
        setNextAgeSignalsAccessResult(access(status))
        if (result != null) setNextAgeSignalsResult(result)
    }

    private suspend fun ask(store: FakeAgeSignalsManager): StoreAsk =
        PlayStoreAgeSignals(activity.applicationContext).also { it.manager = { store } }.ask(activity)

    /** The answer of an ask that got one. */
    private suspend fun answer(store: FakeAgeSignalsManager): StoreAnswer = (ask(store) as StoreAsk.Answered).answer

    private fun range(lower: Int, upper: Int?) = AgeSignalsResult.builder().setAgeLower(lower).setAgeUpper(upper)

    @Test
    fun `outside the states where sharing is mandatory nothing more is asked, and it isn't an ask`() = runTest {
        val manager = FakeAgeSignalsManager().apply {
            setNextApplicableAgeFeaturesResult(ApplicableAgeFeaturesResult.builder().setFeatures(emptySet()).build())
            // Set, but must not be reached: no prompt, no request for access.
            setNextRequestAgeSignalsAccessException(AgeSignalsException(AgeSignalsErrorCode.INTERNAL_ERROR))
        }
        assertSame(StoreAsk.NotEligible, ask(manager))
    }

    @Test
    fun `not shared and verification required are an ask that shares nothing`() = runTest {
        for (status in listOf(AgeSignalsStatus.NOT_SHARED, AgeSignalsStatus.VERIFICATION_REQUIRED)) {
            val fake = fake(status).apply {
                // Not reached.
                setNextAgeSignalsException(AgeSignalsException(AgeSignalsErrorCode.INTERNAL_ERROR))
            }
            assertSame("status $status", StoreAsk.NothingShared, ask(fake))
        }
    }

    @Test
    fun `an error that means Play can't answer here is no ask, any other failed, wherever it comes`() = runTest {
        val noAnswerHere = listOf(
            AgeSignalsErrorCode.API_NOT_AVAILABLE, AgeSignalsErrorCode.PLAY_STORE_NOT_FOUND,
            AgeSignalsErrorCode.PLAY_SERVICES_NOT_FOUND, AgeSignalsErrorCode.APP_NOT_OWNED,
            AgeSignalsErrorCode.SDK_VERSION_OUTDATED, AgeSignalsErrorCode.DEVICE_NOT_SUPPORTED,
        )
        val passing = listOf(
            AgeSignalsErrorCode.NETWORK_ERROR, AgeSignalsErrorCode.CANNOT_BIND_TO_SERVICE,
            AgeSignalsErrorCode.PLAY_STORE_VERSION_OUTDATED, AgeSignalsErrorCode.PLAY_SERVICES_VERSION_OUTDATED,
            AgeSignalsErrorCode.CLIENT_TRANSIENT_ERROR, AgeSignalsErrorCode.INTERNAL_ERROR, -12345,
        )
        assertEquals(noAnswerHere.toSet(), PlayStoreAgeSignals.NO_ANSWER_HERE)
        for ((codes, expected) in listOf(noAnswerHere to StoreAsk.NotEligible, passing to StoreAsk.Failed)) {
            for (code in codes) {
                val atFeatures = FakeAgeSignalsManager().apply { setNextApplicableAgeFeaturesException(AgeSignalsException(code)) }
                assertSame("features $code", expected, ask(atFeatures))
                val atAccess = FakeAgeSignalsManager().apply {
                    setNextApplicableAgeFeaturesResult(mandatory())
                    setNextRequestAgeSignalsAccessException(AgeSignalsException(code))
                }
                assertSame("access $code", expected, ask(atAccess))
                val atCheck = fake().apply { setNextAgeSignalsException(AgeSignalsException(code)) }
                assertSame("check $code", expected, ask(atCheck))
            }
        }
        // Anything else thrown (an unconfigured fake throws): failed.
        assertSame(StoreAsk.Failed, ask(FakeAgeSignalsManager()))
    }

    @Test
    fun `a range is read by its lower bound, and judged younger, the same or older`() = runTest {
        val teen = answer(fake(result = range(13, 15).build()))
        assertEquals(AgeGroup.FROM_13_TO_15, teen.group)
        assertEquals(AgeGroup.FROM_13_TO_15, StoreAgeRule.younger(teen, AgeGroup.ADULT))
        assertTrue(StoreAgeRule.sameOrOlder(teen, AgeGroup.FROM_13_TO_15))
        assertTrue(StoreAgeRule.sameOrOlder(teen, AgeGroup.UNDER_13))

        val child = answer(fake(result = range(0, 12).build()))
        assertEquals(AgeGroup.UNDER_13, child.group)
        val adult = answer(fake(result = range(18, null).build()))
        assertEquals(AgeGroup.ADULT, adult.group)
        assertNull(StoreAgeRule.younger(adult, AgeGroup.FROM_16_TO_17))
        // Not supervised: no status, no install id.
        assertFalse(adult.supervised)
        assertNull(adult.installId)
    }

    @Test
    fun `an answer with no lower bound is still an answer, with no age`() = runTest {
        val none = answer(fake(result = AgeSignalsResult.builder().build()))
        assertNull(none.group)
    }

    @Test
    fun `a supervised user with each significant-change status, and unspecified is none`() = runTest {
        val changes = listOf(SignificantChange("privacy-1.1", now - 1000))
        fun supervised(status: Int, approvedAt: Long?) = range(13, 15)
            .setSignificantChangeStatus(status)
            .setSignificantChangeApprovalDate(approvedAt?.let(::Date))
            .setInstallId("install-1")
            .build()

        val approved = answer(fake(result = supervised(SignificantChangeStatus.APPROVED, now)))
        assertTrue(approved.supervised)
        assertEquals("install-1", approved.installId)
        assertEquals(now, approved.significantChangeApprovalAtMs)
        assertNull(StoreAgeRule.changeAwaitingParent(approved, changes, now))
        assertTrue(StoreAgeRule.sendsInstallId(approved, wanted = true))

        // Approved through an earlier day: waiting.
        val approvedBefore = answer(fake(result = supervised(SignificantChangeStatus.APPROVED, now - 2 * 24 * 60 * 60 * 1000L)))
        assertEquals("privacy-1.1", StoreAgeRule.changeAwaitingParent(approvedBefore, changes, now)?.id)

        for (status in listOf(SignificantChangeStatus.PENDING, SignificantChangeStatus.DECLINED)) {
            val held = answer(fake(result = supervised(status, null)))
            assertTrue("status $status", held.supervised)
            assertEquals("status $status", "privacy-1.1", StoreAgeRule.changeAwaitingParent(held, changes, now)?.id)
        }
        // UNSPECIFIED, as Note Android reads it: not a supervised user.
        val unspecified = answer(fake(result = supervised(SignificantChangeStatus.UNSPECIFIED, null)))
        assertFalse(unspecified.supervised)
        assertNull(StoreAgeRule.changeAwaitingParent(unspecified, changes, now))
    }

    @Test
    fun `a dev scenario answers each case`() = runTest {
        suspend fun scenario(s: StoreAgeScenario) = ask(PlayStoreAgeSignals.scenarioManager(s) as FakeAgeSignalsManager)
        suspend fun answered(s: StoreAgeScenario) = (scenario(s) as StoreAsk.Answered).answer
        assertSame(StoreAsk.NotEligible, scenario(StoreAgeScenario.NOT_MANDATORY))
        assertSame(StoreAsk.NothingShared, scenario(StoreAgeScenario.NOT_SHARED))
        assertSame(StoreAsk.NothingShared, scenario(StoreAgeScenario.VERIFICATION_REQUIRED))
        assertSame(StoreAsk.NotEligible, scenario(StoreAgeScenario.APP_NOT_OWNED))
        assertSame(StoreAsk.Failed, scenario(StoreAgeScenario.NETWORK_ERROR))
        assertEquals(AgeGroup.UNDER_13, answered(StoreAgeScenario.UNDER_13).group)
        assertEquals(AgeGroup.FROM_13_TO_15, answered(StoreAgeScenario.FROM_13_TO_15).group)
        assertEquals(AgeGroup.FROM_16_TO_17, answered(StoreAgeScenario.FROM_16_TO_17).group)
        assertEquals(AgeGroup.ADULT, answered(StoreAgeScenario.ADULT).group)
        val pending = answered(StoreAgeScenario.SUPERVISED_PENDING)
        assertEquals(SignificantChangeStatus.PENDING, pending.significantChangeStatus)
        assertEquals(PlayStoreAgeSignals.SCENARIO_INSTALL_ID, pending.installId)
        assertNull(pending.significantChangeApprovalAtMs)
        val approved = answered(StoreAgeScenario.SUPERVISED_APPROVED)
        assertEquals(SignificantChangeStatus.APPROVED, approved.significantChangeStatus)
        assertTrue(approved.significantChangeApprovalAtMs != null)
        assertEquals(SignificantChangeStatus.DECLINED, answered(StoreAgeScenario.SUPERVISED_DECLINED).significantChangeStatus)
    }
}
