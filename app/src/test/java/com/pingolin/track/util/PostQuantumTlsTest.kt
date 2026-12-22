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

import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import org.conscrypt.Conscrypt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the app's TLS offers, read off the wire: a loopback listener takes the ClientHello and
 * never answers. The first group is the one a server picks when it knows it, and the key shares
 * are what lets it answer in one round: if the hybrid stops leading, every request quietly goes
 * back to classical X25519, as it was on the platform's TLS.
 * The tests run on conscrypt-openjdk-uber, the desktop build of the library the app
 * ships as conscrypt-android.
 */
class PostQuantumTlsTest {

    private companion object {
        const val X25519MLKEM768 = 0x11EC
        const val X25519 = 0x001D
        const val SECP256R1 = 0x0017
        const val SECP384R1 = 0x0018
    }

    /** Trusts anything: no handshake here gets as far as a certificate. */
    private val anyone = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class Hello(val groups: List<Int>, val keyShares: List<Int>)

    @Test
    fun `the library loads where the tests run, so they read real handshakes`() {
        assertTrue("conscrypt-openjdk-uber did not load on this host", PostQuantumTls.available)
    }

    @Test
    fun `a handshake offers the hybrid group first, then the three classical ones, and sends the hybrid's key share`() {
        val factory = PostQuantumTls.socketFactory(anyone)
        factory.createSocket().use { assertTrue("the library's own socket", Conscrypt.isConscrypt(it as SSLSocket)) }
        val hello = clientHello(factory)
        assertEquals(listOf(X25519MLKEM768, X25519, SECP256R1, SECP384R1), hello.groups)
        assertTrue("key shares sent: ${hello.keyShares}", X25519MLKEM768 in hello.keyShares)
    }

    @Test
    fun `asking for a factory makes nothing, the first socket does`() {
        val factory = PostQuantumTls.socketFactory(anyone)
        assertFalse("the app is handed a deferred factory, not the library's own", Conscrypt.isConscrypt(factory))
        factory.createSocket().use { assertTrue(Conscrypt.isConscrypt(it as SSLSocket)) }
        val tls = File("src/main/java/com/pingolin/track/util/PostQuantumTls.kt").readText()
        assertTrue(tls.contains("fun socketFactory(trust: X509TrustManager): SSLSocketFactory = Deferred { socketFactory(trust, bundled) }"))
        assertTrue(tls.contains("private val made: SSLSocketFactory by lazy(make)"))
    }

    @Test
    fun `the names given are the ones on the wire`() {
        assertEquals(listOf("X25519MLKEM768", "X25519", "secp256r1", "secp384r1"), PostQuantumTls.NAMED_GROUPS.toList())
    }

    @Test
    fun `where the library cannot load, the platform's own factory is used, as before`() {
        val factory = PostQuantumTls.socketFactory(anyone, provider = null)
        assertFalse(Conscrypt.isConscrypt(factory))
        // It still makes handshakes: a classical key exchange, never no connection.
        assertTrue(clientHello(factory).groups.isNotEmpty())
    }

    @Test
    fun `every connection the app makes takes its sockets here`() {
        val main = File("src/main/java/com/pingolin/track")
        val trust = File(main, "util/CompromisedKeyTrust.kt").readText()
        assertTrue(trust.contains("fun socketFactory(): SSLSocketFactory = PostQuantumTls.socketFactory(this)"))
        assertTrue(trust.contains("sslSocketFactory(trust.socketFactory(), trust)"))
        // No other way to a TLS socket in the app's own code.
        val others = main.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "PostQuantumTls.kt" }
            .filter { it.readText().contains("SSLContext.getInstance") }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), others)
        // The library is asked for by object and never made the process default.
        val tls = File(main, "util/PostQuantumTls.kt").readText()
        assertFalse(tls.contains("insertProviderAt") || tls.contains("addProvider"))
    }

    /** The ClientHello a socket from [factory] sends to a listener that never answers. */
    private fun clientHello(factory: SSLSocketFactory): Hello =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val client = thread {
                runCatching {
                    (factory.createSocket(server.inetAddress, server.localPort) as SSLSocket).use {
                        it.soTimeout = 10_000
                        it.startHandshake()
                    }
                }
            }
            val record = server.accept().use { socket ->
                socket.soTimeout = 10_000
                val input = DataInputStream(socket.getInputStream())
                assertEquals("a handshake record", 22, input.readUnsignedByte())
                input.readUnsignedShort()
                ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
            }
            client.join(15_000)
            parse(record)
        }

    private fun parse(record: ByteArray): Hello {
        val b = ByteBuffer.wrap(record)
        assertEquals("a ClientHello", 1, b.get().toInt())
        b.position(b.position() + 3 + 2 + 32)                       // length, version, random
        b.position(b.position() + 1 + (b.get(b.position()).toInt() and 0xff))   // session id
        b.position(b.position() + 2 + (b.getShort(b.position()).toInt() and 0xffff)) // cipher suites
        b.position(b.position() + 1 + (b.get(b.position()).toInt() and 0xff))   // compression
        val end = b.position() + 2 + (b.getShort(b.position()).toInt() and 0xffff)
        b.position(b.position() + 2)
        var groups = emptyList<Int>()
        var shares = emptyList<Int>()
        while (b.position() < end) {
            val type = b.getShort().toInt() and 0xffff
            val body = ByteArray(b.getShort().toInt() and 0xffff).also { b.get(it) }
            val e = ByteBuffer.wrap(body)
            when (type) {
                10 -> {                                              // supported_groups
                    e.getShort()
                    groups = buildList { while (e.hasRemaining()) add(e.getShort().toInt() and 0xffff) }
                }
                51 -> {                                              // key_share
                    e.getShort()
                    shares = buildList {
                        while (e.hasRemaining()) {
                            add(e.getShort().toInt() and 0xffff)
                            e.position(e.position() + 2 + (e.getShort(e.position()).toInt() and 0xffff))
                        }
                    }
                }
            }
        }
        // GREASE values (RFC 8701) say nothing about what is offered.
        fun grease(v: Int) = (v and 0x0f0f) == 0x0a0a && (v shr 8) == (v and 0xff)
        return Hello(groups.filterNot(::grease), shares.filterNot(::grease))
    }
}
