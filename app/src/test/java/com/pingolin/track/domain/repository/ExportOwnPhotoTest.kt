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

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pingolin.track.data.remote.api.CanonicalIdsTrackApi
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.testutil.EnglishWords
import com.pingolin.track.testutil.startOnIpv4Loopback
import com.pingolin.track.util.SessionManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import uniffi.pingolin_mobile.CryptoManager
import uniffi.pingolin_mobile.MobileException
import java.util.Base64

/**
 * This account's own photo in its data export: asked for as the server serves it, opened here as this account's, and
 * in the file as the picture itself. Its ciphertext, its key and the key's wrap never are.
 */
class ExportOwnPhotoTest {

    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val ann = "a0000000-0000-4000-8000-0000000000a1"
    private val avatar = "e9f8d7c6-b5a4-4938-a271-605f4e3d2c1b"
    private val updated = "2026-11-24T10:00:00Z"

    // Sizes as they are on the wire; none of their base64 is the same.
    private val wrapped = ByteArray(48) { 1 }
    private val wrapNonce = ByteArray(24) { 2 }
    private val nonce = ByteArray(24) { 3 }
    private val ciphertext = ByteArray(100) { 4 }

    /** The frame header of a [width] by [height] JPEG, and no more than a JPEG needs around it. */
    private fun jpeg(width: Int, height: Int): ByteArray = byteArrayOf(
        -1, 0xD8.toByte(), -1, 0xC0.toByte(), 0, 17, 8, (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(),
        3, 1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0, -1, 0xD9.toByte(),
    )

    private var picture = jpeg(512, 512)
    private var personalKey = true
    private var account: String? = me

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    /** Strict: the export asks of the keys here what opens the photo, and nothing more. */
    private val crypto: CryptoManager = mockk {
        every { unwrapAvatarKeyForSelf(any(), any(), any(), any()) } answers {
            if (!personalKey || arg<String>(0) != me || arg<String>(1) != avatar ||
                !arg<ByteArray>(2).contentEquals(wrapNonce) || !arg<ByteArray>(3).contentEquals(wrapped)
            ) throw MobileException.DecryptionFailed("not with the keys held")
            "the-pictures-key"
        }
        every { openAvatar(any(), any(), any(), any(), any()) } answers {
            if (arg<String>(0) != "the-pictures-key" || arg<String>(1) != me || arg<String>(2) != avatar ||
                !arg<ByteArray>(3).contentEquals(nonce) || !arg<ByteArray>(4).contentEquals(ciphertext)
            ) throw MobileException.DecryptionFailed("not this one's")
            picture
        }
    }
    private val session: SessionManager = mockk { every { getUserId() } answers { account } }

    private val server = MockWebServer().apply { startOnIpv4Loopback() }
    private val api = CanonicalIdsTrackApi(
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(TrackApi::class.java),
    ) { }
    private val repo = ExportRepository(api, crypto, mockk(), session, words = EnglishWords)

    @After
    fun tearDown() = server.shutdown()

    /** The section as the server serves it, [change]d. */
    private fun section(change: JsonObject.() -> Unit = {}) = JsonObject().apply {
        addProperty("avatar_id", avatar)
        addProperty("ciphertext", b64(ciphertext))
        addProperty("nonce", b64(nonce))
        addProperty("owner_wrapped_key", b64(wrapped))
        addProperty("owner_wrap_nonce", b64(wrapNonce))
        addProperty("updated_at", updated)
        change()
    }

    /** One page of the export, [avatar] in it as text (null: no such section), another page to come or not. */
    private fun serve(avatar: String?, more: Boolean = false) = server.enqueue(
        MockResponse().setHeader("Content-Type", "application/json").setBody(
            """{"success":true,"error":null,"data":{"metadata":{"user_id":"$ann","exported_day_bucket":1,"start_day_bucket":0,
                "end_day_bucket":1,"format_version":"1.10","location_count":0,"blocked_people_has_more":$more,"is_complete":${!more}},
                "places":[],"blocked_people":[{"id":"b1","blocked_email":"sam@example.test","created_at_ms":1}]
                ${avatar?.let { ",\"avatar\":$it" }.orEmpty()}}}""",
        ),
    )

    private suspend fun fileBody(): String = repo.exportAndBuildBackup(generatedAt = "2026-11-25T00:00:00Z").getOrThrow().fileBody

    private suspend fun file(): JsonObject = JsonParser.parseString(fileBody()).asJsonObject

    private fun JsonObject.counts() = getAsJsonObject("export").getAsJsonObject("sections")

    /** Every piece of text in [json], the names of its fields too: as a reader has them, whatever the file's escapes. */
    private fun texts(json: JsonElement): List<String> = when {
        json.isJsonObject -> json.asJsonObject.entrySet().flatMap { (name, value) -> texts(value) + name }
        json.isJsonArray -> json.asJsonArray.flatMap { texts(it) }
        json.isJsonPrimitive -> listOf(json.asString)
        else -> emptyList()
    }

    @Test
    fun `the photo is in the file as the picture itself, opened as this account's, and nothing sealed is`() = runTest {
        serve(section().toString())
        val file = file()
        assertEquals(
            JsonParser.parseString("""{"avatar_id":"$avatar","updated_at":"$updated","photo":"data:image/jpeg;base64,${b64(picture)}"}"""),
            file.get("avatar"),
        )
        assertEquals(1, file.counts().get("avatar").asInt)
        // The rest of the file is as it was.
        assertEquals(1, file.counts().get("blocked_people").asInt)

        val texts = texts(file)
        assertTrue("the file was read", texts.any { it.contains(b64(picture)) })
        for (sealed in listOf(ciphertext, nonce, wrapped, wrapNonce).map(::b64) + "the-pictures-key") {
            assertFalse(sealed, texts.any { it.contains(sealed) })
        }
        for (field in listOf("ciphertext", "nonce", "owner_wrapped_key", "owner_wrap_nonce")) assertFalse(field, field in texts)
    }

    @Test
    fun `the data URL stands in the file as it is, to be copied out of it`() = runTest {
        serve(section().toString())
        // With padding: the "=" that Gson would write as an escape for HTML, which this isn't.
        assertTrue(b64(picture).endsWith("="))
        assertTrue(fileBody().contains("\"data:image/jpeg;base64,${b64(picture)}\""))
    }

    @Test
    fun `one that doesn't open here is unavailable, with what was served as text, and the rest of the export stands`() = runTest {
        val served = JsonObject().apply { addProperty("avatar_id", avatar); addProperty("updated_at", updated) }
        fun unavailable(what: JsonObject = served) = what.deepCopy().apply { addProperty("photo", "[unavailable]") }
        suspend fun check(what: String, avatarSection: String, expected: JsonObject) {
            serve(avatarSection)
            val file = file()
            assertEquals(what, expected, file.get("avatar"))
            assertEquals(what, 1, file.counts().get("avatar").asInt)
            assertEquals(what, 1, file.getAsJsonArray("blocked_people").size())
        }

        personalKey = false
        check("another personal key, or none", section().toString(), unavailable())
        personalKey = true
        // Bound to its owner: the account signed in here, whoever the answer's metadata names.
        account = ann
        check("another account's", section().toString(), unavailable())
        account = null
        check("nobody signed in", section().toString(), unavailable())
        every { session.getUserId() } throws SecurityException("the keystore is busy")
        check("a session store that can't be read", section().toString(), unavailable())
        every { session.getUserId() } answers { account }
        account = me

        check("bytes that were changed", section { addProperty("ciphertext", b64(ciphertext.copyOf(99))) }.toString(), unavailable())
        for (field in listOf("ciphertext", "nonce", "owner_wrapped_key", "owner_wrap_nonce")) {
            check("no $field", section { remove(field) }.toString(), unavailable())
            check("$field isn't base64", section { addProperty(field, "not base64!") }.toString(), unavailable())
            check("$field isn't text", section { addProperty(field, 5) }.toString(), unavailable())
        }
        val other = "11111111-aaaa-4000-8000-00000000000a"
        check(
            "another picture's id", section { addProperty("avatar_id", other) }.toString(),
            unavailable(served.deepCopy().apply { addProperty("avatar_id", other) }),
        )
        check(
            "an id that is none", section { addProperty("avatar_id", "mine") }.toString(),
            unavailable(served.deepCopy().apply { addProperty("avatar_id", "mine") }),
        )

        // Opened, and nothing this app shows.
        for (odd in listOf("not a picture".toByteArray(), ByteArray(0), jpeg(1025, 512), jpeg(512, 1025))) {
            picture = odd
            check("${odd.size} bytes", section().toString(), unavailable())
        }
        picture = jpeg(512, 512)

        // Odd shapes: what isn't text is left out.
        check("an id and a time that aren't text", section { addProperty("avatar_id", 5); addProperty("updated_at", true) }.toString(), unavailable(JsonObject()))
        for (odd in listOf("5", "\"x\"", "[]", "{}", "true")) check(odd, odd, unavailable(JsonObject()))
    }

    @Test
    fun `a ciphertext that is longer than one may be is refused before it is opened`() = runTest {
        for (size in listOf(131_073, 400_000)) {
            serve(section { addProperty("ciphertext", b64(ByteArray(size))) }.toString())
            assertEquals("[unavailable]", file().getAsJsonObject("avatar").get("photo").asString)
        }
        verify(exactly = 0) { crypto.openAvatar(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `without a photo there is no section and no count`() = runTest {
        for (none in listOf(null, "null")) {
            serve(none)
            val file = file()
            assertFalse("$none", file.has("avatar"))
            assertFalse("$none", file.counts().has("avatar"))
        }
        verify(exactly = 0) { crypto.unwrapAvatarKeyForSelf(any(), any(), any(), any()) }
    }

    @Test
    fun `ids in another spelling are the same ids, and the file has the photo's as it was served`() = runTest {
        account = "{${me.uppercase()}}"
        serve(section { addProperty("avatar_id", avatar.uppercase()) }.toString())
        val photo = file().getAsJsonObject("avatar")
        assertEquals(avatar.uppercase(), photo.get("avatar_id").asString)
        assertEquals("data:image/jpeg;base64,${b64(picture)}", photo.get("photo").asString)
    }

    @Test
    fun `on the wire it is asked for in so many words with the first page, and the next says no`() = runTest {
        serve(section().toString(), more = true)
        serve(null)
        val photo = file().getAsJsonObject("avatar").get("photo").asString
        assertEquals("the first page's, kept", "data:image/jpeg;base64,${b64(picture)}", photo)
        assertEquals(
            listOf("true", "false"),
            List(2) { server.takeRequest().requestUrl!!.queryParameter("include_avatar") },
        )
    }
}
