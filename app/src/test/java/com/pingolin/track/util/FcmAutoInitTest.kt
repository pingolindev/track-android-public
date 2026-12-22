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

package com.pingolin.track.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No FCM token before the app asks for one. Firebase makes a token at first launch unless the manifest says
 * otherwise, and that sends Google the app's installation details before anyone has signed in or asked for push.
 * The Firebase classes can't run in a unit test, so the wiring is pinned in the source.
 */
class FcmAutoInitTest {

    private val manifest = File("src/gms/AndroidManifest.xml").readText()
    private val provider = File("src/gms/java/com/pingolin/track/util/FirebaseFcmTokenProvider.kt").readText()

    @Test
    fun `the gms manifest turns FCM auto-init off`() {
        val meta = Regex(
            """<meta-data\s+android:name="firebase_messaging_auto_init_enabled"\s+android:value="false"\s*/>""",
        )
        assertEquals("one switch, off", 1, meta.findAll(manifest).count())
    }

    @Test
    fun `the token is made only when push is registered, and auto-init goes off before it is deleted`() {
        val token = provider.substringAfter("override suspend fun token(): String {").substringBefore("\n    }")
        assertTrue(token.indexOf("isAutoInitEnabled = true") in 0 until token.indexOf("messaging.token.await()"))
        val delete = provider.substringAfter("override suspend fun deleteToken() {").substringBefore("\n    }")
        assertTrue(delete.indexOf("isAutoInitEnabled = false") in 0 until delete.indexOf("deleteToken().await()"))
    }

    @Test
    fun `an install registered before auto-init went off keeps its token fresh`() {
        val keep = provider.substringAfter("override fun keepFresh() {").substringBefore("\n    }")
        assertTrue(keep.contains("isAutoInitEnabled = true"))
        val manager = File("src/main/java/com/pingolin/track/util/PushNotificationManager.kt").readText()
        val configured = manager.substringAfter("Push already configured").substringBefore("return null")
        assertTrue(configured.contains("fcmTokenProvider.keepFresh()"))
    }

    @Test
    fun `nothing else switches auto-init`() {
        val others = listOf("src/main/java", "src/gms/java", "src/libre/java")
            .map(::File)
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .filter { it.name != "FirebaseFcmTokenProvider.kt" && it.readText().contains("isAutoInitEnabled") }
        assertEquals(emptyList<File>(), others)
    }
}
