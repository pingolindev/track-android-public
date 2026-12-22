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

import android.util.Log
import java.net.InetAddress
import java.net.Socket
import java.security.Provider
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/**
 * TLS whose key exchange leads with
 * the post-quantum hybrid group.
 *
 * The platform's TLS offers no such group on any Android version: with it, this app's
 * requests negotiate X25519 (seen on Android 10 to 17), while the WebView on the same phones
 * negotiates X25519MLKEM768. A recording of those connections opens once X25519 falls, and
 * they carry the sign-in exchange. So the app brings a TLS library of its own, Conscrypt, and names
 * the groups it offers. Only the handshake changes hands: the certificate decision stays with the
 * trust manager given, the platform's own behind [CompromisedKeyTrustManager].
 *
 * The library is a provider of its own, asked for by object: it is never installed as the process
 * default, so nothing else in the process changes its TLS. Where it cannot load (a phone it has no
 * build for, or anything else going wrong at start), the platform's TLS is used as before: a
 * classical key exchange, never no connection.
 */
object PostQuantumTls {
    private const val TAG = "PostQuantumTls"

    /** The groups a handshake offers, most preferred first: the hybrid, then the platform's own three. */
    val NAMED_GROUPS: Array<String> = arrayOf("X25519MLKEM768", "X25519", "secp256r1", "secp384r1")

    /** The bundled library as a provider; null where it cannot load. */
    private val bundled: Provider? by lazy {
        runCatching { if (Conscrypt.isAvailable()) Conscrypt.newProvider() else null }.getOrNull().also {
            if (it == null) {
                runCatching { Log.w(TAG, "The bundled TLS library did not load: the platform's TLS is used, with a classical key exchange") }
            }
        }
    }

    /** Whether handshakes from [socketFactory] offer the hybrid group: the bundled library loaded. */
    val available: Boolean get() = bundled != null

    /**
     * A socket factory whose every handshake is checked by [trust] and offers [NAMED_GROUPS].
     *
     * Made at its first socket, not here: loading the library and its first TLS context take about
     * 0.2 s on a slow phone, and the app builds its HTTP clients while it
     * starts. The first socket is made on the thread that connects.
     */
    fun socketFactory(trust: X509TrustManager): SSLSocketFactory = Deferred { socketFactory(trust, bundled) }

    /** [socketFactory] with the provider in hand: the platform's own TLS when there is none, or when it fails. */
    internal fun socketFactory(trust: X509TrustManager, provider: Provider?): SSLSocketFactory {
        if (provider != null) {
            runCatching {
                return SSLContext.getInstance("TLS", provider).apply { init(null, arrayOf(trust), null) }.socketFactory
                    .also { Conscrypt.setNamedGroups(it, NAMED_GROUPS) }
            }.onFailure {
                runCatching { Log.w(TAG, "The bundled TLS library could not make a socket factory: the platform's TLS is used", it) }
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
    }

    /** A socket factory that is only made when it is first asked for anything. */
    private class Deferred(make: () -> SSLSocketFactory) : SSLSocketFactory() {
        private val made: SSLSocketFactory by lazy(make)

        override fun getDefaultCipherSuites(): Array<String> = made.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = made.supportedCipherSuites
        override fun createSocket(): Socket = made.createSocket()
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            made.createSocket(s, host, port, autoClose)
        override fun createSocket(host: String?, port: Int): Socket = made.createSocket(host, port)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            made.createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress?, port: Int): Socket = made.createSocket(host, port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            made.createSocket(address, port, localAddress, localPort)
    }

    /** The group [socket]'s handshake agreed on, when the bundled library made the socket. */
    fun negotiatedGroup(socket: SSLSocket): String? =
        runCatching { if (Conscrypt.isConscrypt(socket)) Conscrypt.getGroupName(socket) else null }.getOrNull()
}
