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

package com.pingolin.track.ui.privacyzones

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.track.R
import com.pingolin.track.databinding.FragmentPrivacyZoneEditorBinding
import com.pingolin.track.domain.privacyzones.PrivacyZoneRule
import com.pingolin.track.ui.map.MapStyleSource
import com.pingolin.track.ui.places.formatDistance
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.uiLocale
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Polygon
import javax.inject.Inject
import javax.inject.Named

/**
 * A privacy zone, new or existing: its center is wherever the map is centered (under the fixed pin), its size the
 * slider's, its circle drawn around the center. Opened from Settings > Privacy zones, or from a long press on the
 * map ([ARG_LAT], [ARG_LNG]).
 */
@AndroidEntryPoint
class PrivacyZoneEditorFragment : Fragment() {

    private var _binding: FragmentPrivacyZoneEditorBinding? = null
    private val binding get() = _binding!!

    private val viewModel: PrivacyZoneEditorViewModel by viewModels()

    @Inject
    lateinit var sessionManager: SessionManager

    @Inject
    @Named("mapClient")
    lateinit var mapOkHttpClient: okhttp3.OkHttpClient

    private var map: MapLibreMap? = null
    private var zoneSource: GeoJsonSource? = null
    private var radiusM: Int = PrivacyZoneRule.DEFAULT_RADIUS_M
    private val zoneId: String? get() = arguments?.getString(ARG_ZONE_ID)

    /**
     * Whether something says where the zone's center is: the zone itself, the point pressed on the map, this
     * phone's position, "Use current location", or the person moving the map. Until then Save saves nothing:
     * with no fix the map rests on its first view, 0, 0, and a zone saved there hides nothing.
     */
    private var centerChosen = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        MapLibre.getInstance(requireContext())
        _binding = FragmentPrivacyZoneEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }

        val existing = viewModel.zone(zoneId)
        if (zoneId != null) binding.toolbar.setTitle(R.string.privacy_zone_edit_title)
        binding.btnDelete.visibility = if (existing != null) View.VISIBLE else View.GONE
        existing?.let { binding.etName.setText(it.name) }

        radiusM = existing?.radiusM ?: PrivacyZoneRule.DEFAULT_RADIUS_M
        binding.sliderSize.value = snapped(radiusM)
        showSize()
        binding.sliderSize.addOnChangeListener { _, value, _ ->
            radiusM = value.toInt()
            showSize()
            drawZone()
        }

        // The first view: the zone, the point pressed on the map, or where this phone last was.
        val start = existing?.let { it.lat to it.lng }
            ?: arguments?.takeIf { it.containsKey(ARG_LAT) && it.containsKey(ARG_LNG) }?.let { it.getDouble(ARG_LAT) to it.getDouble(ARG_LNG) }
            ?: viewModel.ownPosition()
        // A view rebuilt (a rotation) keeps the person's own choice along with the map's camera.
        centerChosen = start != null || savedInstanceState?.getBoolean(STATE_CENTER_CHOSEN) == true

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            this.map = map
            start?.let { (lat, lng) ->
                map.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lng)).zoom(zoomFor(radiusM)).build()
            }
            map.addOnCameraMoveListener { drawZone() }
            map.addOnCameraIdleListener { drawZone() }
            // The person's own move says where the center is; the camera's own (its first view, a fix) doesn't.
            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) centerChosen = true
            }
            loadStyle(map)
            if (start == null) {
                // No zone, no pressed point and no fix sent lately: ask for one, and go there when it comes,
                // unless the person has said where by then.
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.currentPosition()?.let { (lat, lng) ->
                        if (centerChosen) return@let
                        centerChosen = true
                        map.moveCamera(CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder().target(LatLng(lat, lng)).zoom(zoomFor(radiusM)).build(),
                        ))
                    }
                }
            }
        }

        binding.btnCurrentLocation.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val here = viewModel.currentPosition()
                val shown = map
                if (here == null || shown == null) {
                    Toast.makeText(requireContext(), R.string.privacy_zone_location_unavailable, Toast.LENGTH_SHORT).show()
                } else {
                    centerChosen = true
                    shown.animateCamera(CameraUpdateFactory.newLatLng(LatLng(here.first, here.second)))
                }
            }
        }

        binding.btnSave.setOnClickListener {
            // Nowhere yet: the editor stays open with what was typed, and says why.
            if (!centerChosen) {
                binding.tvFailure.setText(R.string.privacy_zone_needs_a_center)
                binding.tvFailure.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val center = map?.cameraPosition?.target?.wrap() ?: return@setOnClickListener
            binding.tvFailure.visibility = View.GONE
            viewModel.save(zoneId, binding.etName.text?.toString().orEmpty(), center.latitude, center.longitude, radiusM)
        }

        binding.btnDelete.setOnClickListener {
            val id = zoneId ?: return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.privacy_zone_delete_confirm)
                .setPositiveButton(R.string.privacy_zone_delete_action) { _, _ -> viewModel.delete(id) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.busy.collect { busy ->
                        binding.btnSave.isEnabled = !busy
                        binding.btnDelete.isEnabled = !busy
                    }
                }
                launch {
                    viewModel.outcomes.collect { outcome ->
                        when (outcome) {
                            PrivacyZoneEditorViewModel.Outcome.Done -> findNavController().navigateUp()
                            is PrivacyZoneEditorViewModel.Outcome.Failed -> {
                                binding.tvFailure.setText(outcome.message)
                                binding.tvFailure.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }
    }

    /** The basemap the main map draws, from its cache, else fetched; then the zone's circle on it. */
    private fun loadStyle(map: MapLibreMap) {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val styleUrl = if (dark) sessionManager.getMapDarkStyle() else sessionManager.getMapLightStyle()
        val tileTemplate = sessionManager.getPMTilesTileTemplate()
        viewLifecycleOwner.lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) {
                MapStyleSource.cacheFile(requireContext(), styleUrl, tileTemplate).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
            }
            val json = cached ?: MapStyleSource.fetchAndPatch(mapOkHttpClient, styleUrl, tileTemplate) ?: return@launch
            if (_binding == null) return@launch
            map.setStyle(Style.Builder().fromJson(json)) { style ->
                val source = GeoJsonSource(ZONE_SOURCE)
                style.addSource(source)
                val color = requireContext().getColor(R.color.primary)
                style.addLayer(FillLayer(ZONE_FILL, ZONE_SOURCE).withProperties(
                    PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(0.18f),
                ))
                style.addLayer(LineLayer(ZONE_LINE, ZONE_SOURCE).withProperties(
                    PropertyFactory.lineColor(color), PropertyFactory.lineWidth(2f),
                ))
                zoneSource = source
                drawZone()
            }
        }
    }

    private fun drawZone() {
        val center = map?.cameraPosition?.target ?: return
        val source = zoneSource ?: return
        val ring = MapStyleSource.circlePoints(center.longitude, center.latitude, radiusM.toDouble())
        source.setGeoJson(FeatureCollection.fromFeature(Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))))
    }

    private fun showSize() {
        val size = formatDistance(radiusM / 1000.0, sessionManager.useMiles(), uiLocale(requireContext()))
        binding.tvSize.text = getString(R.string.privacy_zone_size, size)
        binding.sliderSize.contentDescription = binding.tvSize.text
    }

    /** A Material Slider throws on a value off its steps. */
    private fun snapped(radius: Int): Float {
        val slider = binding.sliderSize
        val clamped = radius.toFloat().coerceIn(slider.valueFrom, slider.valueTo)
        return (slider.valueFrom + Math.round((clamped - slider.valueFrom) / slider.stepSize) * slider.stepSize)
            .coerceIn(slider.valueFrom, slider.valueTo)
    }

    private fun zoomFor(radius: Int): Double = when {
        radius <= 300 -> 15.0
        radius <= 700 -> 14.0
        radius <= 1500 -> 13.0
        radius <= 3000 -> 12.0
        else -> 11.0
    }

    override fun onStart() { super.onStart(); binding.mapView.onStart() }
    override fun onResume() { super.onResume(); binding.mapView.onResume() }
    override fun onPause() { binding.mapView.onPause(); super.onPause() }
    override fun onStop() { binding.mapView.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); _binding?.mapView?.onLowMemory() }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        _binding?.mapView?.onSaveInstanceState(outState)
        outState.putBoolean(STATE_CENTER_CHOSEN, centerChosen)
    }

    override fun onDestroyView() {
        map = null
        zoneSource = null
        binding.mapView.onDestroy()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_ZONE_ID = "zone_id"
        const val ARG_LAT = "lat"
        const val ARG_LNG = "lng"
        private const val ZONE_SOURCE = "privacy-zone-source"
        private const val ZONE_FILL = "privacy-zone-fill"
        private const val ZONE_LINE = "privacy-zone-line"
        private const val STATE_CENTER_CHOSEN = "center_chosen"
    }
}
