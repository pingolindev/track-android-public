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

package com.pingolin.track.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Which parts of the app other apps can start or send to: the ones that have to be, and no more in a release. */
class OpenToOtherAppsTest {

    private fun open(manifest: String): List<String> {
        val application = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(manifest)).getElementsByTagName("application").item(0) as Element
        return (0 until application.childNodes.length).mapNotNull { application.childNodes.item(it) as? Element }
            .filter { it.getAttribute("android:exported") == "true" }.map { it.getAttribute("android:name") }
    }

    @Test
    fun `the launcher's screen and UnifiedPush's receiver, nothing else`() {
        assertEquals(listOf(".ui.main.MainActivity", ".service.TrackUnifiedPushReceiver"), open("src/main/AndroidManifest.xml"))
        assertEquals(emptyList<String>(), open("src/gms/AndroidManifest.xml"))
    }

    @Test
    fun `dev builds open the sign-in screen too, for the test drivers`() {
        assertEquals(listOf(".ui.auth.AuthActivity"), open("src/dev/AndroidManifest.xml"))
    }
}
