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

import com.google.gson.Gson
import com.pingolin.track.data.remote.dto.MemberPublicKeyResponse
import com.pingolin.track.data.remote.dto.MemberResponse
import com.pingolin.track.data.remote.dto.UserResponse
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a post-quantum-only statement reaches
 * the SDK's keepMemberPqOnly and keepOwnPqOnly in this app. The servers send it in three places;
 * each is read here as sent, and an answer from before the fields reads as "none". The statement
 * itself is verified and kept by the SDK (its own tests); MlDsaPinPassTest covers the pass.
 */
class PqOnlyStatementWiringTest {
    private val gson = Gson()

    @Test
    fun `the roster's hint is true or absent`() {
        val named = gson.fromJson("""{"user_id":"u","role":"member","pq_only":true}""", MemberResponse::class.java)
        assertEquals(true, named.pqOnly)
        val plain = gson.fromJson("""{"user_id":"u","role":"member"}""", MemberResponse::class.java)
        assertNull(plain.pqOnly)
    }

    @Test
    fun `the member key list carries the hint, and the two signatures when asked with the ML-DSA key`() {
        val whole = gson.fromJson(
            """{"user_id":"u","sharing_public_key":"aa","pq_only":true,"pq_only_signature":"51","pq_only_mldsa_signature":"52"}""",
            MemberPublicKeyResponse::class.java,
        )
        assertEquals(Triple(true, "51", "52"), Triple(whole.pqOnly, whole.pqOnlySignature, whole.pqOnlyMldsaSignature))
        val before = gson.fromJson("""{"user_id":"u","sharing_public_key":"aa"}""", MemberPublicKeyResponse::class.java)
        assertEquals(Triple(null, null, null), Triple(before.pqOnly, before.pqOnlySignature, before.pqOnlyMldsaSignature))
    }

    @Test
    fun `the account's own statement in auth-me is read per product`() {
        val me = gson.fromJson(
            """{"id":"u","email":"e","pq_only":{"track":{"signature":"c2ln","mldsa_signature":"bWxkc2E="}}}""",
            UserResponse::class.java,
        )
        assertEquals("c2ln", me.pqOnly?.track?.signature)
        assertEquals("bWxkc2E=", me.pqOnly?.track?.mldsaSignature)
        assertNull(me.pqOnly?.note)
        assertNull(gson.fromJson("""{"id":"u","email":"e"}""", UserResponse::class.java).pqOnly)
    }

    @Test
    fun `the own statement is tried wherever readiness is reported, and the roster's hint reaches the pass`() {
        val main = File("src/main/java/com/pingolin/track/domain/repository")
        val auth = File(main, "AuthRepository.kt").readText()
        // Sign-in, unlock and app start: each reports readiness, then tries the own statement.
        val tries = Regex("""reportPqReads\(\)\s*\n\s*keepOwnPqOnlyStatement\(\)""").findAll(auth).count()
        assertEquals("sign-in, unlock and app start", 3, tries)
        // Kept under the account's own keys by the SDK, and only Track's statement.
        assertTrue(auth.contains("authApi.getCurrentUser().body()?.data?.pqOnly?.track"))
        assertTrue(auth.contains("cryptoManager.keepOwnPqOnly(userId, signature, mldsaSignature)"))
        // Nothing is asked again once it is kept, and "cannot say" asks nothing either.
        assertTrue(auth.contains("if (cryptoManager.ownPqOnly(userId) != PqOnlyKept.NONE) return"))

        val circles = File(main, "CircleRepository.kt").readText()
        assertTrue(circles.contains("val saidPqOnly = rawMembers.filter { it.pqOnly == true }.map { it.userId }.toSet()"))
        assertTrue(circles.contains("mldsaPinPass.run(circleId, mldsaMembers, saidPqOnly)"))
    }
}
