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

import com.pingolin.track.util.TrackSuspension
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** The report's request, the categories that show the support line, and the suspension's reading of Track's answers. */
class ReportsTest {

    private val member = ReportSubject(ReportSubject.Kind.MEMBER, "circle", "them", "ignored", copyText = "Sam")

    @After
    fun tearDown() = TrackSuspension.clear()

    @Test
    fun `each kind sends only what it takes`() {
        val m = Reports.request(member, ReportCategory.BULLYING, "", sendCopy = true)
        assertEquals("member", m.kind)
        assertEquals("circle", m.circleId)
        assertEquals("them", m.reportedUserId)
        assertNull("a member names no subject", m.subjectId)

        val invitation = ReportSubject(ReportSubject.Kind.INVITATION, "circle", "inviter", "invite", copyText = "Ada")
        val i = Reports.request(invitation, ReportCategory.STRANGER, "", sendCopy = true)
        assertNull("the server takes the invitation's circle", i.circleId)
        assertNull("and its sender", i.reportedUserId)
        assertEquals("invite", i.subjectId)

        val place = ReportSubject(ReportSubject.Kind.PLACE, "circle", "maker", "place", copyText = "School")
        assertNull("a place's maker is the server's to find", Reports.request(place, ReportCategory.OTHER, "", true).reportedUserId)

        val checkIn = ReportSubject(ReportSubject.Kind.CHECK_IN, "circle", "author", "check", copyText = "hi")
        val c = Reports.request(checkIn, ReportCategory.THREAT, "", true)
        assertEquals("author", c.reportedUserId)
        assertEquals("check", c.subjectId)
    }

    @Test
    fun `a copy goes only while the switch is on`() {
        val off = Reports.request(member, ReportCategory.HATE, "  ", sendCopy = false)
        assertFalse(off.includeContent)
        assertNull(off.contentText)
        assertNull("blank words are no words", off.details)

        val on = Reports.request(member, ReportCategory.HATE, " They said this ", sendCopy = true)
        assertTrue(on.includeContent)
        assertEquals("Sam", on.contentText)
        assertEquals("They said this", on.details)

        val nothing = member.copy(copyText = null)
        assertFalse("nothing to copy is no copy", Reports.request(nothing, ReportCategory.HATE, "", true).includeContent)
    }

    @Test
    fun `a photo goes as base64 and only on a photo report`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)
        val avatar = ReportSubject(ReportSubject.Kind.AVATAR, "circle", "them", "avatar", copyText = "Sam", copyImage = jpeg)
        assertEquals(Base64.getEncoder().encodeToString(jpeg), Reports.request(avatar, ReportCategory.SEXUAL, "", true).contentImage)
        assertNull(Reports.request(avatar, ReportCategory.SEXUAL, "", false).contentImage)
        val tooBig = avatar.copy(copyImage = ByteArray(Reports.MAX_IMAGE + 1))
        assertNull(Reports.request(tooBig, ReportCategory.SEXUAL, "", true).contentImage)
        val notAPhotoReport = member.copy(copyImage = jpeg)
        assertNull(Reports.request(notAPhotoReport, ReportCategory.SEXUAL, "", true).contentImage)
    }

    @Test
    fun `the words are cut to what the server takes`() {
        val long = Reports.request(member.copy(copyText = "x".repeat(3000)), ReportCategory.OTHER, "y".repeat(1500), true)
        assertEquals(Reports.MAX_DETAILS, long.details!!.length)
        assertEquals(Reports.MAX_COPY_TEXT, long.contentText!!.length)
    }

    @Test
    fun `the support line shows for bullying, self-harm and eating disorders, for everyone`() {
        assertEquals(
            setOf(ReportCategory.BULLYING, ReportCategory.SELF_HARM, ReportCategory.EATING_DISORDER),
            ReportCategory.entries.filter { it.showsSupport }.toSet(),
        )
        assertEquals(
            listOf("bullying", "threat", "sexual", "hate", "self_harm", "eating_disorder", "stranger", "other"),
            ReportCategory.entries.map { it.wire },
        )
    }

    /** Childline's number and site as plain text, and the reference with the time to decide. */
    @Test
    fun `the support line and the confirmation say what the procedure promises`() {
        val res = listOf("app/src/main/res/values/strings.xml", "src/main/res/values/strings.xml").map(::File).first { it.exists() }
        val strings = res.readText()
        assertTrue(strings.contains("""<string name="report_support_line">Talk to someone you trust. In the UK, call Childline free on 0800 1111 or visit childline.org.uk.</string>"""))
        assertTrue(strings.contains("""<string name="report_sent">Sent. Your reference is %1${'$'}s. We aim to decide within 5 working days.</string>"""))
        // The same words as iOS and the policy.
        assertTrue(strings.contains("""<string name="report_photo">Report profile picture</string>"""))
    }

    @Test
    fun `a 403 track_suspended suspends and Track answering again lifts it`() {
        TrackSuspension.seen("/api/v1/circles", 403, """{"success":false,"error":"x","error_code":"track_suspended"}""")
        assertTrue(TrackSuspension.suspended.value)
        // The two reads a suspended account still gets say nothing.
        TrackSuspension.seen("/api/v1/notifications", 200, null)
        TrackSuspension.seen("/api/v1/export", 200, null)
        assertTrue(TrackSuspension.suspended.value)
        // Another 403 is not this one.
        TrackSuspension.clear()
        TrackSuspension.seen("/api/v1/circles", 403, """{"error_code":"parent_approval_needed"}""")
        assertFalse(TrackSuspension.suspended.value)
        TrackSuspension.seen("/api/v1/circles", 403, """{"error_code":"track_suspended"}""")
        TrackSuspension.seen("/api/v1/quota", 200, null)
        assertFalse(TrackSuspension.suspended.value)
    }
}
