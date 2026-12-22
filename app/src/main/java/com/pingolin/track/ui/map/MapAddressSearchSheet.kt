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

package com.pingolin.track.ui.map

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.pingolin.track.R
import com.pingolin.track.databinding.DialogMapAddressSearchBinding
import com.pingolin.track.domain.repository.GeocodingRepository
import com.pingolin.track.domain.repository.SearchArea
import com.pingolin.track.domain.repository.SmartSearchResult
import com.pingolin.track.domain.repository.SmartSearchScope
import com.pingolin.track.domain.repository.fartherSearch
import com.pingolin.track.domain.repository.looksFarther
import com.pingolin.track.domain.repository.searchAreaFromViewport
import com.pingolin.track.domain.repository.smartSearch
import com.pingolin.track.domain.repository.widened
import com.pingolin.track.domain.repository.widens
import com.pingolin.track.ui.places.AddressSearchAdapter
import com.pingolin.track.ui.places.label
import com.pingolin.track.ui.places.searchScopeLine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult
import javax.inject.Inject

/**
 * How long typing must pause before a search runs.
 *
 * It must stay comfortably longer than the gap between keystrokes. At 250 ms a
 * ten-character query fires ten searches, each cancelling the last mid-flight,
 * and on the premium path each one also spends (or tries to mint) an anonymous
 * credit. 350 ms is the usual search-as-you-type figure: still feels immediate,
 * but a continuous typist produces one request rather than one per character.
 */
private const val SEARCH_DEBOUNCE_MS = 350L

/** Rows one answer holds: the same cap as iOS's sheet, so the two return the same rows for the same query. */
private const val ROW_LIMIT = 8

/**
 * Map-screen address search bottom sheet. Mirrors the smart-fallback search
 * PlacesFragment uses for create-place: the user types an address (or POI, or
 * city) and the sheet:
 *   1. Runs the local TileGeocoder forward search across cached tiles, confined
 *      to the map viewport handed over by [setViewport].
 *   2. Runs the global CityIndex search for city candidates.
 *   3. If both come back empty, parses a "&lt;address&gt;, &lt;city&gt;[, &lt;state&gt;]" or
 *      "&lt;words…&gt; &lt;city&gt;[ &lt;state&gt;]" hint, resolves the city, surgically loads
 *      the per-city addr+POI shard's tile_ids (or the centroid + 8 geohash
 *      neighbours as a fallback), then re-searches the remainder against the
 *      freshly-loaded tile.
 *
 * The viewport clamp in step 1 is what makes this behave like Google Maps: an
 * unqualified query only returns what is on screen, and you reach anywhere else
 * by naming it, which drops through to step 3, where no clamp applies.
 *
 * Picking a result calls back to the host fragment with the chosen coordinates +
 * a display label; the host flies the map there and drops a tapped marker (the
 * same state as if the user had tapped that spot).
 */
@AndroidEntryPoint
class MapAddressSearchSheet : BottomSheetDialogFragment() {

    @Inject
    lateinit var geocodingRepository: GeocodingRepository

    @Inject
    lateinit var sessionManager: com.pingolin.track.util.SessionManager

    private var listener: OnLocationPickedListener? = null

    // Map centre, set by the host before the sheet is shown. Lets the search
    // proximity-rank toward what's on screen and, on a miss, default the scope to
    // the current city.
    private var focusLat: Double? = null
    private var focusLng: Double? = null

    // Visible map bounds, set by the host before the sheet is shown. Confines an
    // unqualified query to what the user can actually see.
    private var viewport: SearchArea? = null

    private var _binding: DialogMapAddressSearchBinding? = null
    private val binding get() = _binding!!

    /**
     * Run [block] only while the sheet's view is alive.
     *
     * `binding` is `_binding!!` and the search coroutine can outlive
     * `onDestroyView`, cancelling the scope is NOT a guarantee that it stops,
     * because a `catch (Throwable)` anywhere downstream swallows the
     * cancellation. Reaching `binding` directly from a suspend path crashes with
     * an NPE a second or so after dismissal, from whichever callback ran last.
     * Every such access has to go through this.
     */
    private inline fun withBinding(block: (DialogMapAddressSearchBinding) -> Unit) {
        _binding?.let(block)
    }

    private var searchJob: Job? = null

    /** How far one search reaches: the map view (then, by itself, the whole city and farther away), or a row's tap. */
    private enum class Reach { MAP_VIEW, WHOLE_CITY, FARTHER }

    /** The answer on screen and its query: a row's wider answer joins it. */
    private var shown: Pair<String, SmartSearchResult>? = null

    /** The query searched once more when the lists of well-known places arrived after it found nothing. */
    private var searchedAgain: String? = null

    fun interface OnLocationPickedListener {
        /**
         * Called when the user picks a result. `label` is the display
         * line (street + locality, or city/state, or POI name +
         * locality); `lat`/`lng` are the chosen coordinates. The host
         * should fly the map there and drop a tapped marker so the
         * location-card actions surface like a deliberate map tap.
         */
        fun onLocationPicked(label: String, lat: Double, lng: Double)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogMapAddressSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState) as BottomSheetDialog
        dialog.behavior.skipCollapsed = true
        dialog.setOnShowListener {
            // A fixed tall height, so the search input can't shift as the result
            // list grows beneath it. With wrap_content the sheet is anchored to the
            // bottom of the screen and creeps upward each time results arrive, which
            // is jarring mid-type; every map search keeps the input as a stable
            // visual anchor.
            val bottomSheet = dialog.findViewById<View>(
                com.google.android.material.R.id.design_bottom_sheet
            )
            if (bottomSheet != null) {
                // 90%, not 100%: the strip of dimmed map left at the top is what
                // makes tap-outside-to-dismiss discoverable.
                val targetHeight = (resources.displayMetrics.heightPixels * 0.9).toInt()
                bottomSheet.layoutParams.height = targetHeight
                bottomSheet.requestLayout()
                dialog.behavior.peekHeight = targetHeight
            }
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        return dialog
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val adapter = AddressSearchAdapter(
            onCachedClick = { hit -> deliverGeocoding(hit) },
            onCityClick = { city -> deliverCity(city) },
            // Only this surface has a map behind it, so only its rows show a
            // distance: it is what separates two branches of the same chain.
            focusLat = focusLat,
            focusLng = focusLng,
            useMiles = sessionManager.useMiles(),
        )
        binding.rvMapSearchResults.layoutManager = LinearLayoutManager(requireContext())
        binding.rvMapSearchResults.adapter = adapter
        // Not the layout's line: the map hands over no view while it has none yet (MapFragment's
        // showAddressSearchSheet), and then "this part of the map" is wrong from the start.
        binding.tvMapSearchHint.text = startHint()

        binding.etMapSearchQuery.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString().orEmpty().trim()
                searchJob?.cancel()
                if (q.isEmpty()) {
                    adapter.clear()
                    binding.tvMapSearchHint.text = startHint()
                    binding.tvMapSearchHint.visibility = View.VISIBLE
                    binding.tvMapSearchLoading.visibility = View.GONE
                    return
                }
                binding.tvMapSearchHint.visibility = View.GONE
                searchJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(SEARCH_DEBOUNCE_MS)
                    runSmartFallbackSearch(q, adapter)
                }
            }
        })

        binding.etMapSearchQuery.requestFocus()

        // The lists of well-known places downloaded after a search that found nothing: a search still showing that miss
        // runs once more by itself, so nobody has to ask again. The web and iOS alike.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                geocodingRepository.landmarkListsArrived.collect {
                    val (q, answer) = shown ?: return@collect
                    val typed = _binding?.etMapSearchQuery?.text?.toString()?.trim()
                    if (typed != q || answer.addresses.isNotEmpty() || answer.cities.isNotEmpty() || searchedAgain == q) return@collect
                    searchedAgain = q
                    searchJob?.cancel()
                    searchJob = viewLifecycleOwner.lifecycleScope.launch { runSmartFallbackSearch(q, adapter) }
                }
            }
        }
    }

    /**
     * Run the shared smart-fallback search. The helper owns each step (local + cities, the comma/whitespace candidate
     * loop with shard lookup or neighbour fallback, the landmarks and the name index); this layer runs them in the order
     * iOS's PlaceSearchModel does: the map view first, then by itself the whole city under the map (on a metered
     * network the city's tiles on the phone only), then, when nothing was found, farther away
     * (by itself only on an unmetered network). A metered network offers what it left on a tap.
     */
    private suspend fun runSmartFallbackSearch(
        q: String,
        adapter: AddressSearchAdapter,
        reach: Reach = Reach.MAP_VIEW,
    ) {
        showLoading(
            when (reach) {
                Reach.MAP_VIEW -> R.string.places_searching
                Reach.WHOLE_CITY -> R.string.map_search_searching_whole_city
                Reach.FARTHER -> R.string.map_search_searching_farther
            },
        )

        // An unrequested download waits for an unmetered network; a row's tap, or a town typed into the query, is a
        // request (the same rule on every platform).
        val unmetered = try {
            val cm = context?.getSystemService(android.net.ConnectivityManager::class.java)
            cm != null && !cm.isActiveNetworkMetered
        } catch (e: Exception) {
            false
        }
        val lat = focusLat
        val lng = focusLng
        val hasFocus = lat != null && lng != null
        val before = shown?.takeIf { it.first == q }?.second

        var widened = reach != Reach.MAP_VIEW
        var result = when (reach) {
            Reach.MAP_VIEW -> {
                val first = geocodingRepository.smartSearch(
                    query = q,
                    limit = ROW_LIMIT,
                    focusLat = lat,
                    focusLng = lng,
                    allowMeteredTileLoad = unmetered,
                    area = viewport,
                    onProgress = ::showProgress,
                )
                if (_binding == null) return
                if (lat != null && lng != null && widens(first, hasFocus)) {
                    // The map view's rows show while the city is searched.
                    show(q, adapter, first, widened = false, unmetered = unmetered, reach = reach, interim = true)
                    showLoading(R.string.map_search_searching_whole_city)
                    // "Search the whole city" is the search leaving the viewport, so it runs unclamped.
                    val wide = geocodingRepository.smartSearch(
                        query = q,
                        limit = ROW_LIMIT,
                        focusLat = lat,
                        focusLng = lng,
                        allowMeteredTileLoad = unmetered,
                        cityWide = true,
                        area = null,
                        onProgress = ::showProgress,
                    )
                    if (_binding == null) return
                    widened = true
                    widened(first, wide, ROW_LIMIT, lat, lng, q)
                } else {
                    first
                }
            }
            Reach.WHOLE_CITY -> {
                val wide = geocodingRepository.smartSearch(
                    query = q,
                    limit = ROW_LIMIT,
                    focusLat = lat,
                    focusLng = lng,
                    allowMeteredTileLoad = true,
                    cityWide = true,
                    area = null,
                    onProgress = ::showProgress,
                )
                if (_binding == null) return
                if (before != null && lat != null && lng != null) widened(before, wide, ROW_LIMIT, lat, lng, q) else wide
            }
            Reach.FARTHER -> before ?: SmartSearchResult(emptyList(), emptyList(), null)
        }

        // Farther away: by itself on an unmetered network once nothing is found; on a metered one only from its row.
        val farther = when {
            lat == null || lng == null || !looksFarther(q, result, hasFocus) -> false
            reach == Reach.FARTHER -> true
            else -> unmetered && !result.moreToDownload
        }
        if (farther && lat != null && lng != null) {
            showLoading(R.string.map_search_searching_farther)
            val rows = geocodingRepository.fartherSearch(q, ROW_LIMIT, lat, lng, asked = reach == Reach.FARTHER)
            if (_binding == null) return
            if (rows.isNotEmpty()) result = result.copy(addresses = rows, cities = emptyList(), scopedTo = null, farther = true)
        }
        show(q, adapter, result, widened = widened, unmetered = unmetered, reach = reach)
    }

    private fun showLoading(text: Int) = withBinding { b ->
        b.tvMapSearchExpand.visibility = View.GONE
        b.tvMapSearchLoading.text = getString(text)
        b.tvMapSearchLoading.visibility = View.VISIBLE
    }

    /**
     * Put an answer on screen: its rows under where they came from ("Farther away", a town, "In this area"), or the
     * empty state; then the row a metered network offers, one at a time: the rest of the city while it is missing, else
     * farther away once nothing is found there.
     */
    private fun show(
        q: String,
        adapter: AddressSearchAdapter,
        result: SmartSearchResult,
        widened: Boolean,
        unmetered: Boolean,
        reach: Reach,
        interim: Boolean = false,
    ) {
        val b = _binding ?: return
        if (!interim) {
            b.tvMapSearchLoading.visibility = View.GONE
            shown = q to result
        }
        if (result.addresses.isNotEmpty() || result.cities.isNotEmpty()) {
            val scopeLabel = if (result.farther) {
                getString(R.string.map_search_farther_away)
            } else {
                result.scopedTo?.let { scope -> requireContext().searchScopeLine(scope, R.string.places_search_in, R.string.places_search_in_this_area) }
            }
            // Rows from farther away all sit under their heading, and the well-known places a query names keep their
            // order (nearest first): none leads for being named what was typed.
            if (result.farther || result.ordered) {
                adapter.submit(result.addresses, result.cities, cachedSectionTitle = scopeLabel)
            } else {
                adapter.submit(result.addresses, result.cities, cachedSectionTitle = scopeLabel, query = q)
            }
            b.tvMapSearchHint.visibility = View.GONE
        } else {
            adapter.clear()
            b.tvMapSearchHint.text = emptyStateFor(q, result.scopedTo, widened)
            b.tvMapSearchHint.visibility = View.VISIBLE
        }
        if (interim) return
        val hasFocus = focusLat != null && focusLng != null
        val offer = when {
            unmetered || !hasFocus -> null
            result.moreToDownload && reach != Reach.WHOLE_CITY -> R.string.map_search_beyond_view_metered to Reach.WHOLE_CITY
            reach != Reach.FARTHER && looksFarther(q, result, hasFocus) -> R.string.map_search_farther_metered to Reach.FARTHER
            else -> null
        }
        if (offer == null) {
            b.tvMapSearchExpand.visibility = View.GONE
            return
        }
        b.tvMapSearchExpand.text = getString(offer.first)
        b.tvMapSearchExpand.visibility = View.VISIBLE
        b.tvMapSearchExpand.setOnClickListener {
            searchJob?.cancel()
            searchJob = viewLifecycleOwner.lifecycleScope.launch {
                runSmartFallbackSearch(q, adapter, reach = offer.second)
            }
        }
    }

    /**
     * Progress line shown while the search downloads tiles for a resolved
     * scope. `null` clears it. Invoked from inside the search coroutine, so
     * it must tolerate a dismissed sheet.
     */
    private fun showProgress(scope: SmartSearchScope?) = withBinding { b ->
        if (scope == null) {
            b.tvMapSearchLoading.visibility = View.GONE
            return@withBinding
        }
        b.tvMapSearchLoading.text = requireContext().searchScopeLine(scope, R.string.places_search_loading, R.string.places_search_loading_this_area)
        b.tvMapSearchLoading.visibility = View.VISIBLE
    }

    /**
     * Empty-state copy. When the viewport clamp is what emptied the list the
     * user needs to know results were restricted to the screen; otherwise
     * "0 results" reads as "this place doesn't exist" and hides the way out
     * (name a city). Once the search reached past the map view by itself, it
     * says no more than that nothing was found.
     */
    private fun emptyStateFor(q: String, scope: SmartSearchScope?, widened: Boolean): String =
        when {
            scope != null -> requireContext().searchScopeLine(scope, R.string.places_search_no_match_in, R.string.places_search_no_match_in_this_area)
            viewport != null && !widened -> getString(R.string.map_search_no_match_here, q)
            else -> getString(R.string.places_search_no_match)
        }

    private fun deliverGeocoding(hit: GeocodingResult) {
        listener?.onLocationPicked(label = hit.text, lat = hit.lat, lng = hit.lng)
        hideKeyboard()
        dismiss()
    }

    private fun deliverCity(city: CityResult) {
        listener?.onLocationPicked(label = city.label(), lat = city.lat, lng = city.lng)
        hideKeyboard()
        dismiss()
    }

    private fun hideKeyboard() = withBinding { b ->
        val imm = context
            ?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(b.etMapSearchQuery.windowToken, 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchJob?.cancel()
        searchJob = null
        _binding = null
        listener = null
    }

    fun setOnLocationPickedListener(l: OnLocationPickedListener) {
        listener = l
    }

    /** What the empty sheet says: "this part of the map" only once the map handed over its view ([setViewport]). */
    private fun startHint(): String =
        getString(if (viewport != null) R.string.map_search_hint_view else R.string.map_search_hint)

    /** Set the map center so the search can rank toward / default to it. */
    fun setFocus(lat: Double, lng: Double) {
        focusLat = lat
        focusLng = lng
    }

    /**
     * Set the visible map bounds. An unqualified query then only returns
     * results inside them (padded a little; see [searchAreaFromViewport]).
     * Leave unset to search every cached tile, which is what the create-place
     * and destination dialogs want since they have no map on screen.
     */
    fun setViewport(south: Double, west: Double, north: Double, east: Double) {
        viewport = searchAreaFromViewport(south, west, north, east)
    }
}
