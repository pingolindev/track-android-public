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

package com.pingolin.track.ui.places

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import com.pingolin.track.R
import com.pingolin.track.databinding.DialogPickOnMapBinding
import com.pingolin.track.ui.map.MapStyleSource
import com.pingolin.track.util.SessionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import javax.inject.Inject
import javax.inject.Named

/**
 * "Pick on map", over the dialog that edits a place: the spot is wherever the map is centered, under the fixed pin,
 * starting on [ARG_LAT], [ARG_LNG]. Done answers it under [RESULT]; Back answers nothing.
 */
@AndroidEntryPoint
class PickOnMapDialog : DialogFragment() {

    private var _binding: DialogPickOnMapBinding? = null
    private val binding get() = _binding!!

    @Inject
    lateinit var sessionManager: SessionManager

    @Inject
    @Named("mapClient")
    lateinit var mapOkHttpClient: okhttp3.OkHttpClient

    private var map: MapLibreMap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_Track)
        // The dialog under it doesn't come back with the screen, so there is nobody left to answer.
        if (savedInstanceState != null) dismissAllowingStateLoss()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        MapLibre.getInstance(requireContext())
        _binding = DialogPickOnMapBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // A window of its own, so the screen's own protection doesn't reach it.
        if (sessionManager.isBlockScreenshotsEnabled()) {
            dialog?.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        binding.toolbar.setNavigationOnClickListener { dismiss() }
        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            this.map = map
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(requireArguments().getDouble(ARG_LAT), requireArguments().getDouble(ARG_LNG)))
                .zoom(START_ZOOM)
                .build()
            loadStyle(map)
        }
        binding.btnDone.setOnClickListener {
            val center = map?.cameraPosition?.target?.wrap() ?: return@setOnClickListener
            setFragmentResult(RESULT, bundleOf(ARG_LAT to center.latitude, ARG_LNG to center.longitude))
            dismiss()
        }
    }

    /** The basemap the main map draws, from its cache, else fetched. */
    private fun loadStyle(map: MapLibreMap) {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val styleUrl = if (dark) sessionManager.getMapDarkStyle() else sessionManager.getMapLightStyle()
        val tileTemplate = sessionManager.getPMTilesTileTemplate()
        viewLifecycleOwner.lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) {
                MapStyleSource.cacheFile(requireContext(), styleUrl, tileTemplate).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
            }
            val json = cached ?: MapStyleSource.fetchAndPatch(mapOkHttpClient, styleUrl, tileTemplate) ?: return@launch
            if (_binding != null) map.setStyle(Style.Builder().fromJson(json))
        }
    }

    override fun onStart() { super.onStart(); _binding?.mapView?.onStart() }
    override fun onResume() { super.onResume(); _binding?.mapView?.onResume() }
    override fun onPause() { _binding?.mapView?.onPause(); super.onPause() }
    override fun onStop() { _binding?.mapView?.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); _binding?.mapView?.onLowMemory() }

    override fun onDestroyView() {
        map = null
        binding.mapView.onDestroy()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "pick-on-map"
        const val RESULT = "pick-on-map"
        const val ARG_LAT = "lat"
        const val ARG_LNG = "lng"
        private const val START_ZOOM = 16.0

        fun startingAt(latitude: Double, longitude: Double) = PickOnMapDialog().apply {
            arguments = bundleOf(ARG_LAT to latitude, ARG_LNG to longitude)
        }
    }
}
