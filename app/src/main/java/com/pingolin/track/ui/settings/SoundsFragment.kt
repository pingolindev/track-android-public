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

package com.pingolin.track.ui.settings

import android.app.NotificationManager
import android.media.RingtoneManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.pingolin.track.R
import com.pingolin.track.databinding.FragmentSoundsBinding
import com.pingolin.track.databinding.ItemSoundRowBinding
import com.pingolin.track.domain.sounds.CircleNotifications
import com.pingolin.track.domain.sounds.SoundChannels
import com.pingolin.track.domain.sounds.SoundRule
import com.pingolin.track.domain.sounds.SoundSettingsStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Sounds: how "Notify my circle" reaches this phone, its sound and whether it rings in Do Not Disturb, then each kind
 * of alert's sound. The alarm's sound is its channel's, so its row opens the
 * channel's own page in the phone's settings: a channel's sound is the person's to
 * change there once it exists. A kind's sound is Track's choice on this phone (SoundSettingsStore), heard through the
 * sound's own channel (SoundRouter).
 */
@AndroidEntryPoint
class SoundsFragment : Fragment() {

    @Inject lateinit var soundSettings: SoundSettingsStore

    /** The routine kinds, by the names the phone's channels and the Vermont settings use. */
    private val kinds = listOf(
        SoundRule.PLACE_ALERT to R.string.vermont_kind_place_alert,
        SoundRule.CHECK_IN to R.string.vermont_kind_check_in,
        SoundRule.SAFETY_ALERT to R.string.vermont_kind_safety_alert,
        SoundRule.DESTINATION to R.string.vermont_kind_destination,
        SoundRule.CIRCLE_INVITE to R.string.vermont_kind_circle_invite,
        SoundRule.MEMBER_JOINED to R.string.vermont_kind_member_joined,
    )

    private var _binding: FragmentSoundsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSoundsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }
    }

    override fun onResume() {
        super.onResume()
        // Back from Android's Do Not Disturb access list or a channel's page: show what is true now.
        CircleNotifications.afterAccessChange(requireContext())
        render()
    }

    private fun render() {
        val binding = _binding ?: return
        CircleNotificationsWarning.bind(binding.warning, this) { render() }
        binding.layoutCircleRows.removeAllViews()
        addRow(binding.layoutCircleRows, getString(R.string.sound_row), circleSoundName()) {
            runCatching { startActivity(CircleNotifications.channelSettingsIntent(requireContext())) }
        }
        val passes = CircleNotifications.passesDoNotDisturb(requireContext())
        addRow(binding.layoutCircleRows, getString(R.string.sounds_dnd_row), getString(if (passes) R.string.sounds_on else R.string.sounds_off)) {
            val activity = activity ?: return@addRow
            if (CircleNotifications.hasDoNotDisturbAccess(activity)) {
                // Access given, and still Off: the person changed the channel, so the switch is on its page.
                runCatching { startActivity(CircleNotifications.channelSettingsIntent(activity)) }
            } else {
                DoNotDisturbQuestion.show(activity) { render() }
            }
        }
        binding.layoutKindRows.removeAllViews()
        for ((kind, name) in kinds) {
            val title = getString(name)
            addRow(binding.layoutKindRows, title, SoundPicker.label(requireContext(), soundSettings.typeChoice(kind))) {
                SoundPicker.pickForKind(this, kind, title, soundSettings) { render() }
            }
        }
    }

    /** The alarm channel's sound as the phone names it, or "Silent". */
    private fun circleSoundName(): String {
        val context = requireContext()
        val channel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(CircleNotifications.channelId(requireContext())) ?: return ""
        val sound = channel.sound
        if (channel.importance < NotificationManager.IMPORTANCE_DEFAULT || sound == null) return getString(R.string.sound_silent)
        // One of Track's own sounds by its name; a phone's sound by the phone's.
        SoundChannels.soundOf(context, sound)?.let { return SoundChannels.soundName(context, it) }
        return runCatching { RingtoneManager.getRingtone(context, sound)?.getTitle(context) }.getOrNull().orEmpty()
    }

    private fun addRow(into: LinearLayout, title: String, value: String, onClick: () -> Unit) {
        val row = ItemSoundRowBinding.inflate(layoutInflater, into, false)
        row.tvSoundRowTitle.text = title
        row.tvSoundRowValue.text = value
        row.tvSoundRowValue.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        row.root.setOnClickListener { onClick() }
        into.addView(row.root)
    }

    override fun onPause() {
        super.onPause()
        SoundSample.stop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
