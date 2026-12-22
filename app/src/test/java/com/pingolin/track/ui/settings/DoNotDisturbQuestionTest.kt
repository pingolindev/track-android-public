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

package com.pingolin.track.ui.settings

import android.app.NotificationManager
import android.content.Context
import android.content.DialogInterface
import android.os.Looper
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pingolin.track.domain.sounds.NotificationChannelSetup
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
import java.io.File

/**
 * The one question about Do Not Disturb:
 * asked once, only where it helps, marked when answered, and never stacked on another startup
 * question.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DoNotDisturbQuestionTest {

    private lateinit var activity: AppCompatActivity
    private lateinit var manager: NotificationManager

    @Before
    fun setUp() {
        ShadowDialog.reset()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
            .also { it.setTheme(com.pingolin.track.R.style.Theme_Track) }
        activity.getSharedPreferences("notification_sounds_device", Context.MODE_PRIVATE).edit().clear().commit()
        manager = activity.getSystemService(NotificationManager::class.java)
        NotificationChannelSetup.ensure(activity)
        // Without access Android drops the app's own request to ring through Do Not Disturb; Robolectric keeps it.
        manager.getNotificationChannel(com.pingolin.track.domain.sounds.CircleNotifications.channelId(activity)).setBypassDnd(false)
    }

    private fun shown(): AlertDialog? = ShadowDialog.getLatestDialog() as? AlertDialog

    private fun press(which: Int) {
        shown()!!.getButton(which).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `asked where it can help, and not once access is given or notifications are off`() {
        assertTrue(DoNotDisturbQuestion.mayAsk(activity))
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(DoNotDisturbQuestion.mayAsk(activity))
        shadowOf(manager).setNotificationsEnabled(true)
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        assertFalse(DoNotDisturbQuestion.mayAsk(activity))
    }

    @Test
    fun `Continue marks it asked and opens Android's Do Not Disturb access list`() {
        DoNotDisturbQuestion.show(activity)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Ring in Do Not Disturb?", shown()!!.findViewById<android.widget.TextView>(androidx.appcompat.R.id.alertTitle)?.text.toString())
        press(DialogInterface.BUTTON_POSITIVE)
        assertTrue(DoNotDisturbQuestion.asked(activity))
        assertFalse(DoNotDisturbQuestion.mayAsk(activity))
        assertEquals(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, shadowOf(activity).nextStartedActivity.action)
    }

    @Test
    fun `Not now marks it asked and opens nothing`() {
        DoNotDisturbQuestion.show(activity)
        shadowOf(Looper.getMainLooper()).idle()
        press(DialogInterface.BUTTON_NEGATIVE)
        assertTrue(DoNotDisturbQuestion.asked(activity))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun `at start, only for someone in a circle with another person, and only once`() {
        DoNotDisturbQuestion.askOnceAtStart(activity, activity.lifecycleScope) { false }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("alone in every circle: not asked", shown())
        DoNotDisturbQuestion.askOnceAtStart(activity, activity.lifecycleScope) { true }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shown()!!.isShowing)
        press(DialogInterface.BUTTON_NEGATIVE)
        ShadowDialog.reset()
        DoNotDisturbQuestion.askOnceAtStart(activity, activity.lifecycleScope) { true }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("asked once", shown())
    }

    @Test
    fun `it comes last in the startup chain, and waits for a launch with no other question`() {
        val main = File("src/main/java/com/pingolin/track/ui/main/MainActivity.kt").readText()
        val chain = main.substring(main.indexOf("    private fun continueStartupChecks() {"), main.indexOf("    private fun checkBatteryOptimization() {"))
        assertTrue(chain.indexOf("checkPushDeliveryAvailable()") < chain.indexOf("DoNotDisturbQuestion.askOnceAtStart("))
        assertTrue(chain.contains("if (!startupQuestionAsked && sessionManager.isLoggedIn()) {"))
        assertTrue(main.contains("    private fun askForNotificationsAtStart() {\n        startupQuestionAsked = true\n"))
        assertTrue(main.contains("        startupQuestionAsked = true\n        MaterialAlertDialogBuilder(this)\n            .setTitle(R.string.background_exemption_title)"))
        assertTrue(main.contains("        startupQuestionAsked = true\n        showPushNeeded()"))
        // Back from Android's list, a grant reaches the alarm's channel.
        assertTrue(main.contains("com.pingolin.track.domain.sounds.CircleNotifications.afterAccessChange(this)"))
    }
}
