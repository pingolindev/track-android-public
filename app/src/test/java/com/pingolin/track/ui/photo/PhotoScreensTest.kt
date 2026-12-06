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

import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.pingolin.track.R
import com.pingolin.track.ui.photo.OwnPhotoViewModel.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The photo's screens: the words, every button whole and large enough to tap at 360 dp and any font in any of
 * the app's languages, and what a screen reader is told.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "en-w360dp-h800dp-xxhdpi")
class PhotoScreensTest {

    private fun activity(fontScale: Float = 1f): AppCompatActivity {
        RuntimeEnvironment.setFontScale(fontScale)
        return Robolectric.buildActivity(AppCompatActivity::class.java).setup().get().also { it.setTheme(R.style.Theme_Track) }
    }

    /** [layout] laid out in [activity], with [change] made to it first. */
    private fun laidOut(activity: AppCompatActivity, layout: Int, change: (View) -> Unit = {}): View {
        val holder = FrameLayout(activity)
        val view = LayoutInflater.from(activity).inflate(layout, holder, false)
        change(view)
        holder.addView(view)
        activity.setContentView(holder)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return view
    }

    private val folders = mapOf(
        "en" to "values", "de" to "values-de", "es" to "values-es", "fr" to "values-fr", "ja" to "values-ja", "ko" to "values-ko",
        "pt" to "values-pt", "zh" to "values-b+zh+Hans",
    )

    /** A language's strings by name. The test's resources are English alone, as the app's are for now. */
    private fun words(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val node = nodes.item(i) as org.w3c.dom.Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    @Test
    fun `the words`() {
        val expected = mapOf(
            "photo_title" to "Photo",
            "photo_choose" to "Choose photo",
            "photo_remove" to "Remove photo",
            "photo_hint" to "People in your circles see it.",
            "photo_remove_title" to "Remove photo?",
            "photo_remove_body" to "People will see your initials.",
            "cancel" to "Cancel",
            "remove" to "Remove",
            "photo_crop_title" to "Crop photo",
            "photo_crop_hint" to "Drag to move it. Pinch to zoom.",
            "save" to "Save",
            "photo_unusable" to "This photo can't be used.",
            "photo_too_large" to "Choose a photo under 50 MB.",
            "photo_not_saved" to "The photo couldn't be saved.",
            "photo_not_removed" to "The photo couldn't be removed.",
            "photo_hide" to "Hide photo",
        )
        val english = words("values")
        assertEquals(expected, expected.keys.associateWith { english[it] })
        assertEquals("no other photo text", expected.keys.filter { it.startsWith("photo_") }.toSet(), english.keys.filter { it.startsWith("photo_") }.toSet())
        for ((language, folder) in folders) {
            val words = words(folder)
            for (name in expected.keys) assertTrue("$language $name", !words[name].isNullOrBlank())
            // Why not, in one sentence.
            for (name in listOf("photo_unusable", "photo_too_large", "photo_not_saved", "photo_not_removed")) {
                val text = words.getValue(name)
                assertTrue("$language $name: $text", text.count { it == '.' || it == '。' } == 1 && text.last() in ".。")
            }
        }
    }

    @Test
    fun `what each problem says`() {
        assertEquals(
            listOf(R.string.photo_too_large, R.string.photo_unusable, R.string.photo_not_saved, R.string.photo_not_removed),
            listOf(Problem.TOO_LARGE, Problem.UNUSABLE, Problem.NOT_SAVED, Problem.NOT_REMOVED).map(::photoProblemText),
        )
        val view = TextView(activity())
        showPhotoProblem(view, Problem.TOO_LARGE)
        assertEquals("Choose a photo under 50 MB." to View.VISIBLE, view.text.toString() to view.visibility)
        showPhotoProblem(view, null)
        assertEquals(View.GONE, view.visibility)
    }

    private fun assertWhole(case: String, button: MaterialButton) {
        val name = "$case: \"${button.text}\""
        assertTrue("$name laid out", button.width > 0 && button.height > 0)
        val layout = button.layout
        for (line in 0 until button.lineCount) assertEquals("$name not cut short", 0, layout.getEllipsisCount(line))
        assertEquals("$name all of it", button.text.length, layout.getLineEnd(button.lineCount - 1))
        val room = button.height - button.totalPaddingTop - button.totalPaddingBottom
        assertTrue("$name is $room px tall for ${layout.height} px of text", room >= layout.height - 1)
        val density = button.resources.displayMetrics.density
        assertTrue("$name is ${button.height / density} dp tall", button.height >= 48 * density - 1)
        // No word broken over two lines.
        for (line in 0 until button.lineCount - 1) {
            val end = layout.getLineEnd(line)
            val before = button.text[end - 1]
            assertTrue("$name broken at ${button.text.substring(0, end)}|", before == ' ' || before.code > 0x2E80)
        }
    }

    @Test
    fun `the crop screen's buttons are whole, in any language at any font`() {
        for (fontScale in listOf(1.0f, 1.3f, 2.0f)) for ((language, folder) in folders) {
            val words = words(folder)
            val view = laidOut(activity(fontScale), R.layout.fragment_photo_crop) {
                it.findViewById<MaterialButton>(R.id.btnCancelCrop).text = words["cancel"]
                it.findViewById<MaterialButton>(R.id.btnSaveCrop).text = words["save"]
            }
            val cancel = view.findViewById<MaterialButton>(R.id.btnCancelCrop)
            val save = view.findViewById<MaterialButton>(R.id.btnSaveCrop)
            val case = "$language at $fontScale"
            for (button in listOf(cancel, save)) {
                assertWhole(case, button)
                assertTrue("$case: \"${button.text}\" inside", button.left >= 0 && button.right <= (button.parent as View).width)
            }
            assertTrue("$case: apart", cancel.right <= save.left || cancel.bottom <= save.top)
            assertTrue("$case: the photo keeps room", view.findViewById<View>(R.id.photoCrop).height > 0)
        }
    }

    @Test
    fun `Settings' photo buttons are whole, in any language at any font`() {
        for (fontScale in listOf(1.0f, 1.3f, 2.0f)) for ((language, folder) in folders) {
            val words = words(folder)
            val view = laidOut(activity(fontScale), R.layout.fragment_settings) {
                it.findViewById<MaterialButton>(R.id.btnChoosePhoto).text = words["photo_choose"]
                it.findViewById<MaterialButton>(R.id.btnRemovePhoto).apply { text = words["photo_remove"]; visibility = View.VISIBLE }
            }
            val choose = view.findViewById<MaterialButton>(R.id.btnChoosePhoto)
            val remove = view.findViewById<MaterialButton>(R.id.btnRemovePhoto)
            for (button in listOf(choose, remove)) assertWhole("$language at $fontScale", button)
            assertTrue("one under the other", remove.top >= choose.bottom)
            val density = choose.resources.displayMetrics.density
            val round = view.findViewById<View>(R.id.tvOwnPhoto)
            assertEquals("the round is 56 dp", listOf(56, 56), listOf(round.width, round.height).map { (it / density).toInt() })
        }
    }

    @Test
    fun `a round beside a name or a title is decoration, and a problem is read out as it comes`() {
        val settings = LayoutInflater.from(activity()).inflate(R.layout.fragment_settings, null)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, settings.findViewById<View>(R.id.tvOwnPhoto).importantForAccessibility)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, settings.findViewById<View>(R.id.tvPhotoProblem).accessibilityLiveRegion)
        assertEquals("nothing to remove until there is a photo", View.GONE, settings.findViewById<View>(R.id.btnRemovePhoto).visibility)
        val detail = LayoutInflater.from(activity()).inflate(R.layout.fragment_member_detail, null)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, detail.findViewById<View>(R.id.tvMemberPhoto).importantForAccessibility)
        val crop = LayoutInflater.from(activity()).inflate(R.layout.fragment_photo_crop, null)
        assertEquals("Save works without a gesture", View.IMPORTANT_FOR_ACCESSIBILITY_NO, crop.findViewById<View>(R.id.photoCrop).importantForAccessibility)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, crop.findViewById<View>(R.id.tvCropProblem).accessibilityLiveRegion)
    }

    @Test
    fun `hiding somebody's photo - a switch with its words and no line under it, 48 dp tall, and only for somebody else`() {
        val detail = laidOut(activity(), R.layout.fragment_member_detail) {
            assertEquals("off until it is known to be another member", View.GONE, it.findViewById<View>(R.id.switchHidePhoto).visibility)
            it.findViewById<View>(R.id.switchHidePhoto).visibility = View.VISIBLE
        }
        val switch = detail.findViewById<TextView>(R.id.switchHidePhoto)
        assertEquals("Hide photo", switch.text.toString())
        // What a screen reader says: its words and that it is a switch.
        val spoken = switch.createAccessibilityNodeInfo()
        assertEquals("Hide photo", spoken.text.toString())
        assertEquals("android.widget.Switch", spoken.className.toString())
        assertTrue(spoken.isCheckable && spoken.isClickable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, switch.importantForAccessibility.let { if (it == View.IMPORTANT_FOR_ACCESSIBILITY_AUTO) View.IMPORTANT_FOR_ACCESSIBILITY_YES else it })
        assertTrue(switch.height >= 48 * switch.resources.displayMetrics.density - 1)
        val screen = File("src/main/java/com/pingolin/track/ui/circles/MemberDetailFragment.kt").readText()
        assertTrue(screen.contains("val another = !com.pingolin.track.util.AccountIds.same(userId, sessionManager.getUserId())"))
        assertTrue(screen.contains("binding.switchHidePhoto.visibility = if (another) View.VISIBLE else View.GONE"))
        // The state first, then the listener: the other order would write it back.
        assertTrue(screen.indexOf("binding.switchHidePhoto.isChecked = avatarRepository.isHidden(userId)") in 0 until screen.indexOf("binding.switchHidePhoto.setOnCheckedChangeListener"))
    }

    @Test
    fun `the system's picker, images alone, and no photo permission`() {
        val settings = File("src/main/java/com/pingolin/track/ui/settings/SettingsFragment.kt").readText()
        assertTrue(settings.contains("ActivityResultContracts.PickVisualMedia()"))
        assertTrue(settings.contains("ActivityResultContracts.PickVisualMedia.ImageOnly"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (permission in listOf("READ_MEDIA", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", "android.permission.CAMERA")) {
            assertFalse(permission, manifest.contains(permission))
        }
        // Removing is asked for first, as every removal is.
        val remove = settings.substring(settings.indexOf("binding.btnRemovePhoto.setOnClickListener")).substringBefore("showDestructive()")
        for (part in listOf("R.string.photo_remove_title", "R.string.photo_remove_body", "R.string.remove) { _, _ -> ownPhoto.remove() }", "R.string.cancel, null")) {
            assertTrue(part, remove.contains(part))
        }
    }

    @Test
    fun `the crop screen is a screen of the activity's, under its app lock and screenshot protection, not a window of its own`() {
        val graph = File("src/main/res/navigation/nav_graph.xml").readText()
        assertTrue(graph.contains("""<fragment
        android:id="@+id/photoCropFragment"
        android:name="com.pingolin.track.ui.photo.PhotoCropFragment""""))
        val screen = File("src/main/java/com/pingolin/track/ui/photo/PhotoCropFragment.kt").readText()
        assertTrue(screen.contains("class PhotoCropFragment : Fragment()"))
    }
}
