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
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pingolin.track.R
import com.pingolin.track.domain.repository.AuthRepository
import com.pingolin.track.domain.storeage.AgeGroup
import com.pingolin.track.domain.storeage.StoreAgeCheck
import com.pingolin.track.domain.storeage.StoreAgeMarks
import com.pingolin.track.ui.auth.AuthActivity
import com.pingolin.track.ui.main.MainActivity
import com.pingolin.track.util.SessionManager
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * The screen in place of the app while a store age check holds the account:
 * its words from each fresh look, the change behind the password check and where it goes, Sign out, and the look
 * every minute. The real activity runs here, its singletons handed out by a test application as Hilt's are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = StoreAgeScreenTest.TestApp::class)
class StoreAgeScreenTest {

    /** Hands out the screen's entry point, as Hilt's application component does. */
    class TestApp : Application(), GeneratedComponentManager<Any> {
        private val component = object : GeneratedComponent, StoreAgeActivity.Deps {
            override fun authRepository(): AuthRepository = auth
            override fun sessionManager(): SessionManager = session
            override fun storeAgeCheck(): StoreAgeCheck = check
        }

        override fun generatedComponent(): Any = component

        override fun onCreate() {
            super.onCreate()
            setTheme(R.style.Theme_Track)
        }
    }

    companion object {
        lateinit var auth: AuthRepository
        lateinit var session: SessionManager
        lateinit var check: StoreAgeCheck
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"

    /** What each look finds, in turn; the last one again once they run out. */
    private val looks = ArrayDeque<StoreAgeCheck.Look>()
    private var last: StoreAgeCheck.Look = StoreAgeCheck.Look.NoAnswer
    private var looked = 0
    private var signedIn = true
    private var minorState: String? = null
    private var awaiting = false
    private var hold: StoreAgeMarks.Hold? = StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.YOUNGER)
    private val typed = mutableListOf<Pair<String, String>>()
    private var lowered = AuthRepository.Lowered.DONE

    @Before
    fun setUp() {
        ShadowDialog.reset()
        auth = mockk(relaxed = true)
        session = mockk(relaxed = true)
        check = mockk(relaxed = true)
        every { session.isLoggedIn() } answers { signedIn }
        every { session.getMinorState() } answers { minorState }
        every { session.isAwaitingParent() } answers { awaiting }
        every { check.hold() } answers { hold }
        coEvery { check.lookAgain(any()) } coAnswers {
            looked++
            (looks.removeFirstOrNull() ?: last).also { last = it }
        }
        coEvery { auth.lowerAgeGroup(any(), any()) } coAnswers {
            typed += firstArg<String>() to String(secondArg<CharArray>())
            lowered
        }
        coEvery { auth.logout() } coAnswers {
            signedIn = false
            Result.success(Unit)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun nextOpened(): Intent? = shadowOf(app).nextStartedActivity
    private fun open() = Robolectric.buildActivity(StoreAgeActivity::class.java).setup().get().also { idle() }

    private fun assertOpensFresh(target: Class<*>, opened: Intent?) {
        assertEquals(target.name, opened?.component?.className)
        val fresh = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals("in a fresh task", fresh, opened!!.flags and fresh)
    }

    private fun text(screen: StoreAgeActivity, id: Int) = screen.findViewById<TextView>(id).text.toString()
    private fun shown(screen: StoreAgeActivity, id: Int) = screen.findViewById<View>(id).visibility == View.VISIBLE

    private fun <T : View> find(view: View, type: Class<T>): T? = when {
        type.isInstance(view) -> type.cast(view)
        view is android.view.ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), type) }
        else -> null
    }

    @Test
    fun `the words are the contract's, short, and never about keys or how the store knows`() {
        val words = mapOf(
            R.string.store_age_title_under_13 to "Your Google Account says you're under 13.",
            R.string.store_age_title_13_15 to "Your Google Account says you're 13 to 15.",
            R.string.store_age_title_16_17 to "Your Google Account says you're 16 or 17.",
            R.string.store_age_text to "This Pingolin account is set up for someone older.",
            R.string.store_age_change_under_13 to "Change this account to under 13",
            R.string.store_age_change_13_15 to "Change this account to 13 to 15",
            R.string.store_age_change_16_17 to "Change this account to 16 or 17",
            R.string.store_age_sign_out to "Sign out",
            R.string.store_age_confirm_leave to "A parent will need to approve this account. You'll leave your circles, and circles you started will end.",
            R.string.store_age_confirm_parent to "A parent will need to approve this account.",
            R.string.store_age_confirm_stays to "Your parent's approval stays.",
            R.string.store_age_confirm_change to "Change",
            R.string.went_wrong_try_again to "Something went wrong. Try again.",
            R.string.store_age_change_needs_parent to "A parent needs to approve the latest changes in Family Link.",
            R.string.store_age_cant_check to "Can't check right now. Try again when you're online.",
        )
        for ((id, words) in words) {
            assertEquals(words, app.getString(id))
            for (word in listOf("key", "token", "encrypt", "—", "settings", "verif")) {
                assertFalse("$words: $word", app.getString(id).lowercase().contains(word))
            }
        }
    }

    @Test
    fun `the store says younger - its group from the look, the change, and Sign out`() {
        looks += StoreAgeCheck.Look.Younger(AgeGroup.FROM_13_TO_15)
        val screen = open()
        assertEquals("looked at once", 1, looked)
        assertEquals("Your Google Account says you're 13 to 15.", text(screen, R.id.tvStoreAgeTitle))
        assertTrue(shown(screen, R.id.tvStoreAgeText))
        assertEquals("Change this account to 13 to 15", text(screen, R.id.btnStoreAgeChange))
        assertTrue(shown(screen, R.id.btnStoreAgeChange))
        assertTrue(shown(screen, R.id.btnStoreAgeSignOut))
        assertFalse(shown(screen, R.id.progressStoreAge))
        assertNull(nextOpened())
    }

    @Test
    fun `no answer - it can't check, the hold stays, Sign out only, and it looks again every minute`() {
        looks += listOf(StoreAgeCheck.Look.NoAnswer, StoreAgeCheck.Look.Younger(AgeGroup.UNDER_13), StoreAgeCheck.Look.Lifted)
        val screen = open()
        assertEquals("Can't check right now. Try again when you're online.", text(screen, R.id.tvStoreAgeTitle))
        assertFalse(shown(screen, R.id.btnStoreAgeChange))
        assertFalse(shown(screen, R.id.tvStoreAgeText))
        assertTrue(shown(screen, R.id.btnStoreAgeSignOut))

        idleFor(StoreAgeActivity.LOOK_EVERY_MS)
        assertEquals(2, looked)
        assertEquals("Your Google Account says you're under 13.", text(screen, R.id.tvStoreAgeTitle))
        assertEquals("Change this account to under 13", text(screen, R.id.btnStoreAgeChange))
        assertNull(nextOpened())

        idleFor(StoreAgeActivity.LOOK_EVERY_MS)
        assertEquals(3, looked)
        assertOpensFresh(MainActivity::class.java, nextOpened())
        assertTrue(screen.isFinishing)
    }

    @Test
    fun `a parent hasn't approved the latest changes - that alone, no Sign out`() {
        hold = StoreAgeMarks.Hold(me, StoreAgeMarks.Hold.Kind.CHANGE, "privacy-1.1")
        looks += StoreAgeCheck.Look.ChangeNeedsParent
        val screen = open()
        assertEquals("A parent needs to approve the latest changes in Family Link.", text(screen, R.id.tvStoreAgeTitle))
        assertFalse(shown(screen, R.id.btnStoreAgeChange))
        assertFalse(shown(screen, R.id.btnStoreAgeSignOut))
        assertFalse(shown(screen, R.id.tvStoreAgeText))
    }

    @Test
    fun `nothing holds the account - the app opens`() {
        hold = null
        val screen = open()
        assertOpensFresh(MainActivity::class.java, nextOpened())
        assertTrue(screen.isFinishing)
        assertEquals(0, looked)
    }

    @Test
    fun `the change asks the password with the confirm's words, and goes to the waiting screen`() {
        looks += StoreAgeCheck.Look.Younger(AgeGroup.FROM_13_TO_15)
        val screen = open()
        screen.findViewById<Button>(R.id.btnStoreAgeChange).performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val message = dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertEquals("an adult", "A parent will need to approve this account. You'll leave your circles, and circles you started will end.", message)

        // Nothing typed: nothing sent.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        coVerify(exactly = 0) { auth.lowerAgeGroup(any(), any()) }

        awaiting = true
        find(dialog.window!!.decorView, TextInputEditText::class.java)!!.setText("p@ss w0rd!")
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals(listOf("13_15" to "p@ss w0rd!"), typed)
        verify(exactly = 1) { check.lowered() }
        assertFalse(dialog.isShowing)
        assertOpensFresh(AwaitingParentActivity::class.java, nextOpened())
    }

    @Test
    fun `a wrong password, a check that didn't hold, or a failure keeps the confirm open with one line`() {
        looks += StoreAgeCheck.Look.Younger(AgeGroup.FROM_13_TO_15)
        minorState = "approved"
        val screen = open()
        screen.findViewById<Button>(R.id.btnStoreAgeChange).performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals("an approved 16 or 17 moving to 13 to 15", "Your parent's approval stays.",
            dialog.findViewById<TextView>(android.R.id.message)!!.text.toString())
        val input = find(dialog.window!!.decorView, TextInputEditText::class.java)!!
        val field = find(dialog.window!!.decorView, TextInputLayout::class.java)!!

        for ((outcome, line) in listOf(
            AuthRepository.Lowered.WRONG_PASSWORD to "That password isn't right.",
            AuthRepository.Lowered.PASSWORD_NOT_CHECKED to "Couldn't check your password just now.",
            AuthRepository.Lowered.FAILED to "Something went wrong. Try again.",
        )) {
            lowered = outcome
            input.setText("wrong")
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            idle()
            assertTrue(dialog.isShowing)
            assertEquals(line, field.error?.toString())
            assertEquals("the field is emptied", "", input.text.toString())
        }
        verify(exactly = 0) { check.lowered() }

        lowered = AuthRepository.Lowered.GUARDIAN_HELD
        input.setText("right")
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertFalse(dialog.isShowing)
        assertEquals("Ask the person who set up this account.", text(screen, R.id.tvStoreAgeStatus))

        // And as young already, or moved within the minor groups: the app.
        screen.findViewById<Button>(R.id.btnStoreAgeChange).performClick()
        idle()
        val again = ShadowDialog.getLatestDialog() as AlertDialog
        lowered = AuthRepository.Lowered.DONE
        find(again.window!!.decorView, TextInputEditText::class.java)!!.setText("right")
        again.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertOpensFresh(MainActivity::class.java, nextOpened())
    }

    @Test
    fun `Sign out signs out and goes to the sign-in screen`() {
        looks += StoreAgeCheck.Look.Younger(AgeGroup.FROM_16_TO_17)
        val screen = open()
        screen.findViewById<Button>(R.id.btnStoreAgeSignOut).performClick()
        idle()
        coVerify(exactly = 1) { auth.logout() }
        assertOpensFresh(AuthActivity::class.java, nextOpened())
    }
}
