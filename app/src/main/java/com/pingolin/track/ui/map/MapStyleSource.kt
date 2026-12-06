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

package com.pingolin.track.ui.map

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Point
import com.pingolin.track.util.SessionManager

/** The basemap style the app's maps draw with, and the circles they draw on it: one copy for every map. */
object MapStyleSource {

    private const val TAG = "MapStyleSource"

    /**
     * Where the patched style is cached. Keyed on the PATCH INPUTS as well as the style URL: keyed on the URL
     * alone, the cache would outlive a change to what gets patched IN, and an app update that changes the tile
     * source would replay the previous version's patched style, tile source and all, on its next launch.
     */
    fun cacheFile(context: Context, styleUrl: String, tileTemplate: String): java.io.File =
        java.io.File(context.cacheDir, "map-style-${styleUrl.hashCode()}-${tileTemplate.hashCode()}.json")

    /** Fetch the style JSON and patch its source URL to the self-hosted tiles. */
    suspend fun fetchAndPatch(client: OkHttpClient, styleUrl: String, tileTemplate: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(styleUrl).build()
                val response = client.newCall(request).execute()

                if (!response.isSuccessful) {
                    Log.e(TAG, "Failed to fetch style: ${response.code}")
                    return@withContext null
                }

                val styleJson = response.body?.string() ?: return@withContext null
                val style = JSONObject(styleJson)

                val sources = style.optJSONObject("sources")
                val protomaps = sources?.optJSONObject("protomaps")
                if (protomaps != null) {
                    // Individual tiles, not the archive. The archive is 134 GB,
                    // which Cloudflare will not cache, so reading it directly would
                    // make every directory walk and every tile an origin round trip
                    // from this device that no other device could reuse. The tile
                    // server serves the same data a tile at a time, small enough to
                    // cache at the edge like the sprites and fonts.
                    //
                    // `url` must be REMOVED, not merely overwritten: with both keys
                    // present MapLibre prefers `url` and this does nothing at all.
                    protomaps.remove("url")
                    protomaps.put("tiles", JSONArray().put(tileTemplate))
                    // Free when the source reads `url`: MapLibre takes them from
                    // the archive header. Nothing supplies them with `tiles`.
                    protomaps.put("minzoom", SessionManager.PMTILES_MIN_ZOOM)
                    protomaps.put("maxzoom", SessionManager.PMTILES_MAX_ZOOM)
                }

                style.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch/patch PMTiles style: ${e.message}")
                null
            }
        }

    /**
     * A [numPoints]-gon approximating a circle of [radiusMeters] on the Earth's
     * surface: a great-circle walk in every direction, so the polygon stays a
     * true circle on the ground rather than a lat/lng ellipse at high latitudes.
     */
    fun circlePoints(centerLng: Double, centerLat: Double, radiusMeters: Double, numPoints: Int = 64): List<Point> {
        val earthRadius = 6371000.0 // meters
        val latRad = Math.toRadians(centerLat)
        val lngRad = Math.toRadians(centerLng)
        val angularDistance = radiusMeters / earthRadius

        val points = mutableListOf<Point>()
        for (i in 0..numPoints) {
            val bearing = 2.0 * Math.PI * i / numPoints
            val ptLat = Math.asin(
                Math.sin(latRad) * Math.cos(angularDistance) +
                    Math.cos(latRad) * Math.sin(angularDistance) * Math.cos(bearing)
            )
            val ptLng = lngRad + Math.atan2(
                Math.sin(bearing) * Math.sin(angularDistance) * Math.cos(latRad),
                Math.cos(angularDistance) - Math.sin(latRad) * Math.sin(ptLat)
            )
            points.add(Point.fromLngLat(Math.toDegrees(ptLng), Math.toDegrees(ptLat)))
        }
        return points
    }
}
