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
import android.util.Log
import com.google.android.play.agesignals.AgeSignalsAccessRequest
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsManager
import com.google.android.play.agesignals.AgeSignalsManagerFactory
import com.google.android.play.agesignals.AgeSignalsRequest
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.ApplicableAgeFeaturesRequest
import com.google.android.play.agesignals.ApplicableAgeFeaturesResult
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.model.ApplicableAgeFeature
import com.google.android.play.agesignals.model.SignificantChangeStatus
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import com.pingolin.track.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GMS: Play Age Signals. `getApplicableAgeFeatures()` first; only where it holds
 * MANDATORY_SHARING (the states whose law makes sharing mandatory), `requestAgeSignalsAccess(activity)`, which
 * shows nothing there, and then `checkAgeSignals()`. Anywhere else the app asks nothing more and shows nothing.
 *
 * How it went, as Note Android reads it too: not MANDATORY_SHARING, or an error that means Play can't answer for
 * this install or phone, is [StoreAsk.NotEligible]; NOT_SHARED and VERIFICATION_REQUIRED are
 * [StoreAsk.NothingShared]; any other error is [StoreAsk.Failed]; an answer is [StoreAsk.Answered]. Nothing of an
 * answer is logged.
 */
@Singleton
class PlayStoreAgeSignals @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : StoreAgeSignals {

    override val asks: Boolean = true

    /** Google Play's manager, or a dev build's chosen scenario. Tests hand their own. */
    internal var manager: () -> AgeSignalsManager = {
        val scenario = if (BuildConfig.STORE_AGE_SCENARIOS) StoreAgeScenario.current(context) else null
        scenario?.let(::scenarioManager) ?: AgeSignalsManagerFactory.create(context)
    }

    override suspend fun ask(activity: Activity): StoreAsk = try {
        val manager = manager()
        val features = manager.getApplicableAgeFeatures(ApplicableAgeFeaturesRequest.builder().build()).await()
        if (features.features()?.contains(ApplicableAgeFeature.MANDATORY_SHARING) != true) {
            StoreAsk.NotEligible
        } else {
            val access = manager.requestAgeSignalsAccess(AgeSignalsAccessRequest.builder().setActivity(activity).build()).await()
            when (access.ageSignalsStatus()) {
                AgeSignalsStatus.NOT_SHARED, AgeSignalsStatus.VERIFICATION_REQUIRED -> StoreAsk.NothingShared
                else -> StoreAsk.Answered(read(manager.checkAgeSignals(AgeSignalsRequest.builder().build()).await()))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AgeSignalsException) {
        // The code only (APP_NOT_OWNED for an install not made by Play, say): nothing of an answer.
        Log.d(TAG, "No answer from the store: ${e.errorCode}")
        if (e.errorCode in NO_ANSWER_HERE) StoreAsk.NotEligible else StoreAsk.Failed
    } catch (e: Exception) {
        Log.d(TAG, "No answer from the store: ${e.javaClass.simpleName}")
        StoreAsk.Failed
    }

    companion object {
        private const val TAG = "PlayStoreAgeSignals"

        /**
         * Errors that mean Play can't answer for this install or phone (no Play, not installed by Play, a library or
         * a phone it won't serve): not an ask. The others (no network, Play busy or out of date) failed.
         */
        internal val NO_ANSWER_HERE = setOf(
            AgeSignalsErrorCode.API_NOT_AVAILABLE,
            AgeSignalsErrorCode.PLAY_STORE_NOT_FOUND,
            AgeSignalsErrorCode.PLAY_SERVICES_NOT_FOUND,
            AgeSignalsErrorCode.APP_NOT_OWNED,
            AgeSignalsErrorCode.SDK_VERSION_OUTDATED,
            AgeSignalsErrorCode.DEVICE_NOT_SUPPORTED,
        )

        /** The answer as the app reads it. A status of UNSPECIFIED is none: not a supervised user. */
        internal fun read(result: AgeSignalsResult): StoreAnswer = StoreAnswer(
            ageLower = result.ageLower(),
            significantChangeStatus = result.significantChangeStatus()?.takeIf { it != SignificantChangeStatus.UNSPECIFIED },
            significantChangeApprovalAtMs = result.significantChangeApprovalDate()?.time,
            installId = result.installId()?.takeIf { it.isNotBlank() },
        )

        /** What a dev build's [scenario] answers: Google's own fake, set to that case. */
        internal fun scenarioManager(scenario: StoreAgeScenario): AgeSignalsManager {
            val fake = FakeAgeSignalsManager()
            val mandatory = ApplicableAgeFeaturesResult.builder().setFeatures(setOf(ApplicableAgeFeature.MANDATORY_SHARING)).build()
            fun access(status: Int) = AgeSignalsAccessResult.builder().setAgeSignalsStatus(status).build()
            fun range(lower: Int, upper: Int?) = AgeSignalsResult.builder().setAgeLower(lower).setAgeUpper(upper)
            fun supervised(status: Int, approvedAt: Date?) = range(13, 15)
                .setSignificantChangeStatus(status)
                .setSignificantChangeApprovalDate(approvedAt)
                .setInstallId(SCENARIO_INSTALL_ID)
                .build()
            when (scenario) {
                StoreAgeScenario.PLAY -> Unit
                StoreAgeScenario.NOT_MANDATORY ->
                    fake.setNextApplicableAgeFeaturesResult(ApplicableAgeFeaturesResult.builder().setFeatures(emptySet()).build())
                StoreAgeScenario.NOT_SHARED -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.NOT_SHARED))
                }
                StoreAgeScenario.VERIFICATION_REQUIRED -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.VERIFICATION_REQUIRED))
                }
                StoreAgeScenario.APP_NOT_OWNED ->
                    fake.setNextApplicableAgeFeaturesException(AgeSignalsException(AgeSignalsErrorCode.APP_NOT_OWNED))
                StoreAgeScenario.NETWORK_ERROR ->
                    fake.setNextApplicableAgeFeaturesException(AgeSignalsException(AgeSignalsErrorCode.NETWORK_ERROR))
                else -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.SHARED))
                    fake.setNextAgeSignalsResult(
                        when (scenario) {
                            StoreAgeScenario.UNDER_13 -> range(0, 12).build()
                            StoreAgeScenario.FROM_13_TO_15 -> range(13, 15).build()
                            StoreAgeScenario.FROM_16_TO_17 -> range(16, 17).build()
                            StoreAgeScenario.SUPERVISED_PENDING -> supervised(SignificantChangeStatus.PENDING, null)
                            StoreAgeScenario.SUPERVISED_APPROVED -> supervised(SignificantChangeStatus.APPROVED, Date())
                            StoreAgeScenario.SUPERVISED_DECLINED -> supervised(SignificantChangeStatus.DECLINED, null)
                            else -> range(18, null).build()
                        },
                    )
                }
            }
            return fake
        }

        /** The install id a dev scenario's supervised user carries: auth keeps it as any minor's. */
        internal const val SCENARIO_INSTALL_ID = "dev-scenario-install"
    }
}
