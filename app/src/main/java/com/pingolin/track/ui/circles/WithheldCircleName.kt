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
import androidx.annotation.StringRes
import com.pingolin.track.R
import com.pingolin.track.util.Words

/**
 * Whether a circle's row holds the name Pingolin put in place of a hidden one: the neutral word in its language's
 * quotes (circle_name_withheld_quoted, CircleRepository.shownName), when the circle list said `name_withheld`.
 */
internal fun isWithheldCircleName(context: Context, name: String): Boolean =
    name == context.getString(R.string.circle_name_withheld_quoted)

/** The marks that open a quote in the app's eight languages, Korean's straight ' included. */
internal const val OPENING_QUOTES = "„“«「『\"'‘‚"

/** Any quote mark, as the one that closes a slot. */
internal const val QUOTE_MARKS = "„“”«»「」『』\"'‘’‚"

/**
 * Whether [template] quotes its argument [slot] (1-based, `%1$s`; a lone `%s` is slot 1): a quote opens just
 * before it and one closes just after it, spaces (no-break ones included) aside.
 */
internal fun quotesSlot(template: String, slot: Int): Boolean {
    val numbered = "%$slot\$s"
    var start = template.indexOf(numbered)
    var end = start + numbered.length
    if (start < 0 && slot == 1) {
        start = template.indexOf("%s")
        end = start + 2
    }
    if (start < 0) return false
    var before = start - 1
    while (before >= 0 && template[before].isWhitespace()) before--
    var after = end
    while (after < template.length && template[after].isWhitespace()) after++
    return before >= 0 && after < template.length && template[before] in OPENING_QUOTES && template[after] in QUOTE_MARKS
}

/**
 * What goes in a circle's slot [slot] of the text [resId]: a circle whose name Pingolin hid holds the quoted neutral
 * word; where this language's own text quotes the slot, the bare circle_name_withheld goes in instead, so the quotes
 * never double. The text decides, never the English: German quotes some circle names the English doesn't
 * (notif_invite_body). Any other name goes in as it is.
 */
internal fun circleNameIn(text: (Int) -> String, @StringRes resId: Int, slot: Int, name: String): String =
    if (name == text(R.string.circle_name_withheld_quoted) && quotesSlot(text(resId), slot)) {
        text(R.string.circle_name_withheld)
    } else {
        name
    }

internal fun circleNameIn(context: Context, @StringRes resId: Int, slot: Int, name: String): String =
    circleNameIn({ context.getString(it) }, resId, slot, name)

internal fun circleNameIn(words: Words, @StringRes resId: Int, slot: Int, name: String): String =
    circleNameIn({ words.get(it) }, resId, slot, name)
