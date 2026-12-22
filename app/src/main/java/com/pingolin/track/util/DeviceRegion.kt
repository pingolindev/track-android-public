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
import android.os.Build
import java.util.Locale

/**
 * The phone's region, from its own region setting: never its location or IP address, and nothing is sent or
 * stored. A language chosen for this app alone can drop the country from Locale.getDefault() (Note Android found
 * an empty country with Note set to French), so the system's languages come first. The same rule as Note Android's
 * DeviceRegion; the report screen's helpline and the default distance unit use it.
 */
object DeviceRegion {

    /** The region for this phone, or null when none of its languages names a country. */
    fun of(context: Context): String? = from(systemLocales(context), Locale.getDefault())

    /**
     * The first of [system] that names a country (two letters, as ISO 3166 has them; a UN M.49 area such as
     * es-419's "419" is not a country), else [app]'s, else null.
     */
    fun from(system: List<Locale>, app: Locale): String? = (system + app).firstNotNullOfOrNull { country(it) }

    private fun country(locale: Locale): String? = locale.country.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }

    /** The phone's languages, leaving out a language set for this app alone. */
    private fun systemLocales(context: Context): List<Locale> = runCatching {
        val list = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(android.app.LocaleManager::class.java)?.systemLocales
        } else {
            null
        } ?: android.content.res.Resources.getSystem().configuration.locales
        (0 until list.size()).map { list.get(it) }
    }.getOrDefault(emptyList()) // none readable (a plain JVM test): Locale.getDefault() decides
}
