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

import com.pingolin.track.util.ParentApproval

/**
 * Store age checks: the app asks Google Play for the age range of the
 * phone's account where a state's law makes sharing it mandatory, compares it with the account's age group, and
 * drops it. The younger age applies, a store never moves anyone up, and the store's answer never leaves the phone.
 */

/** The age groups auth knows, youngest first. */
enum class AgeGroup(val wire: String) {
    UNDER_13("under_13"),
    FROM_13_TO_15("13_15"),
    FROM_16_TO_17("16_17"),
    ADULT("18_plus");

    fun isYoungerThan(other: AgeGroup): Boolean = ordinal < other.ordinal

    companion object {
        /**
         * The store's group: the one holding the answer's lower bound, so a band that spans two groups gives the
         * younger.
         */
        fun ofLowerBound(ageLower: Int): AgeGroup = when {
            ageLower < 13 -> UNDER_13
            ageLower < 16 -> FROM_13_TO_15
            ageLower < 18 -> FROM_16_TO_17
            else -> ADULT
        }

        /**
         * The account's group: /auth/me without `minor` is an adult (an account from before age groups counts as
         * one too); else its `age_group`. Null for a group this app doesn't know: nothing is compared then.
         */
        fun ofAccount(minor: Boolean, ageGroup: String?): AgeGroup? =
            if (!minor) ADULT else entries.firstOrNull { it != ADULT && it.wire == ageGroup }

        fun ofWire(wire: String?): AgeGroup? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * How one ask of the store went, the same in both Android apps. Only [Answered] and
 * [NothingShared] are asks: their time is kept, so the next one waits for its trigger (Utah allows other asks only
 * once in 12 months). [NotEligible] and [Failed] keep nothing, and the next open checks again.
 */
sealed interface StoreAsk {
    /** checkAgeSignals ran: its answer, for this check only. */
    class Answered(val answer: StoreAnswer) : StoreAsk {
        override fun toString(): String = "StoreAsk.Answered"
    }

    /** Asked, and the store shares nothing: not shared, or the person's age isn't verified. No hold follows. */
    data object NothingShared : StoreAsk

    /**
     * No ask ran: no law makes the store share here (not MANDATORY_SHARING), or the store can't answer for this
     * install or phone (not installed by Play, no Play, a phone Play won't serve). A hold stays as it is.
     */
    data object NotEligible : StoreAsk

    /** The ask didn't get through (no network, Play busy or out of date, no answer in time). A hold stays. */
    data object Failed : StoreAsk

    /** An ask whose time is kept. */
    val counted: Boolean get() = this is Answered || this == NothingShared
}

/**
 * What the store answered, for one check only: never kept, sent or logged ([toString] says nothing of it).
 * [ageLower] is the range's lower bound (null: no age in the answer). [significantChangeStatus] is set for a
 * supervised user only; [significantChangeApprovalAtMs] is Play's approval date for the latest significant change a
 * parent approved (the change's effective day, 00:00 UTC). [installId] is set by Google for supervised users only.
 */
class StoreAnswer(
    val ageLower: Int?,
    val significantChangeStatus: Int?,
    val significantChangeApprovalAtMs: Long?,
    val installId: String?,
) {
    /** The store's group, or null: no age in the answer. */
    val group: AgeGroup? get() = ageLower?.takeIf { it >= 0 }?.let(AgeGroup::ofLowerBound)

    /** A supervised user: Google reports a significant-change status only for one. */
    val supervised: Boolean get() = significantChangeStatus != null

    override fun toString(): String = "StoreAnswer"
}

/** One declared significant change (auth's `GET /api/config` `significantChanges`). */
data class SignificantChange(val id: String, val effectiveAtMs: Long)

/** Which trigger asks the store now. */
enum class StoreTrigger {
    /** T1: the first launch after install, signed in or not. */
    FIRST_LAUNCH,

    /** T2: a sign-in (not a token refresh). */
    SIGN_IN,

    /** T3: at most once in 12 months otherwise, signed in. */
    YEARLY,

    /** T4: the first launch on or after a significant change takes effect, signed in. */
    CHANGE,
}

object StoreAskSchedule {
    const val YEAR_MS = 365L * 24 * 60 * 60 * 1000

    /** T2 takes T1's answer when T1 asked in this same process less than this long ago. */
    const val FIRST_LAUNCH_REUSE_MS = 10L * 60 * 1000

    /** A last ask further ahead than this is a clock that went back: asked again. */
    private const val CLOCK_SLACK_MS = 24L * 60 * 60 * 1000

    /**
     * The trigger that asks now, or null: T1 first, then T2, T3 and T4. [lastAskAtMs] is the time of the last ask
     * on this phone (null: never); [changesEffectiveAtMs] are the significant changes' effective times.
     */
    fun due(
        nowMs: Long,
        signedIn: Boolean,
        launchedBefore: Boolean,
        lastAskAtMs: Long?,
        signInPending: Boolean,
        changesEffectiveAtMs: List<Long>,
    ): StoreTrigger? = when {
        !launchedBefore -> StoreTrigger.FIRST_LAUNCH
        !signedIn -> null
        signInPending -> StoreTrigger.SIGN_IN
        lastAskAtMs == null || nowMs - lastAskAtMs >= YEAR_MS || lastAskAtMs - nowMs > CLOCK_SLACK_MS -> StoreTrigger.YEARLY
        changesEffectiveAtMs.any { it in (lastAskAtMs + 1)..nowMs } -> StoreTrigger.CHANGE
        else -> null
    }

    /** Whether a T2 at [nowElapsedMs] takes the answer T1 got at [firstAskElapsedMs] in this process. */
    fun reusesFirstLaunch(nowElapsedMs: Long, firstAskElapsedMs: Long?): Boolean =
        firstAskElapsedMs != null && nowElapsedMs - firstAskElapsedMs in 0 until FIRST_LAUNCH_REUSE_MS
}

object StoreAgeRule {

    /**
     * The store's group when it is younger than the account's [account] (null: a group this app doesn't know): the
     * younger-age screen. Null for the same or older (a store never moves anyone up), or no age in the answer.
     */
    fun younger(answer: StoreAnswer, account: AgeGroup?): AgeGroup? {
        val store = answer.group ?: return null
        return store.takeIf { account != null && it.isYoungerThan(account) }
    }

    /** The answer says the account's group is right: the same or older, both known. It lifts the younger-age hold. */
    fun sameOrOlder(answer: StoreAnswer, account: AgeGroup?): Boolean {
        val store = answer.group ?: return false
        return account != null && !store.isYoungerThan(account)
    }

    /**
     * The latest change in effect at [nowMs] that a parent hasn't approved: for a supervised
     * user whose approval date is before it (or who has none). Null for anyone else, or with no change in effect.
     *
     * Days, not instants: Play gives the approval as the change's Play Console "Effective from" day at 00:00 UTC,
     * while auth's change may carry a time later that day, so both are read as UTC dates.
     */
    fun changeAwaitingParent(answer: StoreAnswer, changes: List<SignificantChange>, nowMs: Long): SignificantChange? {
        if (!answer.supervised) return null
        val latest = changes.filter { it.effectiveAtMs <= nowMs }.maxByOrNull { it.effectiveAtMs } ?: return null
        val approvedAt = answer.significantChangeApprovalAtMs ?: return latest
        return latest.takeIf { utcDay(approvedAt) < utcDay(it.effectiveAtMs) }
    }

    private fun utcDay(atMs: Long): java.time.LocalDate =
        java.time.Instant.ofEpochMilli(atMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()

    /**
     * Whether a check sends the store's install id: `/auth/me` wants it for this minor's account
     * ([wanted]: its `minor.store_install_wanted`, true only while a parent's approval covers it), the store says
     * under 18, and Google gave one.
     */
    fun sendsInstallId(answer: StoreAnswer, wanted: Boolean): Boolean {
        val store = answer.group ?: return false
        return wanted && store != AgeGroup.ADULT && !answer.installId.isNullOrBlank()
    }
}

/** The confirm's words before a change, by what the account is now. */
enum class LowerConfirm {
    /** "A parent will need to approve this account. You'll leave your circles, and circles you started will end." */
    PARENT_AND_LEAVE,

    /** "A parent will need to approve this account." */
    PARENT,

    /** "Your parent's approval stays." */
    APPROVAL_STAYS;

    companion object {
        /**
         * [minorState] is /auth/me's `minor.state` (null: an adult). An adult, or an approved minor moving to under
         * 13, waits for a parent and leaves their circles; one waiting already only waits; an approved 16 or 17
         * moving to 13 to 15 keeps the approval.
         */
        fun of(minorState: String?, target: AgeGroup): LowerConfirm = when {
            minorState == null -> PARENT_AND_LEAVE
            ParentApproval.holdsBack(minorState) -> PARENT
            target == AgeGroup.UNDER_13 -> PARENT_AND_LEAVE
            else -> APPROVAL_STAYS
        }
    }
}
