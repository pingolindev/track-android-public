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
import com.pingolin.track.BuildConfig
import java.io.File

/**
 * The store's age range, asked in the foreground. The gms build asks Google Play
 * (Play Age Signals) only where it says sharing is mandatory; the libre build never asks.
 */
interface StoreAgeSignals {
    /** Whether this build asks a store at all. */
    val asks: Boolean

    /** Asks from [activity]. Never throws (but for a cancelled coroutine): how it went is the [StoreAsk]. */
    suspend fun ask(activity: Activity): StoreAsk
}

/**
 * What a dev build's store answers instead of Google Play: an install made with adb gets
 * no answer from Play (APP_NOT_OWNED), so each case is chosen here. Dev builds only ([available]); a prod build
 * has none of it.
 */
enum class StoreAgeScenario(val wire: String) {
    /** Google Play's own answer. */
    PLAY("play"),
    NOT_MANDATORY("not_mandatory"),
    NOT_SHARED("not_shared"),
    VERIFICATION_REQUIRED("verification_required"),
    APP_NOT_OWNED("app_not_owned"),
    NETWORK_ERROR("network_error"),
    UNDER_13("under_13"),
    FROM_13_TO_15("13_15"),
    FROM_16_TO_17("16_17"),
    ADULT("18_plus"),

    /** 13 to 15, supervised: the latest significant change pending, approved now, or declined. */
    SUPERVISED_PENDING("supervised_pending"),
    SUPERVISED_APPROVED("supervised_approved"),
    SUPERVISED_DECLINED("supervised_declined");

    companion object {
        /** Dev builds only: a prod build never reads or offers a scenario. */
        val available: Boolean get() = BuildConfig.STORE_AGE_SCENARIOS

        private const val FILE = "store_age_dev_scenario"

        private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

        /** The scenario chosen on this phone, or null: none chosen, or not a dev build. */
        fun current(context: Context): StoreAgeScenario? {
            if (!available) return null
            val wire = runCatching { file(context).takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
            return entries.firstOrNull { it.wire == wire }?.takeIf { it != PLAY }
        }

        /**
         * A supervised scenario's significant change, in effect since today 00:00 UTC, so the change screen can be
         * reached on a dev build (auth's list is empty on dev). None for any other scenario, or a prod build.
         */
        fun testChanges(context: Context, nowMs: Long): List<SignificantChange> {
            val scenario = runCatching { current(context) }.getOrNull()
            if (scenario != SUPERVISED_PENDING && scenario != SUPERVISED_APPROVED && scenario != SUPERVISED_DECLINED) return emptyList()
            val today = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            return listOf(SignificantChange(TEST_CHANGE_ID, today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()))
        }

        /** The dev scenarios' significant change. */
        const val TEST_CHANGE_ID = "dev-test-change"

        /** Chooses [scenario] and forgets the last ask, so the next foreground asks it. */
        fun choose(context: Context, scenario: StoreAgeScenario) {
            if (!available) return
            runCatching {
                if (scenario == PLAY) file(context).delete() else file(context).writeText(scenario.wire)
            }
            StoreAgeMarks.of(context).forgetLastAsk()
        }
    }
}
