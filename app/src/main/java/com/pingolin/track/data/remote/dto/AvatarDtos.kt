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

package com.pingolin.track.data.remote.dto

import com.google.gson.annotations.SerializedName

// Profile pictures. Every byte field is standard base64 with padding. What a reply left out is null
// here, and the reply is then no picture.

/** The picture's key, wrapped for one circle under the circle key [keyVersion]. */
data class AvatarShareRequest(
    @SerializedName("circle_id") val circleId: String,
    @SerializedName("wrapped_key") val wrappedKey: String,
    val nonce: String,
    @SerializedName("key_version") val keyVersion: Int,
)

/** `PUT /avatar`. */
data class PutAvatarRequest(
    @SerializedName("avatar_id") val avatarId: String,
    val ciphertext: String,
    val nonce: String,
    @SerializedName("owner_wrapped_key") val ownerWrappedKey: String,
    @SerializedName("owner_wrap_nonce") val ownerWrapNonce: String,
    val shares: List<AvatarShareRequest>,
)

/** `PUT /circles/{id}/avatar-share`. */
data class PutAvatarShareRequest(
    @SerializedName("avatar_id") val avatarId: String,
    @SerializedName("wrapped_key") val wrappedKey: String,
    val nonce: String,
    @SerializedName("key_version") val keyVersion: Int,
)

/** `GET /avatar`. */
data class OwnAvatarResponse(
    @SerializedName("avatar_id") val avatarId: String? = null,
    val ciphertext: String? = null,
    val nonce: String? = null,
    @SerializedName("owner_wrapped_key") val ownerWrappedKey: String? = null,
    @SerializedName("owner_wrap_nonce") val ownerWrapNonce: String? = null,
    /** The circles the picture's key is wrapped for, and under which version of each one's key. */
    val shares: List<AvatarShareStateResponse>? = null,
)

data class AvatarShareStateResponse(
    @SerializedName("circle_id") val circleId: String? = null,
    @SerializedName("key_version") val keyVersion: Int? = null,
)

/** One of `GET /circles/{id}/avatars`: a member's share in the circle. */
data class CircleAvatarResponse(
    @SerializedName("user_id") val userId: String? = null,
    @SerializedName("avatar_id") val avatarId: String? = null,
    @SerializedName("wrapped_key") val wrappedKey: String? = null,
    val nonce: String? = null,
    @SerializedName("key_version") val keyVersion: Int? = null,
)

/** `GET /circles/{id}/members/{user_id}/avatar`: the sealed picture. */
data class AvatarBlobResponse(
    @SerializedName("avatar_id") val avatarId: String? = null,
    val ciphertext: String? = null,
    val nonce: String? = null,
)
