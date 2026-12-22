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
 * The writers' rule for post-quantum-only accounts: how one copy of a key goes on
 * the wire, for an account that has made its post-quantum-only statement at either end.
 *
 *  - From an account held to pairs (its own statement is kept on this device) a seal goes only
 *    signed by both halves: one with its Ed25519 half alone is left out, as if it could not be
 *    made.
 *  - To an account held to seals (its statement is kept here, the device cannot say, or the list
 *    just served says so) the copy is the seal alone, and without a seal there is none: the
 *    member is named pending in a rotation, a delivery is not made, an invitation goes out
 *    without a copy. A classical wrap never stands in for that seal.
 *  - Otherwise as for any account: the seal alone for a reader of seals alone, else the classical
 *    wrap with the seal beside it. An account held to pairs still writes that wrap for a member
 *    who is not held to seals: their older apps read nothing else.
 *
 * The same table as Track web's lib/sealAlone `ruledCopyFields` and iOS's `CopyRule`.
 */
internal object CopyRule {
    enum class Form {
        /** The classical wrap with the seal beside it. */
        BOTH,

        /** The classical wrap alone: no seal was made, or none that may go. */
        CLASSICAL,

        /** The seal alone. */
        SEAL_ALONE,

        /** No copy at all. */
        NONE,
    }

    /**
     * [sealWhole]: a seal with its Ed25519 signature was made. [sealHalf]: with its ML-DSA half.
     * [alone]: the seal may go alone (the recipient reads seals alone and this build writes them).
     */
    fun form(sealWhole: Boolean, sealHalf: Boolean, alone: Boolean, recipientHeld: Boolean, senderHeld: Boolean): Form {
        val whole = sealWhole && (!senderHeld || sealHalf)
        return when {
            recipientHeld -> if (whole) Form.SEAL_ALONE else Form.NONE
            alone && whole -> Form.SEAL_ALONE
            whole -> Form.BOTH
            else -> Form.CLASSICAL
        }
    }
}
