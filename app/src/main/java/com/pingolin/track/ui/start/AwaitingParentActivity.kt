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

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.textfield.TextInputEditText
import com.pingolin.track.BuildConfig
import com.pingolin.track.R
import com.pingolin.track.domain.repository.AuthRepository
import com.pingolin.track.ui.auth.AuthActivity
import com.pingolin.track.ui.main.MainActivity
import com.pingolin.track.util.ParentApproval
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.storeRefusal
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In place of the app for a child's account no parent has approved yet: ask a parent by email, type the code
 * a parent handed over, read what happens to your location, or
 * sign out. Nothing of Track's runs meanwhile (SessionManager.isHeldBack). An approval made anywhere (this code on
 * the account site, say) is seen within [LOOK_EVERY_MS] while this shows.
 */
class AwaitingParentActivity : AppCompatActivity() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Deps {
        fun authRepository(): AuthRepository
        fun sessionManager(): SessionManager
        fun storeAgeCheck(): com.pingolin.track.domain.storeage.StoreAgeCheck
    }

    /** The store's age range, asked here too when a trigger is due: a child's sign-in lands here. */
    private var storeAgeCheck: com.pingolin.track.domain.storeage.StoreAgeCheck? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        val sessionManager = deps.sessionManager()
        // Made again from recents, this start had none of MainActivity's checks: the store's first.
        if (sessionManager.storeRefusal() != null) {
            CantStartActivity.showFor(this)
            return
        }
        val authRepository = deps.authRepository()
        storeAgeCheck = deps.storeAgeCheck()
        setContentView(R.layout.activity_awaiting_parent)
        // In code, not in the layout: the attribute is ignored before Android 9.
        androidx.core.view.ViewCompat.setAccessibilityHeading(findViewById(R.id.tvAwaitingParentTitle), true)
        findViewById<TextView>(R.id.tvAwaitingParentAccount).text =
            getString(R.string.under_review_signed_in_as, sessionManager.getEmail().orEmpty())
        val status = findViewById<TextView>(R.id.tvAwaitingParentStatus)

        val email = findViewById<TextInputEditText>(R.id.etParentEmail)
        val ask = findViewById<Button>(R.id.btnAskParent)
        ask.setOnClickListener {
            val address = email.text?.toString()?.trim().orEmpty()
            if (address.isEmpty()) {
                email.requestFocus()
                return@setOnClickListener
            }
            ask.isEnabled = false
            lifecycleScope.launch {
                val sent = authRepository.askParent(address)
                ask.isEnabled = true
                status.setText(if (sent) R.string.parent_sent else R.string.parent_try_again)
            }
        }

        val code = findViewById<TextInputEditText>(R.id.etParentCode)
        val redeem = findViewById<Button>(R.id.btnHaveCode)
        redeem.setOnClickListener {
            val typed = ParentApproval.normalizeCode(code.text?.toString().orEmpty())
            if (typed == null) {
                status.setText(R.string.parent_code_invalid)
                return@setOnClickListener
            }
            redeem.isEnabled = false
            lifecycleScope.launch {
                when (authRepository.redeemParentCode(typed)) {
                    AuthRepository.Redeemed.APPROVED -> openFresh(MainActivity::class.java)
                    AuthRepository.Redeemed.INVALID -> {
                        redeem.isEnabled = true
                        status.setText(R.string.parent_code_invalid)
                    }
                    AuthRepository.Redeemed.FAILED -> {
                        redeem.isEnabled = true
                        status.setText(R.string.parent_try_again)
                    }
                }
            }
        }

        val about = findViewById<Button>(R.id.btnWhatHappens)
        val aboutUrl = ParentApproval.aboutUrl(BuildConfig.ACCOUNT_BASE_URL, sessionManager.getMinorAgeGroup())
        if (aboutUrl == null) {
            about.visibility = View.GONE
        } else {
            about.setOnClickListener { openPage(aboutUrl) }
        }

        val looking = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                when (waitForParent(authRepository::lookAtParent, sessionManager::isLoggedIn)) {
                    Ended.APPROVED -> openFresh(MainActivity::class.java)
                    Ended.SIGNED_OUT -> openFresh(AuthActivity::class.java)
                }
            }
        }
        val signOut = findViewById<Button>(R.id.btnAwaitingParentSignOut)
        signOut.setOnClickListener {
            signOut.isEnabled = false
            looking.cancel()
            lifecycleScope.launch {
                // Finished even if this screen goes meanwhile (a turn of the phone).
                withContext(NonCancellable) { authRepository.logout() }
                openFresh(AuthActivity::class.java)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val check = storeAgeCheck ?: return
        lifecycleScope.launch {
            // A store age younger than the account's: that screen in place of this one.
            if (check.runDue(this@AwaitingParentActivity) != null) StoreAgeActivity.show(this@AwaitingParentActivity)
        }
    }

    private fun openPage(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.recovery_no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    /** [target] in a fresh task, with this screen and anything under it gone. */
    private fun openFresh(target: Class<out Activity>) {
        applicationContext.startActivity(
            Intent(applicationContext, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    internal enum class Ended { APPROVED, SIGNED_OUT }

    companion object {
        /** How often the screen looks again while it is on screen. */
        internal const val LOOK_EVERY_MS = 60_000L

        /**
         * Looks at once and then every [LOOK_EVERY_MS] until a parent has approved the account (or it is an
         * adult's after all), or it is signed out (a session ended elsewhere, as a parent's withdrawal ends
         * them all). A look that couldn't be made opens nothing.
         */
        internal suspend fun waitForParent(look: suspend () -> AuthRepository.ParentLook, signedIn: () -> Boolean): Ended {
            while (true) {
                val seen = look()
                if (!signedIn()) return Ended.SIGNED_OUT
                if (seen == AuthRepository.ParentLook.CLEAR) return Ended.APPROVED
                delay(LOOK_EVERY_MS)
            }
        }

        /**
         * Shows this in place of [activity], which finishes before its start goes any further: the task's
         * only screen, as [UnderReviewActivity.show] does.
         */
        fun show(activity: Activity) {
            activity.startActivity(
                Intent(activity, AwaitingParentActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            activity.finish()
        }
    }
}
