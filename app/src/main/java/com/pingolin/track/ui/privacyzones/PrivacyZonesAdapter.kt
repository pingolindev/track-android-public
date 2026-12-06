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

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pingolin.track.R
import com.pingolin.track.databinding.ItemPrivacyZoneBinding
import com.pingolin.track.domain.privacyzones.PrivacyZone

/** The zones, by name (or "Privacy zone") and size; a tap opens one in the editor. */
class PrivacyZonesAdapter(
    private val sizeText: (Int) -> String,
    private val onClick: (PrivacyZone) -> Unit,
) : ListAdapter<PrivacyZone, PrivacyZonesAdapter.Holder>(DIFF) {

    class Holder(val binding: ItemPrivacyZoneBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemPrivacyZoneBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val zone = getItem(position)
        val context = holder.binding.root.context
        holder.binding.tvName.text = zone.name.ifBlank { context.getString(R.string.privacy_zone_unnamed) }
        holder.binding.tvSize.text = sizeText(zone.radiusM)
        holder.binding.rowZone.setOnClickListener { onClick(zone) }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<PrivacyZone>() {
            override fun areItemsTheSame(a: PrivacyZone, b: PrivacyZone) = a.id == b.id
            override fun areContentsTheSame(a: PrivacyZone, b: PrivacyZone) = a == b
        }
    }
}
