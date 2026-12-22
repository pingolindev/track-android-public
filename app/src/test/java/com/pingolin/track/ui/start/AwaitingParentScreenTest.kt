/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.ui.start

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.BuildConfig
import com.pingolin.track.R
import com.pingolin.track.domain.repository.AuthRepository
import com.pingolin.track.domain.repository.AuthRepository.ParentLook
import com.pingolin.track.domain.repository.AuthRepository.Redeemed
import com.pingolin.track.ui.auth.AuthActivity
import com.pingolin.track.ui.main.MainActivity
import com.pingolin.track.util.SessionManager
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Track's start for a child's account no parent has approved yet: the screen's words, asking a parent, a parent's
 * code, the age group's page, Sign Out, and the look at once
 * and every minute that opens Track once a parent has approved. The real activity runs here, its two singletons
 * handed out by a test application the way Hilt's are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AwaitingParentScreenTest.TestApp::class)
class AwaitingParentScreenTest {

    /** Hands out the screen's entry point, as Hilt's application component does. */
    class TestApp : Application(), GeneratedComponentManager<Any> {
        private val component = object : GeneratedComponent, AwaitingParentActivity.Deps {
            override fun authRepository(): AuthRepository = auth
            override fun sessionManager(): SessionManager = session
            // Asks nothing here: holds nobody.
            override fun storeAgeCheck(): com.pingolin.track.domain.storeage.StoreAgeCheck =
                mockk(relaxed = true) { coEvery { runDue(any()) } returns null }
        }

        override fun generatedComponent(): Any = component
    }

    companion object {
        lateinit var auth: AuthRepository
        lateinit var session: SessionManager
    }

    private val app: Application = ApplicationProvider.getApplicationContext()

    /** What each look answers, in turn; AWAITING once they run out. */
    private val answers = ArrayDeque<ParentLook>()
    private var looked = 0
    private var signedIn = true
    private var ageGroup: String? = "13_15"

    @Before
    fun setUp() {
        auth = mockk(relaxed = true)
        session = mockk(relaxed = true)
        every { session.isLoggedIn() } answers { signedIn }
        every { session.getEmail() } returns "kim@pingolin.test"
        every { session.getMinorAgeGroup() } answers { ageGroup }
        coEvery { auth.lookAtParent() } coAnswers {
            looked++
            answers.removeFirstOrNull() ?: ParentLook.AWAITING
        }
        coEvery { auth.logout() } coAnswers {
            signedIn = false
            Result.success(Unit)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun nextOpened(): Intent? = shadowOf(app).nextStartedActivity
    private fun open() = Robolectric.buildActivity(AwaitingParentActivity::class.java).setup().get().also { idle() }

    private fun assertOpensFresh(target: Class<*>, opened: Intent?) {
        assertEquals(target.name, opened?.component?.className)
        val fresh = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals("in a fresh task", fresh, opened!!.flags and fresh)
    }

    @Test
    fun `the words are section 11's, short, and never about keys`() {
        val words = mapOf(
            R.string.parent_needed_title to "A parent needs to approve this account",
            R.string.parent_ask to "Ask a parent",
            R.string.parent_sent to "Sent.",
            R.string.parent_have_code to "I have a code",
            R.string.parent_code_invalid to "That code didn't work.",
            R.string.parent_what_happens to "What happens to your location",
            R.string.parent_grown_up to "I'm 18 now",
        )
        for ((id, text) in words) {
            assertEquals(text, app.getString(id))
            for (word in listOf("key", "token", "encrypt", "—")) assertFalse("$text: $word", app.getString(id).lowercase().contains(word))
        }
        assertEquals("Approved by Sam", app.getString(R.string.parent_approved_by, "Sam"))
    }

    @Test
    fun `the screen says what's needed, and looks every minute until a parent's approval opens Track`() {
        answers += listOf(ParentLook.AWAITING, ParentLook.UNKNOWN, ParentLook.CLEAR)
        val screen = open()

        assertEquals("A parent needs to approve this account", screen.findViewById<TextView>(R.id.tvAwaitingParentTitle).text.toString())
        assertEquals("Signed in as kim@pingolin.test", screen.findViewById<TextView>(R.id.tvAwaitingParentAccount).text.toString())
        assertEquals("looked at once", 1, looked)
        assertNull(nextOpened())

        idleFor(AwaitingParentActivity.LOOK_EVERY_MS)
        assertEquals(2, looked)
        assertNull("a look that couldn't be made opens nothing", nextOpened())

        idleFor(AwaitingParentActivity.LOOK_EVERY_MS)
        assertEquals(3, looked)
        assertOpensFresh(MainActivity::class.java, nextOpened())
        assertTrue(screen.isFinishing)
    }

    @Test
    fun `asking a parent sends the address and says so, and an empty field sends nothing`() {
        coEvery { auth.askParent(any()) } returns true
        val screen = open()
        val status = screen.findViewById<TextView>(R.id.tvAwaitingParentStatus)

        screen.findViewById<Button>(R.id.btnAskParent).performClick()
        idle()
        coVerify(exactly = 0) { auth.askParent(any()) }

        screen.findViewById<EditText>(R.id.etParentEmail).setText("  sam@pingolin.test ")
        screen.findViewById<Button>(R.id.btnAskParent).performClick()
        idle()
        coVerify(exactly = 1) { auth.askParent("sam@pingolin.test") }
        assertEquals("Sent.", status.text.toString())

        coEvery { auth.askParent(any()) } returns false
        screen.findViewById<Button>(R.id.btnAskParent).performClick()
        idle()
        assertEquals("Try again in a moment.", status.text.toString())
    }

    @Test
    fun `a parent's code is sent as the server reads it, a wrong one says so, and the right one opens Track`() {
        coEvery { auth.redeemParentCode(any()) } returns Redeemed.INVALID
        val screen = open()
        val status = screen.findViewById<TextView>(R.id.tvAwaitingParentStatus)
        val code = screen.findViewById<EditText>(R.id.etParentCode)

        code.setText("12345")
        screen.findViewById<Button>(R.id.btnHaveCode).performClick()
        idle()
        coVerify(exactly = 0) { auth.redeemParentCode(any()) }
        assertEquals("not a code: nothing sent", "That code didn't work.", status.text.toString())

        status.text = ""
        code.setText("abcde-12345")
        screen.findViewById<Button>(R.id.btnHaveCode).performClick()
        idle()
        coVerify(exactly = 1) { auth.redeemParentCode("ABCDE12345") }
        assertEquals("That code didn't work.", status.text.toString())
        assertNull(nextOpened())

        coEvery { auth.redeemParentCode(any()) } returns Redeemed.APPROVED
        code.setText("ABCDE 12346")
        screen.findViewById<Button>(R.id.btnHaveCode).performClick()
        idle()
        coVerify(exactly = 1) { auth.redeemParentCode("ABCDE12346") }
        assertOpensFresh(MainActivity::class.java, nextOpened())
    }

    @Test
    fun `the age group's page opens on the account site, and no page shows for an age group this app doesn't know`() {
        val screen = open()
        val about = screen.findViewById<Button>(R.id.btnWhatHappens)
        assertEquals(View.VISIBLE, about.visibility)
        about.performClick()
        val page = nextOpened()
        assertEquals(Intent.ACTION_VIEW, page?.action)
        assertEquals(BuildConfig.ACCOUNT_BASE_URL.trimEnd('/') + "/family/about/13-15", page?.data.toString())

        ageGroup = "a_later_group"
        assertEquals(View.GONE, open().findViewById<Button>(R.id.btnWhatHappens).visibility)
    }

    @Test
    fun `Sign Out signs out and opens the sign-in, and a session ended elsewhere does too`() {
        val screen = open()
        screen.findViewById<Button>(R.id.btnAwaitingParentSignOut).performClick()
        idle()
        coVerify(exactly = 1) { auth.logout() }
        assertOpensFresh(AuthActivity::class.java, nextOpened())

        signedIn = false
        open()
        assertOpensFresh(AuthActivity::class.java, nextOpened())
    }
}
