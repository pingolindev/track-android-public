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

package com.pingolin.track.location

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * The unmetered Wi-Fi networks the phone is on right now, as the system reports them.
 *
 * `LocationTrackingService` uses it to tell a walk around the house from a departure: a phone
 * still on the Wi-Fi it was on when it started to move has not left. Only the [Network] handles
 * are kept, never a network's name, so this needs nothing beyond ACCESS_NETWORK_STATE.
 *
 * - Roaming between access points of one network keeps the same [Network]; leaving its range
 *   ends it, and [onLost] runs.
 * - Metered Wi-Fi is left out: a phone's hotspot, or a car's, travels with you, so staying on it
 *   says nothing about having stayed put.
 * - Callbacks arrive on the system's connectivity thread; [now] can be read from any thread.
 *
 * Registered once per service instance ([start] in onCreate, [stop] in onDestroy): every
 * registered callback counts against a per-app limit, so one must never be left behind.
 */
class JoinedWifi(context: Context, private val onLost: () -> Unit) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val joined: MutableSet<Network> = ConcurrentHashMap.newKeySet()
    @Volatile private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            joined.add(network)
        }

        override fun onLost(network: Network) {
            if (joined.remove(network)) onLost()
        }
    }

    fun start() {
        if (registered) return
        val manager = connectivity ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .build()
        try {
            manager.registerNetworkCallback(request, callback)
            registered = true
        } catch (e: RuntimeException) {
            // Without it every move is judged as one with no Wi-Fi: the GPS comes on after
            // a short wait, and no trip is missed.
            Log.w(TAG, "Could not watch Wi-Fi: ${e.message}")
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not stop watching Wi-Fi: ${e.message}")
        }
        joined.clear()
    }

    /** The networks joined right now; empty with no unmetered Wi-Fi, or before the first callback. */
    fun now(): Set<Network> = joined.toSet()

    private companion object {
        const val TAG = "JoinedWifi"
    }
}
