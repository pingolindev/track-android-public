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

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.TrackApplication
import com.pingolin.track.domain.placealerts.PlaceAlertEvaluator
import com.pingolin.track.domain.repository.LocationRepository
import com.pingolin.track.domain.sounds.NotificationChannelSetup
import com.pingolin.track.domain.sounds.SecurePrefsSoundSettingsStore
import com.pingolin.track.domain.sounds.SoundChannels
import com.pingolin.track.domain.sounds.SoundRule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Where AlertHandler posts each kind once a sound is picked: the person's choice,
 * then the circle's, then the kind's; "Notify my circle" on its own channel whatever is picked; nothing when the
 * person turned the kind's channel off; the kind's channel when they turned the sound's off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AlertHandlerSoundsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val evaluator = mockk<PlaceAlertEvaluator>(relaxed = true)
    private val locationRepository = mockk<LocationRepository>(relaxed = true)
    private val me = "11111111-1111-4111-8111-111111111111"
    private val mum = "22222222-2222-4222-8222-222222222222"
    private val dad = "33333333-3333-4333-8333-333333333333"
    private val family = "44444444-4444-4444-8444-444444444444"
    private lateinit var handler: AlertHandler
    private lateinit var store: SecurePrefsSoundSettingsStore

    @Before
    fun setUp() {
        NotificationChannelSetup.ensure(context)
        every { sessionManager.getUserId() } returns me
        every { sessionManager.getNotificationDetailLevel() } returns SessionManager.NOTIF_DETAIL_FULL
        coEvery { evaluator.resolveServerPushCopy(any(), any(), any()) } returns null
        coEvery { evaluator.planServerPush(any(), any(), any(), any(), any()) } returns PlaceAlertEvaluator.ServerPushOutcome.POST
        coEvery { evaluator.pushPaired(any()) } returns false
        coEvery { evaluator.watchedCircleIds() } returns listOf(family)
        every { evaluator.lastLocalSurfacedAt() } returns 0L
        coEvery { locationRepository.refreshLatestLocations(any()) } returns Result.failure(RuntimeException("offline"))
        context.getSharedPreferences("sounds-test", Context.MODE_PRIVATE).edit().clear().commit()
        store = SecurePrefsSoundSettingsStore(context, { me }) { it.getSharedPreferences("sounds-test", Context.MODE_PRIVATE) }
        handler = AlertHandler(
            context,
            mockk(relaxed = true),
            locationRepository,
            sessionManager,
            mockk(relaxed = true),
            dagger.Lazy { evaluator },
            dagger.Lazy { mockk(relaxed = true) },
            ContextWords(context),
        ).also {
            it.placeWakeBackoffMs = longArrayOf(0L)
            it.soundSettings = store
        }
    }

    /**
     * What was posted under [alertId] once [what] holds of it, waiting for a post made off the main thread. Each test
     * reads only its own ids: a post another test started can land late on a busy machine.
     */
    private fun posted(alertId: String, what: (Notification) -> Boolean = { true }): Notification? {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(notificationManager).getNotification(stableId(alertId))?.takeIf(what)?.let { return it }
            Thread.sleep(20)
        }
        return null
    }

    private fun stableId(dedupeKey: String): Int =
        AlertHandler::class.java.getDeclaredMethod("stableNotificationId", String::class.java)
            .apply { isAccessible = true }.invoke(handler, dedupeKey) as Int

    private fun checkIn(alertId: String, person: String) = handler.handleAlert(
        AlertHandler.TYPE_CHECK_IN,
        mapOf("alert_id" to alertId, "circle_id" to family, AlertHandler.KEY_SOUND_PERSON to person, "user_name" to "Someone"),
    )

    @Test
    fun `a person's sound beats the circle's, which beats the kind's`() {
        store.setType(SoundRule.CHECK_IN, "chime")
        store.setCircle(family, "drop")
        store.setPerson(mum, "bell")
        checkIn("ci-mum", mum)
        checkIn("ci-dad", dad)
        assertEquals(SoundChannels.presetId("bell"), posted("ci-mum")!!.channelId)
        assertEquals(SoundChannels.presetId("drop"), posted("ci-dad")!!.channelId)
    }

    @Test
    fun `Default posts on the kind's own channel, and Silent there without a sound`() {
        checkIn("ci-dad", dad)
        assertEquals(SoundChannels.CHECK_INS, posted("ci-dad")!!.channelId)
        assertNotEquals(Notification.GROUP_ALERT_SUMMARY, posted("ci-dad")!!.groupAlertBehavior)
        store.setPerson(mum, SoundRule.SILENT)
        checkIn("ci-silent", mum)
        val quiet = posted("ci-silent")!!
        assertEquals(SoundChannels.CHECK_INS, quiet.channelId)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, quiet.groupAlertBehavior)
    }

    @Test
    fun `nothing is posted when the person turned the kind's channel off, whatever was picked`() {
        store.setPerson(mum, "bell")
        notificationManager.getNotificationChannel(SoundChannels.CHECK_INS).importance = NotificationManager.IMPORTANCE_NONE
        // A check-in is posted on the caller's thread (handleCheckIn), so by now it has been posted or refused.
        checkIn("ci-channel-off", mum)
        assertNull(shadowOf(notificationManager).getNotification(stableId("ci-channel-off")))
    }

    @Test
    fun `a sound's channel turned off sends the post to the kind's channel`() {
        store.setPerson(mum, "bell")
        SoundChannels.ensurePreset(context, "bell")
        notificationManager.getNotificationChannel("sound_bell").importance = NotificationManager.IMPORTANCE_NONE
        checkIn("ci-mum", mum)
        assertEquals(SoundChannels.CHECK_INS, posted("ci-mum")!!.channelId)
    }

    @Test
    fun `Notify my circle stays on its own channel whatever is picked`() {
        store.setPerson(mum, SoundRule.SILENT)
        store.setCircle(family, SoundRule.SILENT)
        handler.ringSos("66666666-6666-4666-8666-666666666666", "Mum", "Family")
        // Posted under the SOS's own key (AlertHandler.sosNotificationKey).
        val alarm = posted("sos:66666666-6666-4666-8666-666666666666")!!
        assertEquals(SoundChannels.CIRCLE_CHANNEL_ID, alarm.channelId)
        assertNotEquals(Notification.GROUP_ALERT_SUMMARY, alarm.groupAlertBehavior)
    }

    @Test
    fun `a safety alert takes the watched member's sound`() {
        store.setPerson(dad, "knock")
        handler.handleAlert(
            AlertHandler.TYPE_LOW_BATTERY,
            mapOf("alert_id" to "battery-1", "circle_id" to family, AlertHandler.KEY_SOUND_PERSON to dad, "user_name" to "Dad", "battery_level" to "9"),
        )
        assertEquals(SoundChannels.presetId("knock"), posted("battery-1")!!.channelId)
    }

    @Test
    fun `a server's place push and the copy named here take the same sound`() {
        store.setPerson(mum, "rise")
        handler.handleAlert(
            AlertHandler.TYPE_PLACE_ALERT,
            mapOf("alert_id" to "place-1", "circle_id" to family, "place_id" to "p-1", "target_user_id" to mum, "title" to "Member arrived at a place"),
        )
        assertEquals(SoundChannels.presetId("rise"), posted("place-1")!!.channelId)
        handler.handleAlert(
            AlertHandler.TYPE_PLACE_ARRIVAL,
            mapOf(
                "alert_id" to "place-1", "circle_id" to family, AlertHandler.KEY_SOUND_PERSON to mum, "user_name" to "Mum",
                "place_name" to "Home", "local_evaluated" to "true", AlertHandler.KEY_REPLACES_SHOWN to "true",
            ),
        )
        val copy = posted("place-1") { it.extras.getBoolean(AlertHandler.EXTRA_LOCAL_EVALUATED) }!!
        assertEquals(SoundChannels.presetId("rise"), copy.channelId)
        assertEquals("named in place, without sounding again", Notification.FLAG_ONLY_ALERT_ONCE, copy.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    @Test
    fun `a moved place is told as a place alert, and names no place at the smaller detail levels`() {
        store.setType(SoundRule.PLACE_ALERT, "chime")
        fun moved(id: String): Notification {
            handler.handleAlert(AlertHandler.TYPE_PLACE_MOVED, mapOf("alert_id" to id, "circle_id" to family, "place_name" to "Home"))
            return posted(id)!!
        }
        val full = moved("moved-1")
        assertEquals(SoundChannels.presetId("chime"), full.channelId)
        assertEquals("Place moved", full.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Home was moved. Your alert follows it.", full.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        for (level in listOf(SessionManager.NOTIF_DETAIL_NAMES, SessionManager.NOTIF_DETAIL_GENERIC)) {
            every { sessionManager.getNotificationDetailLevel() } returns level
            val less = moved("moved-$level")
            assertEquals("Place moved", less.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertTrue(level, !less.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Home"))
        }
        // With no name there is nothing to say.
        handler.handleAlert(AlertHandler.TYPE_PLACE_MOVED, mapOf("alert_id" to "moved-blank"))
        assertNull(shadowOf(notificationManager).getNotification(stableId("moved-blank")))
    }

    @Test
    fun `whom an alert is about is never the server's to say`() {
        assertTrue(AlertHandler.KEY_SOUND_PERSON !in com.pingolin.track.service.NotificationTickleFetcher.SERVER_METADATA_KEYS)
        val row = com.pingolin.track.service.NotificationTickleFetcher.alertDataFor(
            com.google.gson.Gson().fromJson(
                """{"id":"r-1","notification_type":"check_in","title":"t","circle_id":"$family","metadata":{"sound_person":"$mum"}}""",
                com.pingolin.track.data.remote.dto.NotificationResponse::class.java,
            ),
        )
        assertTrue(AlertHandler.KEY_SOUND_PERSON !in row)
    }

    @Test
    fun `a type with no kind posts as it always did`() {
        store.setCircle(family, SoundRule.SILENT)
        handler.handleAlert(AlertHandler.TYPE_PRIVACY_RESUMED, mapOf("alert_id" to "pr-1", "circle_id" to family))
        assertEquals(TrackApplication.ALERTS_CHANNEL_ID, posted("pr-1")!!.channelId)
    }
}
