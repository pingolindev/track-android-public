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
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pingolin.track.R
import com.pingolin.track.domain.repository.AuthRepository
import com.pingolin.track.domain.storeage.AgeGroup
import com.pingolin.track.domain.storeage.LowerConfirm
import com.pingolin.track.domain.storeage.StoreAgeCheck
import com.pingolin.track.ui.auth.AuthActivity
import com.pingolin.track.ui.main.MainActivity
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
 * In place of the app while a store age check holds the account. It asks the
 * store again at each open and every minute it's up, and says what that answer says:
 *  - younger than the account: "Your Google Account says you're …", with "Change this account to …" behind the
 *    password check, and Sign out;
 *  - no answer (offline, an error): "Can't check right now. Try again when you're online.", and Sign out. The hold
 *    stays: a failure never lifts it;
 *  - a parent hasn't approved the latest changes in Family Link: that alone. No Sign out: the consent is the Google
 *    account's, and another Pingolin account on this phone would meet the same screen;
 *  - nothing holds the account any more: the app.
 * Nothing of Track's runs meanwhile (SessionManager.isHeldBack). Never a link to Google's settings, and nothing about
 * how the store knows.
 */
class StoreAgeActivity : AppCompatActivity() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Deps {
        fun authRepository(): AuthRepository
        fun sessionManager(): SessionManager
        fun storeAgeCheck(): StoreAgeCheck
    }

    private lateinit var authRepository: AuthRepository
    private lateinit var sessionManager: SessionManager
    private lateinit var storeAgeCheck: StoreAgeCheck

    /** The confirm is up: no look meanwhile changes the screen under it. */
    private var confirming = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        sessionManager = deps.sessionManager()
        // Made again from recents, this start had none of MainActivity's checks: the store's first.
        if (sessionManager.storeRefusal() != null) {
            CantStartActivity.showFor(this)
            return
        }
        authRepository = deps.authRepository()
        storeAgeCheck = deps.storeAgeCheck()
        if (!sessionManager.isLoggedIn() || storeAgeCheck.hold() == null) {
            // Nothing holds this account (any more): the app's own start decides.
            openFresh(MainActivity::class.java)
            return
        }
        setContentView(R.layout.activity_store_age)
        // In code, not in the layout: the attribute is ignored before Android 9.
        androidx.core.view.ViewCompat.setAccessibilityHeading(findViewById(R.id.tvStoreAgeTitle), true)
        val signOut = findViewById<Button>(R.id.btnStoreAgeSignOut)
        signOut.setOnClickListener {
            signOut.isEnabled = false
            findViewById<Button>(R.id.btnStoreAgeChange).isEnabled = false
            lifecycleScope.launch {
                // Finished even if this screen goes meanwhile (a turn of the phone).
                withContext(NonCancellable) { authRepository.logout() }
                openFresh(AuthActivity::class.java)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (!confirming && !show(storeAgeCheck.lookAgain(this@StoreAgeActivity))) return@repeatOnLifecycle
                    delay(LOOK_EVERY_MS)
                }
            }
        }
    }

    /** Shows what [look] found. False once the app opens in its place. */
    private fun show(look: StoreAgeCheck.Look): Boolean {
        if (look == StoreAgeCheck.Look.Lifted) {
            openFresh(MainActivity::class.java)
            return false
        }
        val title = findViewById<TextView>(R.id.tvStoreAgeTitle)
        val text = findViewById<TextView>(R.id.tvStoreAgeText)
        val change = findViewById<Button>(R.id.btnStoreAgeChange)
        val signOut = findViewById<Button>(R.id.btnStoreAgeSignOut)
        findViewById<View>(R.id.progressStoreAge).visibility = View.GONE
        title.visibility = View.VISIBLE
        when (look) {
            is StoreAgeCheck.Look.Younger -> {
                title.setText(titleFor(look.group))
                text.visibility = View.VISIBLE
                change.visibility = View.VISIBLE
                change.setText(changeFor(look.group))
                change.setOnClickListener { confirm(look.group) }
                signOut.visibility = View.VISIBLE
            }
            StoreAgeCheck.Look.NoAnswer -> {
                title.setText(R.string.store_age_cant_check)
                text.visibility = View.GONE
                change.visibility = View.GONE
                signOut.visibility = View.VISIBLE
            }
            else -> {
                title.setText(R.string.store_age_change_needs_parent)
                text.visibility = View.GONE
                change.visibility = View.GONE
                signOut.visibility = View.GONE
            }
        }
        return true
    }

    /** The confirm, with the same password check as account deletion. */
    private fun confirm(target: AgeGroup) {
        val status = findViewById<TextView>(R.id.tvStoreAgeStatus)
        status.text = null
        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        }
        val field = TextInputLayout(this).apply {
            hint = getString(R.string.password_in_place_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(input)
            // To accessibility services as dots, as the screen shows it.
            com.pingolin.track.util.SecretFields.keepHidden(this)
            val side = resources.getDimensionPixelSize(R.dimen.password_in_place_padding)
            setPadding(side, 0, side, 0)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(confirmText(LowerConfirm.of(sessionManager.getMinorState(), target)))
            .setView(field)
            // Set below, so a wrong password keeps the dialog open.
            .setPositiveButton(R.string.store_age_confirm_change, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { submit(dialog, field, input, target, status) }
        }
        dialog.setOnDismissListener { confirming = false }
        confirming = true
        dialog.show()
    }

    private fun submit(dialog: AlertDialog, field: TextInputLayout, input: TextInputEditText, target: AgeGroup, status: TextView) {
        val typed = input.text ?: return
        if (typed.isEmpty()) return
        val password = CharArray(typed.length).also { typed.getChars(0, typed.length, it, 0) }
        typed.clear()
        field.error = null
        setBusy(dialog, input, busy = true)
        lifecycleScope.launch {
            val outcome = authRepository.lowerAgeGroup(target.wire, password)
            if (outcome == AuthRepository.Lowered.DONE) {
                storeAgeCheck.lowered()
                dialog.dismiss()
                // Waiting for a parent now, or not: the waiting screen or the app.
                if (sessionManager.isAwaitingParent()) openFresh(AwaitingParentActivity::class.java) else openFresh(MainActivity::class.java)
                return@launch
            }
            if (!dialog.isShowing) return@launch
            setBusy(dialog, input, busy = false)
            when (outcome) {
                AuthRepository.Lowered.WRONG_PASSWORD -> field.error = getString(R.string.password_in_place_wrong)
                AuthRepository.Lowered.PASSWORD_NOT_CHECKED -> field.error = getString(R.string.password_in_place_failed)
                AuthRepository.Lowered.GUARDIAN_HELD -> {
                    dialog.dismiss()
                    status.setText(R.string.store_age_guardian_held)
                }
                else -> field.error = getString(R.string.went_wrong_try_again)
            }
        }
    }

    private fun setBusy(dialog: AlertDialog, input: TextInputEditText, busy: Boolean) {
        input.isEnabled = !busy
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = !busy
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.isEnabled = !busy
    }

    /** [target] in a fresh task, with this screen and anything under it gone. */
    private fun openFresh(target: Class<out Activity>) {
        applicationContext.startActivity(
            Intent(applicationContext, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    companion object {
        /** How often the screen asks the store again while it is on screen. */
        internal const val LOOK_EVERY_MS = 60_000L

        @StringRes
        internal fun titleFor(group: AgeGroup): Int = when (group) {
            AgeGroup.UNDER_13 -> R.string.store_age_title_under_13
            AgeGroup.FROM_13_TO_15 -> R.string.store_age_title_13_15
            else -> R.string.store_age_title_16_17
        }

        @StringRes
        internal fun changeFor(group: AgeGroup): Int = when (group) {
            AgeGroup.UNDER_13 -> R.string.store_age_change_under_13
            AgeGroup.FROM_13_TO_15 -> R.string.store_age_change_13_15
            else -> R.string.store_age_change_16_17
        }

        @StringRes
        internal fun confirmText(confirm: LowerConfirm): Int = when (confirm) {
            LowerConfirm.PARENT_AND_LEAVE -> R.string.store_age_confirm_leave
            LowerConfirm.PARENT -> R.string.store_age_confirm_parent
            LowerConfirm.APPROVAL_STAYS -> R.string.store_age_confirm_stays
        }

        /**
         * Shows this in place of [activity], which finishes before its start goes any further: the task's only
         * screen, as [AwaitingParentActivity.show] does.
         */
        fun show(activity: Activity) {
            activity.startActivity(
                Intent(activity, StoreAgeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            activity.finish()
        }
    }
}
