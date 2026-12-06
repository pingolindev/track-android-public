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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.pingolin.track.R
import com.pingolin.track.databinding.FragmentPrivacyZonesBinding
import com.pingolin.track.ui.places.formatDistance
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.uiLocale
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Settings > Privacy zones (the words are in strings.xml privacy_zone*). */
@AndroidEntryPoint
class PrivacyZonesFragment : Fragment() {

    private var _binding: FragmentPrivacyZonesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: PrivacyZonesViewModel by viewModels()

    @Inject
    lateinit var sessionManager: SessionManager

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPrivacyZonesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }

        val adapter = PrivacyZonesAdapter(sizeText = ::sizeText) { zone ->
            findNavController().navigate(
                R.id.action_privacy_zones_to_editor,
                bundleOf(PrivacyZoneEditorFragment.ARG_ZONE_ID to zone.id),
            )
        }
        binding.recyclerZones.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerZones.adapter = adapter

        binding.btnAddZone.setOnClickListener {
            if (viewModel.loaded.value != true) {
                showFailure(getString(R.string.privacy_zones_not_loaded))
                viewModel.refresh()
            } else if (!viewModel.mayAdd()) {
                showFailure(getString(R.string.privacy_zones_full))
            } else {
                findNavController().navigate(R.id.action_privacy_zones_to_editor)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.zones, viewModel.loaded) { zones, loaded -> zones to loaded }.collect { (zones, loaded) ->
                    // A list that hasn't loaded is never shown as "no zones".
                    val known = loaded == true || zones.isNotEmpty()
                    binding.tvEmpty.visibility = if (loaded == true && zones.isEmpty()) View.VISIBLE else View.GONE
                    binding.recyclerZones.visibility = if (known && zones.isNotEmpty()) View.VISIBLE else View.GONE
                    if (loaded == false && zones.isEmpty()) showFailure(getString(R.string.privacy_zones_not_loaded))
                    else binding.tvFailure.visibility = View.GONE
                    adapter.submitList(zones.sortedBy { it.name.lowercase() })
                }
            }
        }
    }

    private fun showFailure(text: String) {
        binding.tvFailure.text = text
        binding.tvFailure.visibility = View.VISIBLE
    }

    private fun sizeText(radiusM: Int): String =
        formatDistance(radiusM / 1000.0, sessionManager.useMiles(), uiLocale(requireContext()))

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
