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

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.track.R
import com.pingolin.track.databinding.ItemSoundRowBinding
import com.pingolin.track.domain.sounds.SoundChannels
import com.pingolin.track.domain.sounds.SoundRule
import com.pingolin.track.domain.sounds.SoundSettingsStore

/**
 * The sound pickers: one list for a kind of alert (Sounds), and one for a circle
 * (the circle's dialog) or a person (their page). Picking a sound saves it at once and plays it once; the list stays
 * open so another can be tried.
 */
object SoundPicker {

    private const val TAG = "SoundPicker"

    /** What [value] is called in a list and on a row: Default, Silent or the sound's name. */
    fun label(context: Context, value: String?): String = when (value) {
        null, SoundRule.DEFAULT -> context.getString(R.string.sound_default)
        SoundRule.SILENT -> context.getString(R.string.sound_silent)
        else -> SoundChannels.soundName(context, value)
    }

    /** A kind's list: Default, the six sounds, Silent, and "More sounds", which opens the kind's channel page. */
    fun pickForKind(fragment: Fragment, kind: String, title: String, store: SoundSettingsStore, onChanged: () -> Unit) {
        val context = fragment.requireContext()
        val values = listOf(SoundRule.DEFAULT) + SoundRule.ROUTINE + SoundRule.SILENT
        val labels = values.map { label(context, it) } + context.getString(R.string.sound_more)
        val checked = values.indexOf(store.typeChoice(kind)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                if (which == values.size) {
                    // The phone's own sounds are the channel's: its choice goes back to Default, so the channel's
                    // sound is the one heard.
                    store.setType(kind, SoundRule.DEFAULT)
                    dialog.dismiss()
                    SoundChannels.kindChannel(kind)?.let { openChannel(fragment, it) }
                } else {
                    store.setType(kind, values[which])
                    // Its channel now, so the phone's settings show it before the first alert does.
                    SoundChannels.ensurePreset(context, values[which])
                    SoundSample.play(context, values[which])
                }
                onChanged()
            }
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { SoundSample.stop() }
            .show()
    }

    /** A circle's or a person's list: Default (follow the next level), the six sounds, Silent. */
    fun pickOverride(context: Context, title: String, current: String?, save: (String?) -> Boolean, onChanged: () -> Unit) {
        val values = listOf<String?>(null) + SoundRule.ROUTINE + SoundRule.SILENT
        val labels = values.map { label(context, it) }
        val checked = values.indexOf(current).coerceAtLeast(0)
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { _, which ->
                if (save(values[which])) {
                    values[which]?.let { SoundChannels.ensurePreset(context, it) }
                    SoundSample.play(context, values[which])
                }
                onChanged()
            }
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { SoundSample.stop() }
            .show()
    }

    /** A "Sound" row for a circle or a person: its choice, what it covers, and the list on tap. */
    fun bindOverrideRow(row: ItemSoundRowBinding, current: String?, hint: String, onClick: () -> Unit) {
        val context = row.root.context
        row.tvSoundRowTitle.text = context.getString(R.string.sound_row)
        row.tvSoundRowValue.text = label(context, current)
        row.tvSoundRowValue.visibility = View.VISIBLE
        row.tvSoundRowHint.text = hint
        row.tvSoundRowHint.visibility = View.VISIBLE
        row.root.setOnClickListener { onClick() }
    }

    /** A circle's "Sound" row (its dialog): for its alerts, except circle notifications. */
    fun bindCircleRow(row: ItemSoundRowBinding, circleId: String, store: SoundSettingsStore) {
        val context = row.root.context
        fun render() {
            bindOverrideRow(row, store.circleChoice(circleId), context.getString(R.string.sound_circle_hint)) {
                pickOverride(context, context.getString(R.string.sound_row), store.circleChoice(circleId), { store.setCircle(circleId, it) }) { render() }
            }
        }
        render()
    }

    /**
     * A person's "Sound" row (their page): for alerts about them, except circle notifications. At the Generic detail
     * level the shade names no one, but a sound of their own can: the row says so.
     */
    fun bindPersonRow(row: ItemSoundRowBinding, personId: String, store: SoundSettingsStore, generic: Boolean) {
        val context = row.root.context
        val hint = context.getString(R.string.sound_person_hint) +
            if (generic) "\n" + context.getString(R.string.sound_person_nearby) else ""
        fun render() {
            bindOverrideRow(row, store.personChoice(personId), hint) {
                pickOverride(context, context.getString(R.string.sound_row), store.personChoice(personId), { store.setPerson(personId, it) }) { render() }
            }
        }
        render()
    }

    private fun openChannel(fragment: Fragment, channelId: String) {
        val context = fragment.context ?: return
        runCatching {
            fragment.startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
            )
        }.onFailure { Log.w(TAG, "No channel page: ${it.javaClass.simpleName}") }
    }
}

/** Plays a Track sound once, as a notification would sound, so the person hears what they picked. */
object SoundSample {

    private var player: MediaPlayer? = null

    fun play(context: Context, value: String?) {
        stop()
        if (value == null || value !in SoundRule.SOUNDS) return
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(SoundChannels.attributes())
                setDataSource(context.applicationContext, SoundChannels.soundUri(context, value))
                setOnCompletionListener { done -> done.release(); if (player === done) player = null }
                prepare()
                start()
            }
        }.getOrNull()
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
    }
}
