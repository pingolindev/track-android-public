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
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.pingolin.track.R
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.domain.avatars.PhotoCrop
import com.pingolin.track.domain.repository.AvatarRepository.HeldPicture
import com.pingolin.track.ui.circles.CircleMembersAdapter
import com.pingolin.track.ui.map.MapViewModel
import com.pingolin.track.util.A11yInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** What a picture looks like where initials were: round, in a ring that says whether the person is live. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class MemberPictureTest {

    private val activity = Robolectric.buildActivity(AppCompatActivity::class.java).get().also { it.setTheme(R.style.Theme_Track) }

    private fun picture(color: Int = Color.RED, width: Int = 256, height: Int = 256) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun near(expected: Int, actual: Int, by: Int = 6) = assertTrue(
        "expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
        listOf(Color.alpha(expected) to Color.alpha(actual), Color.red(expected) to Color.red(actual), Color.green(expected) to Color.green(actual), Color.blue(expected) to Color.blue(actual))
            .all { (a, b) -> abs(a - b) <= by },
    )

    private fun drawn(live: Boolean, on: Int = Color.TRANSPARENT, picture: Bitmap = picture()): Bitmap =
        Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(on)
                MemberPicture.draw(this, picture, 50f, 50f, 40f, live)
            }
        }

    @Test
    fun `round, and as it is while the person is live`() {
        val drawn = drawn(live = true)
        near(Color.RED, drawn.getPixel(50, 50))
        near(Color.RED, drawn.getPixel(50, 12))
        assertEquals("nothing in the corners", Color.TRANSPARENT, drawn.getPixel(15, 15))
        assertEquals(Color.TRANSPARENT, drawn.getPixel(50, 5))
    }

    @Test
    fun `without colour and at 60 percent while they aren't, over the grey`() {
        val pixel = drawn(live = false, on = MemberPicture.NOT_LIVE).getPixel(50, 50)
        assertEquals(Color.red(pixel), Color.green(pixel))
        assertEquals(Color.green(pixel), Color.blue(pixel))
        // Red's grey (its luminance, 0.213 of 255) at 60 percent, the grey's 158 under it.
        assertEquals(0.6 * 54 + 0.4 * 158, Color.red(pixel).toDouble(), 8.0)
        assertEquals(0xFF9E9E9E.toInt(), MemberPicture.NOT_LIVE)
        near(MemberPicture.NOT_LIVE, drawn(live = false, on = MemberPicture.NOT_LIVE).getPixel(5, 5))
    }

    @Test
    fun `the middle of one that isn't square`() {
        val wide = picture(Color.BLUE, 300, 100).also {
            Canvas(it).drawRect(100f, 0f, 200f, 100f, android.graphics.Paint().apply { color = Color.RED })
        }
        val drawn = drawn(live = true, picture = wide)
        for ((x, y) in listOf(50 to 50, 14 to 50, 86 to 50, 50 to 14, 50 to 86)) near(Color.RED, drawn.getPixel(x, y))
    }

    @Test
    fun `on a map marker a ring of the fill stays between the picture and the white border`() {
        // The disc's fill reaches 23 dp, its 3 dp border 1.5 dp each side of that: 3 dp of fill are left to see.
        assertEquals(18.5f, MemberPicture.markerRadius(discRadius = 23f, border = 3f, density = 1f), 0.001f)
        assertEquals(55.5f, MemberPicture.markerRadius(discRadius = 69f, border = 9f, density = 3f), 0.001f)
        val map = File("src/main/java/com/pingolin/track/ui/map/MapFragment.kt").readText()
        assertTrue(map.contains("MemberPicture.draw(canvas, picture.bitmap, cx, cy, pictureRadius, live = !isStale)"))
        assertTrue("grey when stale, as the initials' disc", map.contains("val bgColor = if (isStale) Color.parseColor(\"#9e9e9e\") else color"))
    }

    @Test
    fun `the map draws a marker again when a picture changes, and each icon is one person's one picture`() {
        val map = File("src/main/java/com/pingolin/track/ui/map/MapFragment.kt").readText()
        assertTrue(map.contains("avatarRepository.pictures,\n                ) { locations, members, _, _ -> locations to members }"))
        assertTrue(map.contains("\"\${held.ownerId}\${held.avatarId}\".filter { it in '0'..'9' || it in 'a'..'f' }"))
        assertTrue(map.contains("\$sosPart\$picturePart\""))
        // Both markers: the plain one and the fanned-out one, which is never live where they turned sharing off.
        assertEquals(2, Regex("""getOrCreateMemberIcon\(\s*style, colorInt, initials, isStale,[^)]*(?:\([^)]*\))?[^)]*pictureOf\(loc\)""").findAll(map).count())
        assertTrue(map.contains("val isStale = viewModel.drawsFrozen(loc.userId) || !com.pingolin.track.domain.LiveWindow.isLive(ageMs)"))
        assertTrue(map.contains("avatarRepository.pictures.value.of(loc.circleId, loc.userId)"))
    }

    // ---- a member's row ----

    private fun member(userId: String, sharing: String? = null) = CircleMemberEntity(
        circleId = "c-1", userId = userId, displayName = "Ann Smith", role = "member", joinedAt = 0L, locationSharing = sharing,
    )

    private fun adapter() = CircleMembersAdapter(currentUserId = "me", onChangeRole = {}, onRemove = {}, onSecurityDetails = {})

    private fun round(view: TextView): Bitmap {
        val side = View.MeasureSpec.makeMeasureSpec(72, View.MeasureSpec.EXACTLY)
        view.measure(side, side)
        view.layout(0, 0, 72, 72)
        return Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    @Test
    fun `a row shows the picture in place of initials, and initials again when it goes`() {
        val adapter = adapter()
        adapter.submitList(listOf(member("ann"), member("ben")))
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        val avatar = holder.itemView.findViewById<TextView>(R.id.tvMemberAvatar)
        adapter.onBindViewHolder(holder, 0)
        assertEquals("AS", avatar.text.toString())
        val color = MapViewModel.MEMBER_COLORS[0]
        near(color, round(avatar).getPixel(36, 4))

        adapter.setPictures(mapOf("ann" to HeldPicture("ann", "p1", picture())))
        adapter.onBindViewHolder(holder, 0)
        assertEquals("", avatar.text.toString())
        near(Color.RED, round(avatar).getPixel(36, 36))
        near(color, round(avatar).getPixel(36, 1))

        // The same view bound to somebody without one.
        adapter.onBindViewHolder(holder, 1)
        assertEquals("AS", avatar.text.toString())
        near(MapViewModel.MEMBER_COLORS[1], round(avatar).getPixel(36, 4))
        assertEquals(A11yInk.ink(MapViewModel.MEMBER_COLORS[1]), avatar.currentTextColor)

        adapter.setPictures(emptyMap())
        adapter.onBindViewHolder(holder, 0)
        assertEquals("AS", avatar.text.toString())
        near(color, round(avatar).getPixel(36, 4))
    }

    @Test
    fun `a row of somebody whose sharing is off or paused shows it grey, ring and picture - and initials keep their colour`() {
        val adapter = adapter()
        adapter.submitList(listOf(member("off", "off"), member("paused", "paused"), member("none", "off")))
        adapter.setPictures(mapOf("off" to HeldPicture("off", "p1", picture()), "paused" to HeldPicture("paused", "p2", picture())))
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        val avatar = holder.itemView.findViewById<TextView>(R.id.tvMemberAvatar)
        for (position in 0..1) {
            adapter.onBindViewHolder(holder, position)
            val drawn = round(avatar)
            near(MemberPicture.NOT_LIVE, drawn.getPixel(36, 1))
            val middle = drawn.getPixel(36, 36)
            assertEquals(Color.red(middle), Color.blue(middle))
        }
        adapter.onBindViewHolder(holder, 2)
        near(MapViewModel.MEMBER_COLORS[2], round(avatar).getPixel(36, 4))
    }

    @Test
    fun `a changed picture binds the rows again, an unchanged one doesn't`() {
        val adapter = adapter()
        adapter.submitList(listOf(member("ann")))
        var changes = 0
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() { changes++ }
        })
        val first = HeldPicture("ann", "p1", picture())
        adapter.setPictures(mapOf("ann" to first))
        adapter.setPictures(mapOf("ann" to first))
        assertEquals(1, changes)
        adapter.setPictures(mapOf("ann" to HeldPicture("ann", "p2", picture())))
        adapter.setPictures(emptyMap())
        assertEquals(3, changes)
    }

    @Test
    fun `a row is still one spoken label, the name's, with or without a picture`() {
        val adapter = adapter()
        adapter.submitList(listOf(member("ann")))
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        adapter.onBindViewHolder(holder, 0)
        val without = holder.itemView.contentDescription
        adapter.setPictures(mapOf("ann" to HeldPicture("ann", "p1", picture())))
        adapter.onBindViewHolder(holder, 0)
        assertEquals(without, holder.itemView.contentDescription)
        assertTrue(without.startsWith("Ann Smith"))
    }

    @Test
    fun `initials - one or two letters, as the map's markers have them`() {
        assertEquals(listOf("AS", "B", "?", "?", "AB", "É"), listOf("Alice Smith", "bob", "", "   ", "  ann   ben cara ", "élan").map(::initialsOf))
    }

    // ---- the crop screen's view ----

    private val photo = picture(Color.GREEN, 800, 600)

    private fun cropView(): Pair<PhotoCropView, MutableList<PhotoCrop.Crop>> {
        val crops = mutableListOf<PhotoCrop.Crop>()
        val view = PhotoCropView(activity).apply {
            onCrop = { crops += it }
            show(photo, PhotoCrop.start(PhotoCrop.Size(800, 600)))
        }
        val side = View.MeasureSpec.makeMeasureSpec(632, View.MeasureSpec.EXACTLY)
        view.measure(side, side)
        view.layout(0, 0, 632, 632)
        return view to crops
    }

    private fun PhotoCropView.touch(action: Int, vararg points: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val properties = Array(points.size) { MotionEvent.PointerProperties().apply { id = it } }
        val coords = Array(points.size) { MotionEvent.PointerCoords().apply { x = points[it].first; y = points[it].second; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(now, now, action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        onTouchEvent(event)
        event.recycle()
    }

    @Test
    fun `the photo fills the frame, and the rest of it is shaded`() {
        val (view, _) = cropView()
        val drawn = Bitmap.createBitmap(632, 632, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        near(Color.GREEN, drawn.getPixel(316, 316))
        val outside = drawn.getPixel(4, 316)
        assertNotEquals(Color.GREEN, outside)
        assertTrue(Color.alpha(outside) > 0)
    }

    @Test
    fun `the corners the round leaves out are shaded inside the frame, and the round is not`() {
        val (view, _) = cropView()
        val drawn = Bitmap.createBitmap(632, 632, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        near(Color.GREEN, drawn.getPixel(316, 316))
        near(Color.GREEN, drawn.getPixel(316, 60))
        // 24, 24 is inside the frame (from 16) and outside the circle in it.
        val corner = drawn.getPixel(24, 24)
        assertTrue("the corner is ${Integer.toHexString(corner)}", Color.green(corner) in 100..200)
    }

    @Test
    fun `dragged, it moves with the finger once that is more than a tap`() {
        val (view, crops) = cropView()
        // 600 px of frame show 600 px of the photo at 1x.
        view.touch(MotionEvent.ACTION_DOWN, 300f to 300f)
        view.touch(MotionEvent.ACTION_MOVE, 302f to 300f)
        assertEquals("a finger that only trembles", emptyList<Any>(), crops)
        view.touch(MotionEvent.ACTION_MOVE, 340f to 300f)
        view.touch(MotionEvent.ACTION_MOVE, 360f to 300f)
        view.touch(MotionEvent.ACTION_UP, 360f to 300f)
        assertEquals(1, crops.size)
        assertEquals(400.0 - 20.0, crops.single().cx, 0.01)
        assertEquals(300.0, crops.single().cy, 0.01)
    }

    @Test
    fun `two fingers move it by their middle, and one lifted makes it jump nowhere`() {
        val (view, crops) = cropView()
        view.touch(MotionEvent.ACTION_DOWN, 200f to 300f)
        view.touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 200f to 300f, 400f to 300f)
        view.touch(MotionEvent.ACTION_MOVE, 210f to 300f, 410f to 300f)
        val moved = crops.last()
        assertEquals(390.0, moved.cx, 0.01)
        view.touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 210f to 300f, 410f to 300f)
        view.touch(MotionEvent.ACTION_MOVE, 210f to 300f)
        assertEquals("the middle moved to one finger, the photo not", moved, crops.last())
    }

    @Test
    fun `while it saves, the photo stays under the frame as it was`() {
        val (view, crops) = cropView()
        view.touch(MotionEvent.ACTION_DOWN, 300f to 300f)
        view.touch(MotionEvent.ACTION_MOVE, 340f to 300f)
        view.isEnabled = false
        view.touch(MotionEvent.ACTION_MOVE, 360f to 300f)
        assertEquals(emptyList<Any>(), crops)
        val screen = File("src/main/java/com/pingolin/track/ui/photo/PhotoCropFragment.kt").readText()
        assertTrue(screen.contains("binding.photoCrop.isEnabled = !state.saving"))

        // It wasn't saved: from where the finger is now, not from where it was.
        view.isEnabled = true
        view.touch(MotionEvent.ACTION_MOVE, 370f to 300f)
        assertEquals(400.0 - 10.0, crops.single().cx, 0.01)
    }

    @Test
    fun `a tap clicks and changes nothing`() {
        val (view, crops) = cropView()
        var clicks = 0
        view.setOnClickListener { clicks++ }
        view.touch(MotionEvent.ACTION_DOWN, 300f to 300f)
        view.touch(MotionEvent.ACTION_UP, 300f to 300f)
        assertEquals(1, clicks)
        assertEquals(emptyList<Any>(), crops)
        assertFalse(view.isFocusable && view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES)
    }
}
