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

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.pingolin.track.data.remote.dto.GeocodingPreferences
import com.pingolin.track.util.SecurePrefs
import com.pingolin.track.worker.LandmarkListsWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.pingolin_mobile.GeocodingResult
import uniffi.pingolin_mobile.TileGeocoder

/**
 * Repository for offline geocoding functionality.
 *
 * Privacy: All geocoding is performed locally using downloaded SQLite databases.
 * The server never learns what locations the user is searching for.
 *
 * Preferences (selected regions) are stored encrypted on device using EncryptedSharedPreferences.
 */
@Singleton
class GeocodingRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val gson: Gson,
) {
    companion object {
        private const val TAG = "GeocodingRepository"
        private const val PREFS_NAME = "geocoding_prefs_encrypted"
        /** Device-wide, kept across a sign-out: which folder the geocoding files go in. */
        private const val FOLDER_PREFS = "geocoding_folder"
        private const val KEY_FOLDER = "folder"
        private const val FIRST_FOLDER = "geocoding"
        private const val KEY_PREFERENCES = "preferences"

        /** Recent searches kept for the backspace-and-retype case. */
        private const val SEARCH_CACHE_MAX = 32

        /**
         * How long a memoized search stays good. Long enough to cover editing a
         * query, short enough that a place added today still shows up in the
         * same session.
         */
        private const val SEARCH_CACHE_TTL_MS = 5 * 60 * 1000L

        // The CITIES_* URLs below are hardcoded to match the published
        // city index files and the manifest's `cities.base_url`. If
        // those files are ever published under different names, update
        // both sides. The URLs don't read the manifest.
        private const val CITIES_TIER1_URL = "https://geocoding.pingolin.com/cities/cities-tier1.sqlite.zst"
        private const val CITIES_TIER2_URL = "https://geocoding.pingolin.com/cities/cities-tier2.sqlite.zst"
        private const val CITIES_TIER3_URL = "https://geocoding.pingolin.com/cities/cities-tier3.sqlite.zst"
        /** The best-known places: popularity 15,000 and up. */
        private const val LANDMARKS_1_URL = "https://geocoding.pingolin.com/compact-v1/landmarks/landmarks-1.sqlite.zst"
        /** And those of popularity 10,000 to 14,999 (the California State Capitol's 13,200). */
        private const val LANDMARKS_2_URL = "https://geocoding.pingolin.com/compact-v1/landmarks/landmarks-2.sqlite.zst"
        private const val CITIES_BY_COUNTRY_URL_PREFIX = "https://geocoding.pingolin.com/cities/by-country/"
    }

    private val prefs: SharedPreferences by lazy {
        try {
            SecurePrefs.open(context, PREFS_NAME)
        } catch (e: Exception) {
            // SECURITY: Do NOT fall back to unencrypted storage.
            // Geocoding preferences aren't highly sensitive, but for consistency
            // and defense-in-depth, we require encrypted storage.
            Log.e(TAG, "Failed to create EncryptedSharedPreferences for geocoding", e)
            throw SecurityException(
                "Cannot initialize secure storage for geocoding preferences.",
                e
            )
        }
    }
    /**
     * The folder the geocoding files go in: "geocoding" until the first sign-out, then a new one at each
     * ([resetForSignOut]). A download the previous account started can still end after its sign-out, and the SDK
     * makes its folder again to write it; in a folder of its own it never reaches the next account's searches, and
     * the next sweep deletes it (iOS alike). Every other geocoding folder is swept the first time a process uses
     * this one.
     */
    private val folders: SharedPreferences by lazy { context.getSharedPreferences(FOLDER_PREFS, Context.MODE_PRIVATE) }
    private val folderName: String get() = folders.getString(KEY_FOLDER, FIRST_FOLDER) ?: FIRST_FOLDER
    private val swept = java.util.concurrent.atomic.AtomicBoolean(false)

    private val storageDir: File
        get() {
            if (swept.compareAndSet(false, true)) sweepFolders()
            return File(context.filesDir, folderName).also { it.mkdirs() }
        }

    /** The folder in use, for tests. */
    internal fun geocodingFolder(): File = storageDir

    /** Every geocoding folder but the one in use: what an earlier account left, or what reached it after its sign-out. */
    private fun sweepFolders() {
        val keep = folderName
        context.filesDir.listFiles { f -> f.isDirectory && f.name != keep && (f.name == FIRST_FOLDER || f.name.startsWith("$FIRST_FOLDER-")) }
            ?.forEach { runCatching { it.deleteRecursively() } }
    }

    /**
     * Tile-based geocoder for on-demand tile downloads.
     * This is the PRIMARY geocoder, always available without manual region downloads.
     * Made on first use, and made again after a sign-out ([resetForSignOut]).
     */
    private val tileGeocoderHolder = Resettable { newTileGeocoder() }
    private val tileGeocoder: TileGeocoder get() = tileGeocoderHolder.get()

    /** The default network the geocoder follows for compact cells; let go at a sign-out with the geocoder. */
    @Volatile
    private var compactNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private fun newTileGeocoder(): TileGeocoder =
        TileGeocoder(File(storageDir, "tiles").absolutePath).also { geocoder ->
            // Area and place files as compact cells: a fifth of the download or less, the same files on disk, but
            // slower to write on the phone than a file is to download on a good network (on a slow phone, 4.1 s against 2.6 to
            // 3.4 s for four areas over Wi-Fi). So on a metered network, and in dev builds on any, where they are
            // tried.
            val dev = com.pingolin.track.BuildConfig.ENVIRONMENT == "DEV"
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            geocoder.setCompactFiles(dev || cm?.isActiveNetworkMetered != false)
            // The worldwide name index: which cells hold what was typed, for a search that names no
            // town and finds nothing on the map. On in every build; the Privacy Policy describes it.
            geocoder.setNameIndex(true)
            if (!dev && cm != null) {
                try {
                    val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                        override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                            // runCatching: a geocoder closed at a sign-out answers this with an exception, on the
                            // system's thread.
                            runCatching {
                                geocoder.setCompactFiles(!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                            }
                        }
                    }
                    cm.registerDefaultNetworkCallback(callback)
                    compactNetworkCallback = callback
                } catch (e: Exception) {
                    Log.w(TAG, "compact files: network not followed (${e.javaClass.simpleName})")
                }
            }
        }

    /**
     * Two-tier global city index used as a privacy-preserving "where is
     * this address?" hint. Tier 1 (~7 MB) is lazy-fetched on the first
     * city search; tier 2 (~5 MB) only after tier 1 misses. The query
     * itself never leaves the device. The only network traffic is the
     * static tier downloads (indistinguishable across users).
     */
    private val cityIndexHolder = Resettable { uniffi.pingolin_mobile.CityIndex(File(storageDir, "cities").absolutePath) }
    private val cityIndex: uniffi.pingolin_mobile.CityIndex get() = cityIndexHolder.get()


    private val _preferences = MutableStateFlow<GeocodingPreferences?>(null)
    val preferences: StateFlow<GeocodingPreferences?> = _preferences.asStateFlow()

    private val _downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val downloadProgress: StateFlow<DownloadProgress?> = _downloadProgress.asStateFlow()


    /**
     * [search] over the tiles of [cells] only (tile ids at any precision): what a town's search reads, so the rest of what
     * is loaded neither crowds the town's rows out nor hides a typo the town's own words would correct.
     */
    suspend fun searchIn(
        query: String,
        limit: Int,
        focusLat: Double?,
        focusLng: Double?,
        cells: Set<String>,
    ): List<GeocodingResult> {
        return withContext(Dispatchers.IO) {
            try {
                tileGeocoder.forwardNearIn(query, limit.toUInt(), focusLat, focusLng, cells.toList())
            } catch (e: Exception) {
                Log.w(TAG, "searchIn failed: ${e.message}")
                emptyList()
            }
        }
    }

    /**
     * The well-known places [query] names, best first, by the town search's rule: the list of the best known
     * (popularity 15,000 and up, 6 MB), downloaded on first use when [download], else searched once it is on the
     * phone. The second list (10,000 to 14,999) is 20 MB: it downloads in the background after a town's search or
     * a search that found nothing ([fetchLandmarksAfterMiss]).
     * [nearly]: the places nearly called it, when none is called anything like it.
     */
    suspend fun searchLandmarks(
        query: String,
        limit: Int,
        focusLat: Double?,
        focusLng: Double?,
        nearly: Boolean,
        download: Boolean,
    ): List<uniffi.pingolin_mobile.CityResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 3) return@withContext emptyList()
        try {
            if (!landmarkList(1u, download)) return@withContext emptyList()
            val options = uniffi.pingolin_mobile.CitySearchOptions(
                focusLat = focusLat,
                focusLng = focusLng,
                homeCountry = java.util.Locale.getDefault().country,
                languages = deviceLanguages(),
                typing = true,
                nearly = nearly,
            )
            cityIndex.searchLandmarks(q, limit.toUInt(), options)
        } catch (e: Exception) {
            Log.w(TAG, "landmark search failed: ${e.message}")
            emptyList()
        }
    }

    /** Downloads of the town search's lists that no search waits for. */
    private val listLoads = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val secondLandmarksAsked = java.util.concurrent.atomic.AtomicBoolean(false)

    /** One download of each list of well-known places at a time: the SDK's ensureLandmarks has no guard of its own. */
    private val landmarkLocks = mapOf(1.toUByte() to kotlinx.coroutines.sync.Mutex(), 2.toUByte() to kotlinx.coroutines.sync.Mutex())

    /**
     * Whether list [tier] of well-known places is open: opened from the phone when it is there, on any network (a list
     * fetched on Wi-Fi is found on mobile data after the app starts again), else downloaded when [download].
     */
    private suspend fun landmarkList(tier: UByte, download: Boolean): Boolean {
        if (cityIndex.isLandmarksLoaded(tier) || cityIndex.openLandmarks(tier)) return true
        if (!download) return false
        landmarkLocks.getValue(tier).withLock {
            if (!cityIndex.isLandmarksLoaded(tier) && !cityIndex.openLandmarks(tier)) {
                cityIndex.ensureLandmarks(tier, if (tier == 1.toUByte()) LANDMARKS_1_URL else LANDMARKS_2_URL)
            }
        }
        return true
    }

    /**
     * After a search that found nothing: both lists of well-known places, downloaded in the background, as the place
     * may be one of them and the next search then finds it ([LandmarkListsWorker]: on an unmetered network, now or
     * when the phone is next on one). Nothing when both are on the phone.
     */
    suspend fun fetchLandmarksAfterMiss() = withContext(Dispatchers.IO) {
        if (!landmarkList(1u, false) || !landmarkList(2u, false)) LandmarkListsWorker.enqueue(context)
    }

    /**
     * After a sign-out: forget what this account looked up. AuthRepository deletes the files; this lets go of what
     * the running app still holds of them, the opened tiles, town and place lists, recent searches and region
     * choices, so the next account to sign in starts from nothing, not from the previous one's areas.
     */
    fun resetForSignOut() {
        compactNetworkCallback?.let { callback ->
            runCatching { context.getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        compactNetworkCallback = null
        listLoads.coroutineContext.cancelChildren()
        runCatching { LandmarkListsWorker.cancel(context) }
        tileGeocoderHolder.reset()
        cityIndexHolder.reset()
        // A new folder for the next account, and the old ones gone: a download still running writes into the folder
        // it started with, which nothing reads any more.
        folders.edit().putString(KEY_FOLDER, "$FIRST_FOLDER-${java.util.UUID.randomUUID()}").commit()
        sweepFolders()
        synchronized(searchCache) { searchCache.clear() }
        secondLandmarksAsked.set(false)
        runCatching { prefs.edit().clear().commit() }
        _preferences.value = null
        _downloadProgress.value = null
    }

    private val _landmarkListsArrived = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Emits when the lists of well-known places downloaded after a search that found nothing are both open, and one was
     * not before: a search still showing that miss runs once more (the map's search sheet; the web and iOS alike).
     */
    val landmarkListsArrived: SharedFlow<Unit> = _landmarkListsArrived.asSharedFlow()

    /** Both lists of well-known places on the phone and open; false when one could not be had (the worker tries again). */
    suspend fun downloadLandmarkLists(): Boolean = withContext(Dispatchers.IO) {
        try {
            val before = cityIndex.isLandmarksLoaded(1u) && cityIndex.isLandmarksLoaded(2u)
            val open = landmarkList(1u, true) && landmarkList(2u, true)
            if (open && !before) _landmarkListsArrived.tryEmit(Unit)
            open
        } catch (e: Exception) {
            Log.w(TAG, "landmark lists not downloaded: ${e.message}")
            false
        }
    }

    /**
     * The tiles a place search reads when it found nothing near the map: those of rings 2
     * and 3 around the point that have a place file, each ring nearest first. Two empty rings before the manifest is in.
     */
    suspend fun fartherRings(lat: Double, lng: Double): List<List<String>> = withContext(Dispatchers.IO) {
        try {
            tileGeocoder.fartherRings(lat, lng)
        } catch (e: Exception) {
            Log.w(TAG, "fartherRings failed: ${e.javaClass.simpleName}")
            listOf(emptyList(), emptyList())
        }
    }

    /**
     * The place files alone of [tileIds], never their area files, in their order: the farther-away step. [partCap]: no
     * part over it (a metered network, once the person asked); [total]: no more than that downloaded in all (by itself
     * on an unmetered one). The ids whose places are loaded, and the bytes downloaded.
     */
    suspend fun ensurePlaceTilesLoadedWithin(tileIds: List<String>, partCap: Long?, total: Long?): Pair<List<String>, Long> =
        withContext(Dispatchers.IO) {
            try {
                val bound = { n: Long? -> n?.coerceIn(0L, UInt.MAX_VALUE.toLong())?.toUInt() }
                val loaded = tileGeocoder.ensurePlaceTilesLoadedWithin(tileIds, bound(partCap), bound(total))
                loaded.ids to loaded.bytes.toLong()
            } catch (e: Exception) {
                Log.w(TAG, "ensurePlaceTilesLoadedWithin failed: ${e.javaClass.simpleName}")
                emptyList<String>() to 0L
            }
        }

    /**
     * The area files on the phone (`tile_<id>.sqlite`, the SDK's own names): what a whole-city search on a metered
     * network reads without fetching anything (iOS's tilesOnDisk).
     */
    fun tilesOnPhone(): Set<String> =
        File(storageDir, "tiles").list()?.mapNotNull { name ->
            if (name.startsWith("tile_") && name.endsWith(".sqlite")) name.removePrefix("tile_").removeSuffix(".sqlite") else null
        }?.toSet() ?: emptySet()

    /**
     * The well-known places around a point that [words] names, best first (the town search's rule on the places' names,
     * a name that only holds the first word too): what a town's search ranks its rows by after how well the words match,
     * as other geocoders rank by a place's prominence. From the lists here; the first (6 MB) is fetched when [download]
     * (an unmetered network), and the second (20 MB) then begins to download for the searches after this one.
     */
    suspend fun landmarksIn(words: String, lat: Double, lng: Double, download: Boolean): List<uniffi.pingolin_mobile.CityResult> =
        withContext(Dispatchers.IO) {
            val q = words.trim()
            if (q.length < 3) return@withContext emptyList()
            try {
                landmarkList(1u, download)
                if (!landmarkList(2u, false) && download && secondLandmarksAsked.compareAndSet(false, true)) {
                    listLoads.launch {
                        try {
                            landmarkList(2u, true)
                        } catch (e: Exception) {
                            Log.w(TAG, "landmarks 2 load failed: ${e.message}")
                            secondLandmarksAsked.set(false)
                        }
                    }
                }
                val options = uniffi.pingolin_mobile.CitySearchOptions(
                    focusLat = lat,
                    focusLng = lng,
                    homeCountry = java.util.Locale.getDefault().country,
                    languages = deviceLanguages(),
                    typing = false,
                    nearly = false,
                )
                cityIndex.searchLandmarks(q, 100u, options)
            } catch (e: Exception) {
                Log.w(TAG, "landmarks near a town: ${e.message}")
                emptyList()
            }
        }

    /**
     * Short-lived memo of recent searches.
     *
     * Backspacing is the single most common thing people do in a search box, and
     * without a memo, typing "starbucks", backspacing and retyping re-runs the
     * whole thing: a fresh HTTP round trip and, on premium, another spent credit,
     * for a question just asked.
     *
     * Keyed on the normalized query, the focus point rounded to ~100 m (so
     * camera jitter still hits), the fetch size, and whether the server path
     * was on. Flipping the toggle must not serve the other tier's answer.
     */
    private class CachedSearch(val rows: List<GeocodingResult>, val atElapsedMs: Long)

    private val searchCache = object : LinkedHashMap<String, CachedSearch>(
        /* initialCapacity = */ 16,
        /* loadFactor = */ 0.75f,
        /* accessOrder = */ true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>) =
            size > SEARCH_CACHE_MAX
    }

    private fun searchCacheKey(
        query: String,
        limit: Int,
        focusLat: Double?,
        focusLng: Double?,
    ): String {
        // 3 decimals ~= 100 m: fine enough that a real pan misses the cache,
        // coarse enough that the camera drifting a few metres does not.
        fun coord(d: Double?) = d?.let { "%.3f".format(it) } ?: "-"
        return buildString {
            append(query.trim().lowercase()); append('|')
            append(limit); append('|')
            append(coord(focusLat)); append(','); append(coord(focusLng))
        }
    }

    private fun cachedSearch(key: String): List<GeocodingResult>? = synchronized(searchCache) {
        val hit = searchCache[key] ?: return null
        val ageMs = android.os.SystemClock.elapsedRealtime() - hit.atElapsedMs
        if (ageMs > SEARCH_CACHE_TTL_MS) {
            searchCache.remove(key)
            return null
        }
        hit.rows
    }

    private fun putCachedSearch(key: String, rows: List<GeocodingResult>) = synchronized(searchCache) {
        searchCache[key] = CachedSearch(rows, android.os.SystemClock.elapsedRealtime())
        Unit
    }

    /**
     * Forward geocoding: the addresses and places matching [query] in the tiles on this phone, which hold everywhere
     * the map has been. Nothing leaves the phone: the server never learns what is searched for.
     */
    suspend fun search(
        query: String,
        limit: Int = 10,
        focusLat: Double? = null,
        focusLng: Double? = null,
    ): List<GeocodingResult> = withContext(Dispatchers.IO) {
        val cacheKey = searchCacheKey(query, limit, focusLat, focusLng)
        cachedSearch(cacheKey)?.let { return@withContext it }

        // Fold in tile cache hits. Pass the focus point: it makes the SDK order
        // each tile's rows by distance, so `limit` returns the nearest matches
        // instead of an arbitrary slice the viewport clamp then discards. That
        // slice is what makes "starbucks" from Modesto answer with Minnesota.
        val tileHits = try {
            tileGeocoder.forwardNear(query, limit.toUInt(), focusLat, focusLng)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "Tile forward search failed: ${e.message}")
            emptyList()
        }

        // De-dup by (name, rounded coords): tiles overlap at cell boundaries, so
        // the same venue can arrive from two of them.
        val seen = HashSet<String>()
        val combined = ArrayList<GeocodingResult>(tileHits.size)
        fun key(r: GeocodingResult) =
            "${r.name ?: r.text}|${"%.4f".format(r.lat)}|${"%.4f".format(r.lng)}"
        for (r in tileHits) {
            if (seen.add(key(r))) combined.add(r)
        }

        combined.take(limit).also { putCachedSearch(cacheKey, it) }
    }

    /**
     * Search the global city index for matches. Used by the
     * address-search dialog to disambiguate the rough area before pulling
     * the matching street-level tile.
     *
     * Lazily fetches tier 1 (~7 MB compressed) the first time anyone
     * searches a city-shaped query. If tier 1 returns nothing for a
     * non-empty query, tier 2 (~5 MB delta) is fetched and merged in. Both
     * downloads are static version-pinned files, indistinguishable across
     * users. The server never learns what the user typed.
     *
     * Returns an empty list if both tiers fail to load (offline first
     * launch). UI should fall back to local tile cache + the pick-on-map
     * affordance in that case.
     *
     * The rows are best first: how well a name of the town matches, against its
     * size, its distance from the focus and the device's own country. The SDK
     * orders them (`CityIndex.searchRanked`), as the web's search does; callers
     * show them, and try them, in this order.
     *
     * [typing]: the last word may be unfinished. False for a town taken out of an
     * address.
     */
    suspend fun searchCities(
        query: String,
        limit: Int = 10,
        focusLat: Double? = null,
        focusLng: Double? = null,
        typing: Boolean = true,
    ): List<uniffi.pingolin_mobile.CityResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()

        // Locale fast-path: try the per-country file first when the
        // device locale resolves to a country code. Replaces the
        // first ~7 MB tier-1 download with ~500 KB-2 MB for the
        // typical "user searches their own country" case.
        val country = java.util.Locale.getDefault().country
        if (country.isNotBlank() && country.length == 2) {
            ensureCountryTierLoaded(country)
        }

        // ...but the country file must not be the only thing consulted for a
        // query that names a city. Return early on any country-file hit and
        // "delhi" from a US device matches Delhi, CA, tier 1 never downloads,
        // and Delhi, IN is unreachable; likewise London, Dublin, Berlin.
        // A 1-2 token query is city-shaped: pay the one-time tier-1 download
        // and let the candidates compete (CityIndex.searchRanked orders the rows
        // of every loaded tier together). Address-shaped input (3+ tokens) keeps
        // the cheap path: it is peeled by buildSmartCandidates before it gets
        // here.
        val cityShaped = q.split(Regex("\\s+")).count { it.isNotEmpty() } <= 2
        if (cityShaped) ensureTier1Loaded()

        // A misspelling of another town only once no list still to be fetched can
        // have one called it: Fellbach, in tier 1, is nearly Ferlach, in tier 2.
        val options = uniffi.pingolin_mobile.CitySearchOptions(
            focusLat = focusLat,
            focusLng = focusLng,
            homeCountry = country,
            languages = deviceLanguages(),
            typing = typing,
            nearly = false,
        )
        fun hits(tier: String, nearly: Boolean = false): List<uniffi.pingolin_mobile.CityResult> = try {
            cityIndex.searchRanked(q, limit.toUInt(), options.copy(nearly = nearly))
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "CityIndex $tier search failed: ${e.message}")
            emptyList()
        }

        // Short-circuit on any hit. For a city-shaped query tier 1 is loaded
        // by now, so these hits are ranked against the global index rather
        // than being the locale file's opinion alone. Tiers 2/3 stay
        // unfetched; they are the sub-5K-population long tail.
        val localeHits = hits("locale")
        if (localeHits.isNotEmpty()) return@withContext localeHits

        ensureTier1Loaded()
        val tier1Hits = hits("tier1")
        if (tier1Hits.size >= limit) return@withContext tier1Hits

        // Only pay for tier 2 when tier 1 has nothing (or has space). This
        // is the bandwidth-saving payoff of the two-tier design. Most
        // users searching for major cities never trigger the tier 2
        // download.
        ensureTier2Loaded()
        val withTier2 = hits("tier2")
        if (withTier2.isNotEmpty()) return@withContext withTier2

        // Tier 3: small unincorporated communities (≥500 pop). Lazy-
        // fetched only after tier 2 missed because the long tail
        // shouldn't cost every user bandwidth they'll never use.
        ensureTier3Loaded()
        val tier3Hits = hits("tier3")
        if (tier3Hits.isNotEmpty()) return@withContext tier3Hits

        // No town anywhere is called it: the ones nearly called it.
        hits("nearly", nearly = true)
    }

    /** The languages the person uses, the first preferred: names of towns in these are their names. */
    private fun deviceLanguages(): List<String> {
        val locales = android.os.LocaleList.getDefault()
        return (0 until locales.size()).map { locales[it].toLanguageTag() }
    }

    private suspend fun ensureTier1Loaded() = withContext(Dispatchers.IO) {
        if (cityIndex.isTier1Loaded()) return@withContext
        try {
            cityIndex.ensureTier1(CITIES_TIER1_URL)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "CityIndex tier1 load failed: ${e.message}")
        }
    }

    private suspend fun ensureTier2Loaded() = withContext(Dispatchers.IO) {
        if (cityIndex.isTier2Loaded()) return@withContext
        try {
            cityIndex.ensureTier2(CITIES_TIER2_URL)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "CityIndex tier2 load failed: ${e.message}")
        }
    }

    private suspend fun ensureTier3Loaded() = withContext(Dispatchers.IO) {
        if (cityIndex.isTier3Loaded()) return@withContext
        try {
            cityIndex.ensureTier3(CITIES_TIER3_URL)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "CityIndex tier3 load failed: ${e.message}")
        }
    }

    private suspend fun ensureCountryTierLoaded(cc: String) = withContext(Dispatchers.IO) {
        if (cityIndex.isCountryTierLoaded()) return@withContext
        val url = "${CITIES_BY_COUNTRY_URL_PREFIX}${cc.lowercase()}.sqlite.zst"
        try {
            cityIndex.ensureCountryTier(url)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "CityIndex country $cc load failed: ${e.message}")
        }
    }



    /**
     * Per-city addr+POI shard lookup: lazy-fetches the shard
     * for `geonameId` from the CDN, queries the local addr_index +
     * poi_index for the term, returns the deduplicated tile_ids that
     * contain it. Empty list when:
     *   - the shard doesn't exist on CDN (404, small cities w/o OA)
     *   - the shard has no matches for `term`
     *   - any I/O failure (logged, not raised)
     * Caller treats all three identically and falls back to
     * [ensureTileAndNeighborsLoaded].
     */
    suspend fun lookupCityShardTiles(geonameId: Long, term: String): List<String> =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.lookupCityShardTiles(geonameId, term)
            } catch (e: Exception) {
                android.util.Log.w(
                    "GeocodingRepository",
                    "lookupCityShardTiles failed: ${e.message}",
                )
                emptyList()
            }
        }

    /**
     * Download + load a single tile by manifest tile_id. Used in the
     * surgical path: shard says tile X contains the user's term →
     * load only X instead of the centroid + 8 neighbors. Returns
     * `true` iff the tile is loaded into memory after the call.
     */
    suspend fun ensureTileLoadedById(tileId: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTileLoadedById(tileId)
            } catch (e: Exception) {
                android.util.Log.w(
                    "GeocodingRepository",
                    "ensureTileLoadedById($tileId) failed: ${e.message}",
                )
                false
            }
        }

    /**
     * Download + load several tiles by manifest tile_id, each with its POI tile, four at a time in
     * the SDK: a town's index tiles, a shard's tiles. Ids the manifest doesn't hold are soft misses,
     * and a tile asked for elsewhere at the same moment is fetched once. Returns how many are loaded.
     */
    suspend fun ensureTilesLoadedByIds(tileIds: List<String>): Int =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTilesLoadedByIds(tileIds).toInt()
            } catch (e: Exception) {
                android.util.Log.w(
                    "GeocodingRepository",
                    "ensureTilesLoadedByIds(${tileIds.size}) failed: ${e.message}",
                )
                0
            }
        }

    /**
     * [ensureTilesLoadedByIds], downloading no part larger than [maxBytes]: the name index's cells for a search on a
     * metered network, as [ensureTileForCoordsLoadedWithin] for the area on the map. How many are loaded.
     */
    suspend fun ensureTilesLoadedByIdsWithin(tileIds: List<String>, maxBytes: Long): Int =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTilesLoadedByIdsWithin(tileIds, maxBytes.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt()).toInt()
            } catch (e: Exception) {
                Log.w(TAG, "ensureTilesLoadedByIdsWithin(${tileIds.size}) failed: ${e.message}")
                0
            }
        }

    /**
     * The cells the worldwide name index names for [query], best first, at most [limit]: for a search that
     * names no town and finds nothing on the map. The phone's region comes first for a postcode. Empty while
     * the index is off, could not be read, or holds none of it.
     */
    suspend fun nameIndexCells(query: String, focusLat: Double?, focusLng: Double?, limit: Int): List<String> =
        withContext(Dispatchers.IO) {
            try {
                val home = java.util.Locale.getDefault().country.takeIf { it.length == 2 }
                tileGeocoder.nameIndexCells(query, focusLat, focusLng, home, limit.coerceAtLeast(0).toUInt())
            } catch (e: Exception) {
                // Neither the query nor the place in the log: Log.w survives release builds.
                Log.w(TAG, "nameIndexCells failed: ${e.javaClass.simpleName}")
                emptyList()
            }
        }

    /**
     * A postcode searched for alone ("94133", "SW1A 2AA"), placed from the loaded [cells]: the middle of the
     * addresses that carry it, in the town most of them are in. Null when none of the cells holds it.
     */
    suspend fun postcodeArea(postcode: String, cells: List<String>): GeocodingResult? =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.postcodeArea(postcode, cells)
            } catch (e: Exception) {
                Log.w(TAG, "postcodeArea failed: ${e.javaClass.simpleName}")
                null
            }
        }

    /**
     * Download + load only the single tile covering `(lat, lng)`, no
     * neighbors. Surgical primitive for defaulting a search scope to the
     * current city/viewport: one precision-4 tile (~760 km²) covers the
     * whole city. Returns true iff a tile was loaded. Callers gate this on
     * an unmetered connection. A dense-metro tile can be tens of MB.
     */
    /**
     * [ensureTileForCoordsLoaded], downloading no part (the area file, its places file) larger than [maxBytes]: the
     * area on the map on a metered network. False, with nothing loaded, when the area part does not fit.
     */
    suspend fun ensureTileForCoordsLoadedWithin(lat: Double, lng: Double, maxBytes: Long): Boolean =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTileForCoordsLoadedWithin(lat, lng, maxBytes.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt())
            } catch (e: Exception) {
                // No coordinates in the log: Log.w survives release builds.
                Log.w(TAG, "ensureTileForCoordsLoadedWithin failed: ${e.message}")
                false
            }
        }

    suspend fun ensureTileForCoordsLoaded(lat: Double, lng: Double): Boolean =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTileForCoordsLoaded(lat, lng)
            } catch (e: Exception) {
                // Do NOT log the precise coordinates: Log.w survives release
                // (proguard only strips Log.d/Log.v). Keep the error message only.
                android.util.Log.w(
                    "GeocodingRepository",
                    "ensureTileForCoordsLoaded failed: ${e.message}",
                )
                false
            }
        }

    /**
     * Download + load the tile containing `(lat, lng)` plus its 8
     * geohash neighbors. Fallback path for the smart-fallback search
     * when the per-city shard is missing or returned no match. Picks
     * up streets that sit on tile boundaries (e.g. "900 East 11th"
     * lives in an Austin neighbor tile, not the centroid). Returns
     * the count of tiles that were loaded into memory; per-neighbor
     * failures are logged but don't fail the whole call.
     */
    suspend fun ensureTileAndNeighborsLoaded(lat: Double, lng: Double): Int =
        withContext(Dispatchers.IO) {
            try {
                tileGeocoder.ensureTileAndNeighborsLoaded(lat, lng).toInt()
            } catch (e: Exception) {
                android.util.Log.w(
                    "GeocodingRepository",
                    "ensureTileAndNeighborsLoaded failed: ${e.message}",
                )
                0
            }
        }

    /**
     * The nearest street address to a point, what a POI needs to show a full
     * address when its own record carries no street.
     *
     * The on-device tile geocoder derives a street from the nearest address in the cell.
     */
    suspend fun nearestAddress(lat: Double, lng: Double): GeocodingResult? = reverseGeocode(lat, lng)

    /**
     * Reverse geocoding: the address for a coordinate. Answers from downloaded
     * regions first (local, no network, full coverage), then from
     * tile-based geocoding, which auto-downloads tiles on demand.
     *
     * Privacy: the server never learns which locations the user is looking up.
     */
    suspend fun reverseGeocode(lat: Double, lng: Double): GeocodingResult? = withContext(Dispatchers.IO) {
        // Tile-based geocoding (downloads tiles on demand)
        try {
            tileGeocoder.reverse(lat, lng)
        } catch (e: Exception) {
            android.util.Log.w("GeocodingRepository", "Tile geocoding failed: ${e.message}")
            null
        }
    }


    /**
     * Load preferences from local storage.
     */
    suspend fun loadPreferences(): Result<GeocodingPreferences?> = withContext(Dispatchers.IO) {
        try {
            val json = prefs.getString(KEY_PREFERENCES, null)
            if (json != null) {
                val geocodingPrefs = gson.fromJson(json, GeocodingPreferences::class.java)
                _preferences.value = geocodingPrefs
                Result.success(geocodingPrefs)
            } else {
                _preferences.value = null
                Result.success(null)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Save preferences to local storage.
     */
    suspend fun savePreferences(geocodingPrefs: GeocodingPreferences): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val json = gson.toJson(geocodingPrefs)
            prefs.edit().putString(KEY_PREFERENCES, json).apply()
            _preferences.value = geocodingPrefs
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Mark that the user has been prompted for region selection.
     */
    suspend fun markPrompted(): Result<Unit> {
        val current = _preferences.value ?: GeocodingPreferences(
            regions = emptyList(),
            prompted = false
        )
        return savePreferences(current.copy(prompted = true))
    }

    /**
     * Check if user needs to be prompted for region selection.
     */
    fun needsPrompt(): Boolean {
        return _preferences.value?.prompted != true
    }

    /**
     * Check if geocoding data is available. Tiles download on demand, so
     * this is really "do we have a manifest yet".
     */
    fun hasGeocodingData(): Boolean {
        return tileGeocoder.hasManifest()
    }

    /** Whether an address can be resolved: only from the data on this phone, so when its manifest is here. */
    fun canGeocode(): Boolean = hasGeocodingData()




    /**
     * Initialize repository. Call after login.
     */
    suspend fun initialize() {
        loadPreferences()
        initializeTileGeocoder()
    }

    /**
     * Initialize tile-based geocoder by fetching the manifest.
     * This enables on-demand tile downloads for reverse geocoding.
     *
     * Uses exponential backoff retry to handle transient network errors.
     * Failures are logged but not surfaced to the user since tile geocoding
     * is a non-critical background feature.
     */
    private suspend fun initializeTileGeocoder() = withContext(Dispatchers.IO) {
        // Already loaded in this process: nothing to fetch. initialize() runs on
        // every MainViewModel.initialize(), and fetchManifest has no cache of its own
        // on the device, so each call would download and parse the whole manifest
        // (1.15 MB on the wire, 3.4 MB of JSON).
        if (tileGeocoder.hasManifest()) return@withContext
        val maxRetries = 3
        var delayMs = 1000L // Start with 1 second delay

        for (attempt in 1..maxRetries) {
            try {
                android.util.Log.i("GeocodingRepository", "Tile geocoder initialization attempt $attempt/$maxRetries...")
                val result = tileGeocoder.fetchManifest()
                android.util.Log.i("GeocodingRepository", "Tile manifest fetch returned: $result, hasManifest=${tileGeocoder.hasManifest()}")
                followTownListsVersion()
                return@withContext // Success, exit
            } catch (e: Exception) {
                if (attempt == maxRetries) {
                    // Final attempt failed: log but don't crash
                    android.util.Log.w("GeocodingRepository", "Tile geocoder initialization failed after $maxRetries attempts. " +
                        "Geocoding will be unavailable until next app restart. Error: ${e.message}")
                } else {
                    // Retry with exponential backoff
                    android.util.Log.d("GeocodingRepository", "Tile manifest fetch attempt $attempt failed, retrying in ${delayMs}ms: ${e.message}")
                    delay(delayMs)
                    delayMs *= 2 // Exponential backoff
                }
            }
        }
    }

    /**
     * Town lists published since the ones here were checked are asked about at their next search, not up to a week
     * later: the manifest names the lists' version (the web fetches its lists again on it).
     */
    private fun followTownListsVersion() {
        try {
            cityIndex.followListsVersion(tileGeocoder.citiesVersion())
        } catch (e: Exception) {
            Log.w(TAG, "town lists version: ${e.message}")
        }
    }

    /**
     * Check if tile-based geocoding is available.
     */
    fun hasTileGeocoding(): Boolean {
        return tileGeocoder.hasManifest()
    }

    /**
     * Get count of cached geocoding tiles.
     */
    fun getCachedTileCount(): Int {
        return tileGeocoder.cachedTileCount().toInt()
    }

    /**
     * Clear all cached geocoding tiles.
     */
    suspend fun clearTileCache(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            tileGeocoder.clearCache()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

data class DownloadProgress(
    val regionId: String,
    val progress: Float,
    val state: DownloadState
)

enum class DownloadState {
    DOWNLOADING,
    COMPLETED,
    FAILED
}
