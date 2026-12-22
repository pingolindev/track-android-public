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

package com.pingolin.track.ui.report

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a tap on the helpline's number, text or site opens: the dialer, messages with the keyword, the site. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class HelplineLinksTest {

    @Test
    fun `a number opens the dialer, never a call, and only digits are handed out`() {
        val dial = Helplines.intentFor("tel:08001111")!!
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("tel:08001111", dial.dataString)
        assertNull(Helplines.intentFor("tel:*21#"))
        assertNull(Helplines.intentFor("tel:"))
    }

    @Test
    fun `a text opens messages with the keyword, in the address and as sms_body`() {
        val text = Helplines.intentFor("sms:686868?&body=PARLER")!!
        assertEquals(Intent.ACTION_SENDTO, text.action)
        assertEquals("smsto:686868?body=PARLER", text.dataString)
        assertEquals("PARLER", text.getStringExtra("sms_body"))
        val bare = Helplines.intentFor("sms:234")!!
        assertEquals("smsto:234", bare.dataString)
        assertNull(bare.getStringExtra("sms_body"))
    }

    @Test
    fun `a site opens in the browser, and nothing else opens`() {
        assertEquals(Intent.ACTION_VIEW, Helplines.intentFor("https://www.childline.org.uk")!!.action)
        assertNull(Helplines.intentFor("http://example.com"))
        assertNull(Helplines.intentFor("javascript:alert(1)"))
    }
}
