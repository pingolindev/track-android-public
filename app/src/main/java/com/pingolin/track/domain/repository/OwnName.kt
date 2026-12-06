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

/**
 * This account's own sealed name in each circle, as iOS's CircleManager.ownName / ownNameOwed.
 *
 * Every app names a member only by the sealed name it opens itself, never the plaintext the server sends, so
 * an account whose roster row carries no sealed name that opens is "A member" on every other phone. Pure, so
 * each rule is tested without a repository.
 */
internal object OwnName {

    /**
     * The name this account goes by in its circles, as the other clients seal it: the display name,
     * else the address. Never blank: null when there is nothing to seal.
     */
    fun of(displayName: String?, email: String?): String? =
        listOf(displayName, email).firstNotNullOfOrNull { candidate -> candidate?.trim()?.takeIf { it.isNotEmpty() } }

    /** This account's row's sealed name as it opened here, and whether under the version this device seals with. */
    data class Opened(val text: String, val current: Boolean)

    /** What a roster pass does about this account's own row. */
    enum class Step {
        NOTHING,
        SEAL,
        /** The row shows another name, or one that doesn't open: the account's name is asked for first ([account]). */
        ASK_FIRST,
    }

    /**
     * What a roster pass does about this account's own sealed name. [name]: the name this device holds ([of]);
     * [opened]: the row's sealed name as it opened here, null when it has none or it doesn't open; [sealedPresent]: the
     * row carries one. None: sealed at once. The same name under an older key: sealed again. Another name, or one that
     * doesn't open: renamed elsewhere, or this device's name is the old one, so the account's name is asked for first,
     * and never this device's over a newer one. Nothing without the current key or a name.
     */
    fun step(name: String?, opened: Opened?, sealedPresent: Boolean, holdsCurrentKey: Boolean): Step {
        val own = name?.trim()?.takeIf { it.isNotEmpty() }
        if (!holdsCurrentKey || own == null) return Step.NOTHING
        if (!sealedPresent) return Step.SEAL
        if (opened == null || opened.text != own) return Step.ASK_FIRST
        return if (opened.current) Step.NOTHING else Step.SEAL
    }

    /** The account's own name, from a profile read: null name = the account has none. */
    data class Account(val name: String?)

    /** A profile read's name, only when it is the account's own (`name_source` "account"); null otherwise. */
    fun account(profile: com.pingolin.track.data.remote.dto.ProfileResponse?): Account? =
        profile?.takeIf { it.nameSource == "account" }?.let { Account(it.displayName?.trim()?.takeIf { n -> n.isNotEmpty() }) }
}

/** The account's name from a profile read, kept as this device's ([SessionManager.setDisplayName]). */
internal object ProfileName {
    /**
     * Only the account's own name replaces this device's, and then a null one too: the account has none. A name of
     * Track's own from before, or one read while auth didn't answer, is kept only when there is one, as before.
     */
    fun keep(sessionManager: com.pingolin.track.util.SessionManager, profile: com.pingolin.track.data.remote.dto.ProfileResponse?) {
        val account = OwnName.account(profile)
        when {
            account != null -> sessionManager.setDisplayName(account.name)
            profile?.displayName != null -> sessionManager.setDisplayName(profile.displayName)
        }
    }
}
