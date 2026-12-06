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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.pingolin.track.R
import com.pingolin.track.databinding.FragmentPhotoCropBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/** The chosen photo under a square frame: what the frame shows is saved as this account's photo. */
@AndroidEntryPoint
class PhotoCropFragment : Fragment() {

    private var _binding: FragmentPhotoCropBinding? = null
    private val binding get() = _binding!!

    private val viewModel: OwnPhotoViewModel by activityViewModels()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPhotoCropBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { viewModel.cancel() }
        binding.btnCancelCrop.setOnClickListener { viewModel.cancel() }
        binding.btnSaveCrop.setOnClickListener { viewModel.save() }
        binding.photoCrop.onCrop = viewModel::crop
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { viewModel.cancel() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.state.collect { render(it) } }
        }
    }

    private fun render(state: OwnPhotoViewModel.State) {
        val photo = state.photo
        val crop = state.crop
        if (photo == null || crop == null) {
            // Saved, cancelled, or the app was made again without it.
            if (findNavController().currentDestination?.id == R.id.photoCropFragment) findNavController().popBackStack()
            return
        }
        binding.photoCrop.show(photo, crop)
        binding.photoCrop.isEnabled = !state.saving
        binding.btnSaveCrop.isEnabled = !state.saving
        binding.btnCancelCrop.isEnabled = !state.saving
        binding.progressCrop.visibility = if (state.saving) View.VISIBLE else View.INVISIBLE
        showPhotoProblem(binding.tvCropProblem, state.problem)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // Left another way than by its buttons: the photo isn't kept in memory for it.
        if (isRemoving) viewModel.cancel()
    }
}

/** What each problem says. */
@StringRes
internal fun photoProblemText(problem: OwnPhotoViewModel.Problem): Int = when (problem) {
    OwnPhotoViewModel.Problem.TOO_LARGE -> R.string.photo_too_large
    OwnPhotoViewModel.Problem.UNUSABLE -> R.string.photo_unusable
    OwnPhotoViewModel.Problem.NOT_SAVED -> R.string.photo_not_saved
    OwnPhotoViewModel.Problem.NOT_REMOVED -> R.string.photo_not_removed
}

/** [view] saying [problem], or gone. */
internal fun showPhotoProblem(view: android.widget.TextView, problem: OwnPhotoViewModel.Problem?) {
    if (problem != null) view.setText(photoProblemText(problem))
    view.visibility = if (problem != null) View.VISIBLE else View.GONE
}
