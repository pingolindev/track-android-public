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

package com.pingolin.track.util

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * The app's words for code that has no screen of its own (notifications, the lines a change waiting to sync shows,
 * a repository's refusals): its string resources, in the phone's language. Code that builds a sentence takes a
 * [Words] instead of writing English, so every language gets the same sentence. Tests hand one that reads the English
 * from values/strings.xml.
 */
interface Words {
    /** The string [id], formatted with [args] when there are any (as `Context.getString`). */
    fun get(@StringRes id: Int, vararg args: Any): String

    /** The plural [id] for [count], formatted with [args] (as `Resources.getQuantityString`). */
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String
}

/**
 * The app's [Words] for the two helpers that some hundred call sites use with no Context: [plainText] and the
 * refusal lines of `ApiErrors`. TrackApplication installs it before anything else runs. Until then (plain JVM
 * tests) they say their English, which a test keeps equal to values/strings.xml.
 */
object AppWords {
    @Volatile
    private var words: Words? = null

    fun install(words: Words) {
        this.words = words
    }

    /** String [id] in the phone's language, or [english] when no words are installed. */
    fun get(@StringRes id: Int, english: String): String = words?.get(id) ?: english
}

/** [Words] from [context]'s resources. */
class ContextWords(private val context: Context) : Words {
    override fun get(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    override fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, count, *args)
}
