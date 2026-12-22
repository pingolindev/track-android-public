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

package com.pingolin.track.ui.circles

import android.content.Context
import android.view.LayoutInflater
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.pingolin.track.R
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.databinding.ItemChooseWhoSeesBinding
import com.pingolin.track.databinding.SheetChooseWhoSeesBinding
import com.pingolin.track.domain.repository.AvatarRepository
import com.pingolin.track.ui.map.MapViewModel
import com.pingolin.track.ui.photo.MemberPicture
import com.pingolin.track.util.AccountIds
import com.pingolin.track.util.plainTextOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * "Choose who sees your location": shown once, right after a minor's own accept of an invitation, and
 * nowhere else. One row per member who doesn't see their location yet (everyone but whoever's invitation
 * they accepted), each with Share and Not now, and "Share with everyone listed". Each tap is a PUT.
 * Dismissed or answered, it doesn't come back: later choices are the switch on each member's row.
 */
object ChooseWhoSeesSheet {

    /** The members it asks about: those of [members] this account hides its location from, never itself. */
    fun askAbout(members: List<CircleMemberEntity>, selfUserId: String?): List<CircleMemberEntity> =
        members.filter { it.yourLocationHidden && !AccountIds.same(it.userId, selfUserId) && it.userId != selfUserId }

    /**
     * Shows it for [members] of the circle [circleName] (null: not known here, and not said). [choose] makes the
     * PUT for one member (true: share); [scope] runs it. Returns the sheet, or null when there is no one to ask about.
     */
    fun show(
        context: Context,
        scope: CoroutineScope,
        circleName: String?,
        members: List<CircleMemberEntity>,
        pictures: Map<String, AvatarRepository.HeldPicture>,
        choose: suspend (userId: String, shared: Boolean) -> Result<Boolean>,
    ): BottomSheetDialog? {
        if (members.isEmpty()) return null
        val inflater = LayoutInflater.from(context)
        val b = SheetChooseWhoSeesBinding.inflate(inflater)
        // In code, not in the layout: the attribute is ignored before Android 9.
        androidx.core.view.ViewCompat.setAccessibilityHeading(b.tvChooseTitle, true)
        b.tvChooseCircle.text = circleName
        b.tvChooseCircle.visibility = if (circleName.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
        val sheet = BottomSheetDialog(context)
        sheet.setContentView(b.root)

        /** The rows still on the sheet, by member. */
        val rows = linkedMapOf<String, ItemChooseWhoSeesBinding>()

        fun answered(userId: String) {
            rows.remove(userId)?.let { b.chooseRows.removeView(it.root) }
            if (rows.isEmpty()) sheet.dismiss()
        }

        fun failed(error: Throwable?) {
            Toast.makeText(context, error?.plainTextOrNull() ?: context.getString(R.string.went_wrong_try_again), Toast.LENGTH_SHORT).show()
        }

        fun busy(row: ItemChooseWhoSeesBinding, on: Boolean) {
            row.btnChoiceShare.isEnabled = !on
            row.btnChoiceNotNow.isEnabled = !on
        }

        members.forEachIndexed { index, member ->
            val row = ItemChooseWhoSeesBinding.inflate(inflater, b.chooseRows, false)
            val name = member.displayName.ifBlank { context.getString(R.string.member_unknown) }
            row.tvChoiceName.text = name
            MemberPicture.bind(
                view = row.tvChoiceAvatar,
                initials = name.split(" ").mapNotNull { it.firstOrNull() }.take(2).joinToString("").uppercase(),
                color = MapViewModel.MEMBER_COLORS[index % MapViewModel.MEMBER_COLORS.size],
                picture = pictures[member.userId],
                live = true,
                ringDp = 2f,
            )
            // Said with the member's name: every row has the same two buttons.
            row.btnChoiceShare.contentDescription = listOf(row.btnChoiceShare.text, name).joinToString(", ")
            row.btnChoiceNotNow.contentDescription = listOf(row.btnChoiceNotNow.text, name).joinToString(", ")
            for ((button, shared) in listOf(row.btnChoiceShare to true, row.btnChoiceNotNow to false)) {
                button.setOnClickListener {
                    busy(row, true)
                    scope.launch {
                        val result = choose(member.userId, shared)
                        if (result.isSuccess) answered(member.userId) else {
                            busy(row, false)
                            failed(result.exceptionOrNull())
                        }
                    }
                }
            }
            rows[member.userId] = row
            b.chooseRows.addView(row.root)
        }

        b.btnShareAll.setOnClickListener {
            b.btnShareAll.isEnabled = false
            scope.launch {
                var failure: Throwable? = null
                for ((userId, row) in rows.entries.toList()) {
                    busy(row, true)
                    val result = choose(userId, true)
                    if (result.isSuccess) answered(userId) else {
                        busy(row, false)
                        failure = result.exceptionOrNull() ?: failure
                    }
                }
                if (rows.isNotEmpty()) {
                    b.btnShareAll.isEnabled = true
                    failed(failure)
                }
            }
        }
        sheet.show()
        return sheet
    }
}
