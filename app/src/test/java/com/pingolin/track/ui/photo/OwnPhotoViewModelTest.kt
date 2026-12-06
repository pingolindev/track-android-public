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
import com.pingolin.track.domain.avatars.ChosenPhotos
import com.pingolin.track.domain.avatars.ChosenPhotos.Opened
import com.pingolin.track.domain.avatars.PhotoCrop
import com.pingolin.track.domain.repository.AvatarRepository
import com.pingolin.track.ui.photo.OwnPhotoViewModel.Problem
import com.pingolin.track.ui.photo.OwnPhotoViewModel.State
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Choosing, cropping, saving and removing this account's photo, as the screens show it. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnPhotoViewModelTest {

    private val avatars: AvatarRepository = mockk(relaxed = true)
    private val photos: ChosenPhotos = mockk()
    private val uri: Uri = mockk()
    private val photo: Bitmap = mockk { every { width } returns 2000; every { height } returns 1000 }
    private val jpeg = byteArrayOf(1, 2, 3)

    private val start = PhotoCrop.start(PhotoCrop.Size(2000, 1000))

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        coEvery { photos.open(uri) } returns Opened.Photo(photo)
        coEvery { photos.cut(any(), any()) } returns jpeg
        coEvery { avatars.setPicture(any()) } returns true
        coEvery { avatars.removePicture() } returns true
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        clearAllMocks()
    }

    private fun viewModel() = OwnPhotoViewModel(avatars, photos)

    @Test
    fun `a photo that opens is on the crop screen at 1x in the middle, and saving it saves what the frame shows`() = runTest {
        val vm = viewModel()
        vm.choose(uri)
        assertEquals(State(opening = true), vm.state.value)
        advanceUntilIdle()
        assertEquals(State(photo = photo, crop = start), vm.state.value)

        val moved = PhotoCrop.Crop(2.0, 700.0, 400.0)
        vm.crop(moved)
        vm.save()
        assertEquals(State(photo = photo, crop = moved, saving = true), vm.state.value)
        advanceUntilIdle()
        assertEquals(State(), vm.state.value)
        coVerify(exactly = 1) { photos.cut(photo, PhotoCrop.rect(PhotoCrop.Size(2000, 1000), moved)) }
        coVerify(exactly = 1) { avatars.setPicture(jpeg) }
    }

    @Test
    fun `a photo that can't be used is said where it was chosen, until the next try`() = runTest {
        for ((opened, problem) in listOf(Opened.TooLarge to Problem.TOO_LARGE, Opened.Unusable to Problem.UNUSABLE)) {
            val vm = viewModel()
            coEvery { photos.open(uri) } returns opened
            vm.choose(uri)
            advanceUntilIdle()
            assertEquals(State(problem = problem), vm.state.value)
            coEvery { photos.open(uri) } returns Opened.Photo(photo)
            vm.choose(uri)
            assertNull(vm.state.value.problem)
            advanceUntilIdle()
            assertSame(photo, vm.state.value.photo)
        }
    }

    @Test
    fun `one photo at a time`() = runTest {
        val vm = viewModel()
        vm.choose(uri)
        vm.choose(mockk())
        advanceUntilIdle()
        vm.choose(mockk())
        advanceUntilIdle()
        coVerify(exactly = 1) { photos.open(any()) }
        assertSame(photo, vm.state.value.photo)
    }

    @Test
    fun `a photo that isn't saved stays on the crop screen with why, and Save can be pressed again`() = runTest {
        val vm = viewModel()
        vm.choose(uri)
        advanceUntilIdle()
        coEvery { avatars.setPicture(any()) } returns false
        vm.save()
        advanceUntilIdle()
        assertEquals(State(photo = photo, crop = start, problem = Problem.NOT_SAVED), vm.state.value)

        coEvery { photos.cut(any(), any()) } returns null
        vm.save()
        advanceUntilIdle()
        assertEquals(State(photo = photo, crop = start, problem = Problem.UNUSABLE), vm.state.value)

        coEvery { photos.cut(any(), any()) } returns jpeg
        coEvery { avatars.setPicture(any()) } returns true
        vm.save()
        assertNull("not said while it tries again", vm.state.value.problem)
        advanceUntilIdle()
        assertEquals(State(), vm.state.value)
    }

    @Test
    fun `while it saves, nothing is cropped, cancelled or saved twice`() = runTest {
        val vm = viewModel()
        vm.choose(uri)
        advanceUntilIdle()
        val saved = CompletableDeferred<Boolean>()
        coEvery { avatars.setPicture(any()) } coAnswers { saved.await() }
        vm.save()
        vm.save()
        advanceUntilIdle()
        vm.crop(PhotoCrop.Crop(3.0, 1.0, 1.0))
        vm.cancel()
        assertEquals(State(photo = photo, crop = start, saving = true), vm.state.value)
        coVerify(exactly = 1) { avatars.setPicture(any()) }
        saved.complete(true)
        advanceUntilIdle()
        assertEquals(State(), vm.state.value)
    }

    @Test
    fun `cancelling lets the photo go and says nothing`() = runTest {
        val vm = viewModel()
        vm.choose(uri)
        advanceUntilIdle()
        coEvery { avatars.setPicture(any()) } returns false
        vm.save()
        advanceUntilIdle()
        vm.cancel()
        assertEquals(State(), vm.state.value)
        vm.save()
        advanceUntilIdle()
        coVerify(exactly = 1) { avatars.setPicture(any()) }
    }

    @Test
    fun `Settings left while a photo opens - it is let go`() = runTest {
        val opened = CompletableDeferred<Opened>()
        coEvery { photos.open(uri) } coAnswers { opened.await() }
        val vm = viewModel()
        vm.choose(uri)
        advanceUntilIdle()
        vm.settingsLeft()
        opened.complete(Opened.Photo(photo))
        advanceUntilIdle()
        assertEquals(State(), vm.state.value)

        // Not one that is on the crop screen, which Settings is left for.
        coEvery { photos.open(uri) } returns Opened.Photo(photo)
        vm.choose(uri)
        advanceUntilIdle()
        vm.settingsLeft()
        assertSame(photo, vm.state.value.photo)
    }

    @Test
    fun `removing - and why not, until the next try`() = runTest {
        val vm = viewModel()
        coEvery { avatars.removePicture() } returns false
        vm.remove()
        vm.remove()
        assertEquals(State(removing = true), vm.state.value)
        advanceUntilIdle()
        assertEquals(State(problem = Problem.NOT_REMOVED), vm.state.value)
        coVerify(exactly = 1) { avatars.removePicture() }

        coEvery { avatars.removePicture() } returns true
        vm.remove()
        advanceUntilIdle()
        assertEquals(State(), vm.state.value)
    }

    @Test
    fun `Settings doesn't say that a photo which is gone couldn't be removed, nor what the crop screen says`() {
        assertEquals(Problem.NOT_REMOVED, State(problem = Problem.NOT_REMOVED).rowProblem(hasPhoto = true))
        assertNull("its answer was lost, and it went", State(problem = Problem.NOT_REMOVED).rowProblem(hasPhoto = false))
        for (problem in listOf(Problem.TOO_LARGE, Problem.UNUSABLE)) for (hasPhoto in listOf(true, false)) {
            assertEquals(problem, State(problem = problem).rowProblem(hasPhoto))
            assertNull(State(photo = photo, problem = problem).rowProblem(hasPhoto))
        }
        assertNull(State(photo = photo, problem = Problem.NOT_SAVED).rowProblem(hasPhoto = true))
        assertNull(State().rowProblem(hasPhoto = true))
        val settings = File("src/main/java/com/pingolin/track/ui/settings/SettingsFragment.kt").readText()
        assertTrue(settings.contains("showPhotoProblem(b.tvPhotoProblem, state.rowProblem(hasPhoto = own != null))"))
    }

    @Test
    fun `Settings on screen reads the photo again when that was a while ago`() = runTest {
        viewModel().settingsShown()
        advanceUntilIdle()
        coVerify(exactly = 1) { avatars.refreshOwn() }
    }
}
