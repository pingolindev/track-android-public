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
package com.pingolin.track.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pingolin.track.domain.avatars.ChosenPhotos
import com.pingolin.track.domain.avatars.PhotoCrop
import com.pingolin.track.domain.repository.AvatarRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Choosing, cropping, saving and removing this account's photo: what the Settings row, the crop screen and the
 * confirmation show and do. The activity's, so a photo on the crop screen outlives a turn of the phone. A photo
 * that can't be used is said in the row; one that wasn't saved, on the crop screen, which stays up.
 */
@HiltViewModel
class OwnPhotoViewModel @Inject constructor(
    private val avatars: AvatarRepository,
    private val photos: ChosenPhotos,
) : ViewModel() {

    enum class Problem { TOO_LARGE, UNUSABLE, NOT_SAVED, NOT_REMOVED }

    data class State(
        val opening: Boolean = false,
        /** The photo on the crop screen, which is up while there is one. */
        val photo: Bitmap? = null,
        val crop: PhotoCrop.Crop? = null,
        val saving: Boolean = false,
        val removing: Boolean = false,
        /** Why the last photo wasn't taken, saved or removed, until the next try. */
        val problem: Problem? = null,
    ) {
        /**
         * What Settings says: nothing that the crop screen says, and not that a photo which is gone couldn't be
         * removed (the removal was made, and its answer lost).
         */
        fun rowProblem(hasPhoto: Boolean): Problem? = problem.takeIf { photo == null && (hasPhoto || it != Problem.NOT_REMOVED) }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** What is shown for this account (and everyone else). */
    val pictures: StateFlow<AvatarRepository.Pictures> = avatars.pictures

    /** Settings is on screen: this account's photo is read again when that was a while ago. */
    fun settingsShown() {
        viewModelScope.launch { avatars.refreshOwn() }
    }

    private var opening: Job? = null

    /** A photo was chosen: the crop screen, or why not. */
    fun choose(uri: Uri) {
        if (_state.value.opening || _state.value.photo != null) return
        _state.update { it.copy(opening = true, problem = null) }
        opening = viewModelScope.launch {
            val opened = photos.open(uri)
            _state.update {
                when (opened) {
                    is ChosenPhotos.Opened.Photo -> it.copy(
                        opening = false,
                        photo = opened.bitmap,
                        crop = PhotoCrop.start(sizeOf(opened.bitmap)),
                    )
                    ChosenPhotos.Opened.TooLarge -> it.copy(opening = false, problem = Problem.TOO_LARGE)
                    ChosenPhotos.Opened.Unusable -> it.copy(opening = false, problem = Problem.UNUSABLE)
                }
            }
        }
    }

    /** Settings was left while a photo opened: it is let go. */
    fun settingsLeft() {
        if (!_state.value.opening) return
        opening?.cancel()
        _state.update { it.copy(opening = false) }
    }

    /** The photo was moved or zoomed under the frame. */
    fun crop(crop: PhotoCrop.Crop) = _state.update { if (it.photo == null || it.saving) it else it.copy(crop = crop) }

    /** Save what the frame shows. */
    fun save() {
        val now = _state.value
        val photo = now.photo ?: return
        val crop = now.crop ?: return
        if (now.saving) return
        _state.update { it.copy(saving = true, problem = null) }
        viewModelScope.launch {
            val jpeg = photos.cut(photo, PhotoCrop.rect(sizeOf(photo), crop))
            val problem = when {
                jpeg == null -> Problem.UNUSABLE
                avatars.setPicture(jpeg) -> null
                else -> Problem.NOT_SAVED
            }
            _state.update { if (problem == null) it.copy(saving = false, photo = null, crop = null) else it.copy(saving = false, problem = problem) }
        }
    }

    /** Leave the crop screen; not while it saves. */
    fun cancel() = _state.update { if (it.saving) it else it.copy(photo = null, crop = null, problem = null) }

    /** Remove this account's photo, confirmed. */
    fun remove() {
        if (_state.value.removing) return
        _state.update { it.copy(removing = true, problem = null) }
        viewModelScope.launch {
            val removed = avatars.removePicture()
            _state.update { it.copy(removing = false, problem = if (removed) null else Problem.NOT_REMOVED) }
        }
    }

    private fun sizeOf(photo: Bitmap) = PhotoCrop.Size(photo.width, photo.height)
}
