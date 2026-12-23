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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The edit dialog's ways to move a place, and "Pick on map". Pinned in the source: both are Fragments with a map or a
 * dialog a JVM test doesn't run. What a save sends is PlaceMoveTest's and PlacesViewModelTest's.
 */
class MovePlaceDialogTest {

    private val fragment = File("src/main/java/com/pingolin/track/ui/places/PlacesFragment.kt").readText()
    private val picker = File("src/main/java/com/pingolin/track/ui/places/PickOnMapDialog.kt").readText()
    private val edit = fragment.substring(fragment.indexOf("private fun showEditPlaceDialog("), fragment.indexOf("private fun showListOrEmpty("))
    private val move = edit.substring(edit.indexOf("private fun bindMove("))

    private fun view(layout: String, id: String): Element {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/layout/$layout.xml")).getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("android:id") == "@+id/$id" }
    }

    @Test
    fun `only the owner is shown a way to move it`() {
        val guard = move.indexOf("if (!place.isOwner) {")
        val shown = move.indexOf("b.layoutMove.visibility = View.VISIBLE")
        assertTrue(guard in 0 until shown)
        assertTrue(move.substring(guard, shown).contains("b.layoutSearch.visibility = View.GONE\n            return"))
        // Hidden until then, in every dialog that shares the layout.
        assertEquals("gone", view("dialog_create_place", "layoutMove").getAttribute("android:visibility"))
    }

    @Test
    fun `a save sends a spot only when one was picked, never the one the dialog opened with`() {
        assertTrue(edit.contains("var spot: PlaceSpot? = null"))
        // Nor any other field left alone.
        for (field in listOf("name", "notes", "icon", "color")) assertTrue(field, edit.contains("                $field = edit.$field,\n"))
        assertTrue(edit.contains("latitude = spot?.latitude,"))
        assertTrue(edit.contains("longitude = spot?.longitude,"))
        assertTrue(edit.contains("address = spot?.line,"))
        assertFalse(edit.contains("latitude = place.latitude"))
    }

    @Test
    fun `search, this phone's position and the map each pick a spot, starting from the place's`() {
        assertTrue(move.contains("bindAddressSearch(b) { lat, lng, line -> choose(PlaceSpot(lat, lng, line, picked = true)) }"))
        assertTrue(move.contains("orNull { locationProvider.currentLocation() }"))
        assertTrue(move.contains("R.string.privacy_zone_location_unavailable"))
        assertTrue(move.contains("PickOnMapDialog.startingAt(latest.latitude, latest.longitude)"))
        assertTrue(move.contains("chooseUnnamed(picked.getDouble(PickOnMapDialog.ARG_LAT), picked.getDouble(PickOnMapDialog.ARG_LNG))"))
        // A late address never lands on another spot.
        assertTrue(move.contains("if (!line.isNullOrBlank() && latest === spot) {"))
    }

    @Test
    fun `the map answers its own centre when Done is tapped, and nothing on Back`() {
        val done = picker.substring(picker.indexOf("binding.btnDone.setOnClickListener {"))
        assertTrue(done.contains("val center = map?.cameraPosition?.target?.wrap() ?: return@setOnClickListener"))
        assertTrue(done.contains("setFragmentResult(RESULT, bundleOf(ARG_LAT to center.latitude, ARG_LNG to center.longitude))"))
        assertEquals(1, Regex("setFragmentResult\\(").findAll(picker).count())
        // The same fixed pin as the privacy-zone editor.
        for (layout in listOf("dialog_pick_on_map", "fragment_privacy_zone_editor")) {
            val xml = File("src/main/res/layout/$layout.xml").readText()
            assertTrue(layout, xml.contains("android:translationY=\"-20dp\""))
            assertTrue(layout, xml.contains("android:src=\"@drawable/ic_pin\""))
        }
    }

    @Test
    fun `the line about alerts shows only for a place that has them`() {
        assertTrue(move.contains("b.tvAlertsMoveWithIt.visibility = if (place.alertsEnabled) View.VISIBLE else View.GONE"))
        assertEquals("@string/place_alerts_move_with_it", view("dialog_create_place", "tvAlertsMoveWithIt").getAttribute("android:text"))
    }

    @Test
    fun `the edit dialog closes only once the save is done, and a failure leaves it as typed`() {
        val save = edit.substring(edit.indexOf("val saving = viewModel.updatePlace("), edit.indexOf("private suspend fun <T> orNull("))
        val busy = save.indexOf("dialogBinding.btnCreate.isEnabled = false")
        val awaited = save.indexOf("saving.await().exceptionOrNull()")
        val closed = save.indexOf("dialog.dismiss()")
        assertTrue(busy in 0 until awaited && awaited < closed)
        assertEquals("nothing else closes it", closed, save.lastIndexOf("dialog.dismiss()"))
        assertTrue(save.contains("if (failure == null) {\n                    dialog.dismiss()"))
        assertTrue(save.substring(closed).contains("dialogBinding.btnCreate.isEnabled = true"))
        assertTrue(save.contains("dialogBinding.tvSaveError.text = why"))
        assertEquals("polite", view("dialog_create_place", "tvSaveError").getAttribute("android:accessibilityLiveRegion"))
    }

    @Test
    fun `the bell sends its area with the alerts, one save at a time`() {
        val bell = File("src/main/java/com/pingolin/track/ui/places/PlaceAlertEditor.kt").readText()
        assertFalse("never on its own, unheard", bell.contains("updatePlace(\n"))
        assertTrue(bell.contains("areaMeters = newArea,"))
        val off = bell.indexOf("saveButton.isEnabled = false")
        val awaited = bell.indexOf("deferred.await()")
        assertTrue(off in 0 until awaited && awaited < bell.indexOf("saveButton.isEnabled = true"))
        assertTrue("a failure is scrolled into view", bell.contains("tvAlertError.visibility = View.VISIBLE\n                showEnd()"))
    }
}
