/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.util

/**
 * Parent-approved accounts: an account for someone under 18 waits for a parent, who approves it from their own
 * account and hands the child a code in person.
 */
object ParentApproval {
    /** /auth/me `minor.state` of a child's account no parent has approved yet. */
    const val STATE_AWAITING = "awaiting_parent"

    /** /auth/me `minor.state` once a parent has approved it. */
    const val STATE_APPROVED = "approved"

    /** Kept for a `minor` that came without a state: held back, as any state this app doesn't know. */
    const val STATE_UNKNOWN = "unknown"

    /** Track's refusal of a circle create or invitation accept for an account awaiting a parent (403). */
    const val PARENT_APPROVAL_NEEDED = "parent_approval_needed"

    /** Auth's refusal of a code: wrong, used, expired, or locked after too many tries (400). */
    const val CODE_INVALID = "code_invalid"

    private const val CODE_LENGTH = 10

    /** Whether [state] holds the account back: anything but approved. Null is an adult's (no `minor`). */
    fun holdsBack(state: String?): Boolean = state != null && state != STATE_APPROVED

    /**
     * The code as typed, ready to send: spaces and dashes out, upper case. Null when it can't be one (not 10
     * letters and digits), so nothing is sent. Which letters a code uses is the server's to judge.
     */
    fun normalizeCode(typed: String): String? {
        val code = typed.filterNot { it.isWhitespace() || it == '-' || it in '‐'..'―' || it == '−' }
            .uppercase()
        return code.takeIf { it.length == CODE_LENGTH && it.all { c -> c in 'A'..'Z' || c in '0'..'9' } }
    }

    /** The account site's "What happens to your location" for [ageGroup], or null for one this app doesn't know. */
    fun aboutUrl(accountBaseUrl: String, ageGroup: String?): String? {
        val page = when (ageGroup) {
            "under_13" -> "under-13"
            "13_15" -> "13-15"
            "16_17" -> "16-17"
            else -> return null
        }
        return accountBaseUrl.trimEnd('/') + "/family/about/" + page
    }
}
