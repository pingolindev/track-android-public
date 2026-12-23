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

package com.pingolin.track.domain.vermont

import android.app.NotificationManager
import android.content.Context
import com.pingolin.track.domain.placealerts.PlaceAlertEvaluator
import com.pingolin.track.domain.sos.SosDispatcher
import com.pingolin.track.domain.sos.SosRaiseOutside
import com.pingolin.track.testutil.BACKGROUND_WAIT_MS
import com.pingolin.track.util.AlertHandler
import com.pingolin.track.util.AndroidMembershipQuestionNotifier
import com.pingolin.track.util.NotSharingNotice
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.TrackingHealthNotifier
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * Every notification this app posts itself asks the gate first, under the kind the servers give its type,
 * and a held one posts nothing. Not held, it posts as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MinorPushGateTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val shade = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun hold(held: Boolean) {
        MinorPushGate.forTests = { kind -> asked += kind; held }
    }

    @After
    fun reset() {
        MinorPushGate.forTests = null
    }

    private val session = mockk<SessionManager>(relaxed = true).also {
        every { it.getNotificationDetailLevel() } returns SessionManager.NOTIF_DETAIL_FULL
        every { it.isLoggedIn() } returns true
    }

    private val evaluator = mockk<PlaceAlertEvaluator>(relaxed = true).also {
        coEvery { it.watchedCircleIds() } returns emptyList()
        every { it.lastLocalSurfacedAt() } returns 0L
        coEvery { it.planServerPush(any(), any(), any(), any(), any()) } returns PlaceAlertEvaluator.ServerPushOutcome.POST
        coEvery { it.pushPaired(any()) } returns false
        coEvery { it.resolveServerPushCopy(any(), any(), any()) } returns null
    }

    private fun handler() = AlertHandler(
        context,
        mockk(relaxed = true),
        mockk(relaxed = true),
        session,
        mockk(relaxed = true),
        dagger.Lazy { evaluator },
        dagger.Lazy { mockk(relaxed = true) },
        com.pingolin.track.util.ContextWords(context),
    ).also {
        it.enqueueMemberJoined = { _, _, _, _ -> }
        // One wake attempt, not the ~58 s of retries, so a place alert's background work ends with its post.
        it.placeWakeBackoffMs = longArrayOf(0L)
    }

    private val data = mapOf(
        "circle_id" to "c0ffee00-0000-4000-8000-0000000000c1",
        "user_id" to "bbbbbbbb-0000-4000-8000-000000000002",
        "user_name" to "Sam",
        "actor_name" to "Sam",
        "circle_name" to "Family",
        "place_name" to "Home",
        "place_id" to "dddddddd-0000-4000-8000-000000000004",
        "sos_id" to "eeeeeeee-0000-4000-8000-000000000005",
        "title" to "Title",
        "body" to "Body",
        "message" to "Message",
        AlertHandler.KEY_MEMBER_JOINED_SHOWN to "1",
    )

    /**
     * What the gate was asked for [type], once the work the handler started in the background is done: the paths
     * that post from the background have asked by then, and nothing of this type's is left to ask during the next
     * one's (under load a place alert's late ask once landed in the check-in's list).
     */
    private fun kindsAskedFor(type: String): List<String> {
        asked.clear()
        val handler = handler()
        handler.handleAlert(type, data + ("alert_id" to "row-$type"))
        val until = System.currentTimeMillis() + BACKGROUND_WAIT_MS
        do {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (!handler.backgroundBusy()) break
            Thread.sleep(10)
        } while (System.currentTimeMillis() < until)
        assertFalse("$type: still working after $BACKGROUND_WAIT_MS ms", handler.backgroundBusy())
        return asked.toList()
    }

    @Test
    fun `each alert type asks under the servers' kind for it, and a held one posts nothing`() {
        hold(true)
        val types = listOf(
            AlertHandler.TYPE_SOS_ALERT, AlertHandler.TYPE_SOS_ACKNOWLEDGED, AlertHandler.TYPE_SOS_RESOLVED,
            AlertHandler.TYPE_PLACE_ARRIVAL, AlertHandler.TYPE_PLACE_DEPARTURE, AlertHandler.TYPE_PLACE_ALERT_ENTER,
            AlertHandler.TYPE_PLACE_ALERT_EXIT, AlertHandler.TYPE_CHECK_IN, AlertHandler.TYPE_CIRCLE_INVITE,
            AlertHandler.TYPE_MEMBER_JOINED, AlertHandler.TYPE_LOW_BATTERY, AlertHandler.TYPE_OFFLINE,
            AlertHandler.TYPE_INACTIVITY, AlertHandler.TYPE_BACK_ONLINE, AlertHandler.TYPE_MISSED_CHECK_IN,
            AlertHandler.TYPE_DESTINATION_SHARED, AlertHandler.TYPE_DESTINATION_ARRIVAL,
            AlertHandler.TYPE_CIRCLE_OWNERSHIP_CLAIM, AlertHandler.TYPE_CIRCLE_OWNERSHIP_TRANSFERRED,
            AlertHandler.TYPE_CIRCLE_OWNERSHIP_REFUSED, AlertHandler.TYPE_PRIVACY_RESUMED, AlertHandler.TYPE_PLACE_MOVED,
        )
        val reached = types.associateWith { kindsAskedFor(it) }.filterValues { it.isNotEmpty() }
        val wrong = reached.filter { (type, kinds) -> kinds.any { it != MinorPushKinds.of(type) } }
        assertEquals("asked under another kind", emptyMap<String, List<String>>(), wrong)
        // Every type reaches the gate with these data, the place alerts from the background too: the wait ends when
        // the handler's background work is done, so a late one can't go missing.
        assertEquals("never asked", emptyList<String>(), types.filter { it !in reached })
        assertTrue("posted while held: ${shade.allNotifications.size}", shade.allNotifications.isEmpty())
    }

    @Test
    fun `not held, an alert posts as before`() {
        hold(false)
        assertEquals(listOf(MinorPushKinds.CHECK_IN), kindsAskedFor(AlertHandler.TYPE_CHECK_IN))
        // The alert, and its group's summary.
        assertTrue(shade.allNotifications.isNotEmpty())
    }

    @Test
    fun `this app's own notices ask too`() {
        hold(true)
        NotSharingNotice.show(context)
        TrackingHealthNotifier.show(context)
        TrackingHealthNotifier.showSignedOut(context)
        AndroidMembershipQuestionNotifier(context, session).memberReset(
            "c0ffee00-0000-4000-8000-0000000000c1", "bbbbbbbb-0000-4000-8000-000000000002", "Sam",
        )
        val sos = SosRaiseOutside(context)
        sos.notice(SosDispatcher.NotSent("c0ffee00-0000-4000-8000-0000000000c1", SosDispatcher.NotSent.Why.WAITING, 0L))
        assertEquals(
            listOf(MinorPushKinds.OTHER, MinorPushKinds.OTHER, MinorPushKinds.OTHER, MinorPushKinds.OTHER, MinorPushKinds.SOS),
            asked.toList(),
        )
        assertTrue(shade.allNotifications.isEmpty())

        hold(false)
        NotSharingNotice.show(context)
        assertEquals(1, shade.allNotifications.size)
    }
}
