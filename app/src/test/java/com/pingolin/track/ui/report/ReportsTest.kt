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

        // Someone else's destination: its circle, itself, a copy of its name; its maker is the server's to find.
        val destination = ReportSubject(ReportSubject.Kind.DESTINATION, "circle", "maker", "trip", copyText = "Gym")
        val d = Reports.request(destination, ReportCategory.THREAT, "", true)
        assertEquals("destination", d.kind)
        assertEquals("circle", d.circleId)
        assertNull(d.reportedUserId)
        assertEquals("trip", d.subjectId)
        assertEquals("Gym", d.contentText)

        // A circle's name: the circle and a copy of the name, never a person or a subject.
        val circle = ReportSubject(ReportSubject.Kind.CIRCLE, "circle", "someone", "something", copyText = "Rude")
        val n = Reports.request(circle, ReportCategory.HATE, "", true)
        assertEquals("circle", n.kind)
        assertEquals("circle", n.circleId)
        assertNull(n.reportedUserId)
        assertNull(n.subjectId)
        assertEquals("Rude", n.contentText)
        assertEquals(com.pingolin.track.R.string.report_copy_name, ReportSubject.Kind.CIRCLE.copyLabel)
    }

    @Test
    fun `a place's copy holds its name and its notes`() {
        assertEquals("School\nBack gate code 1234", Reports.placeCopy("School", "  Back gate code 1234 "))
        assertEquals("School", Reports.placeCopy("School", "  "))
        assertEquals("School", Reports.placeCopy("School", null))
        assertEquals("Only notes", Reports.placeCopy(" ", "Only notes"))
        val map = java.io.File("src/main/java/com/pingolin/track/ui/map/MapFragment.kt").readText()
        assertTrue(map.contains("copyText = com.pingolin.track.ui.report.Reports.placeCopy(place.name, place.notes),"))
    }

    @Test
    fun `someone else's destination offers Report, and one's own doesn't`() {
        val adapter = java.io.File("src/main/java/com/pingolin/track/ui/destinations/DestinationAdapter.kt").readText()
        assertTrue(adapter.contains("binding.btnReport.visibility = if (item.isMine) View.GONE else View.VISIBLE"))
        assertTrue(adapter.contains("binding.btnReport.setOnClickListener { onReportClick(destination) }"))
        val fragment = java.io.File("src/main/java/com/pingolin/track/ui/destinations/DestinationsFragment.kt").readText()
        assertTrue(fragment.contains("kind = com.pingolin.track.ui.report.ReportSubject.Kind.DESTINATION,"))
        assertTrue(fragment.contains("copyText = destination.destName,"))
    }

    @Test
    fun `a member who doesn't own a circle may report its name, and only while this phone can read it`() {
        val adapter = java.io.File("src/main/java/com/pingolin/track/ui/circles/CirclesAdapter.kt").readText()
        // And not once Pingolin has hidden the name (WithheldCircleNameTest).
        assertTrue(adapter.contains("val reportable = !circle.isOwner && !locked && !isWithheldCircleName(context, circle.name)\n" +
            "            binding.btnReport.visibility = if (reportable) View.VISIBLE else View.GONE"))
        assertTrue(adapter.contains("binding.btnReport.setOnClickListener { onReportClick(circle) }"))
        val fragment = java.io.File("src/main/java/com/pingolin/track/ui/circles/CirclesFragment.kt").readText()
        assertTrue(fragment.contains("kind = com.pingolin.track.ui.report.ReportSubject.Kind.CIRCLE,"))
        assertTrue(fragment.contains("copyText = CirclesAdapter.sanitizeCircleName(requireContext(), circle.name),"))
        val row = java.io.File("src/main/res/layout/item_circle.xml").readText()
        assertTrue("a 48 dp target with a spoken name", row.contains("android:id=\"@+id/btnReport\"\n            android:layout_width=\"48dp\"\n            android:layout_height=\"48dp\""))
        assertTrue(row.contains("android:contentDescription=\"@string/report_title\""))
    }

    @Test
    fun `a circle whose name Pingolin hid shows the neutral word and its name is never sealed again`() {
        val repo = java.io.File("src/main/java/com/pingolin/track/domain/repository/CircleRepository.kt").readText()
        // Shown: the neutral word in quotes (WithheldCircleNameTest), unless the circle is locked here; the name is
        // still opened for its key.
        assertTrue(repo.contains("if (dto.nameWithheld && opened != LockedCircle.PLACEHOLDER_NAME) {\n" +
            "            context.getString(com.pingolin.track.R.string.circle_name_withheld_quoted)"))
        assertTrue(repo.contains("val decryptedName = decryptCircleName(dto)\n        return CircleEntity(\n            id = dto.id,\n" +
            "            name = shownName(dto, decryptedName),"))
        // Never sealed again: a key change carries no name for it.
        val sealable = repo.substring(repo.indexOf("private fun sealableName(circle: CircleEntity): String? {"))
        assertTrue(sealable.indexOf("if (circle.id in withheldNames) return null") in 0 until sealable.indexOf("decryptDataV2Opened"))
        assertTrue(repo.contains("if (dto.nameWithheld) withheldNames.add(dto.id) else withheldNames.remove(dto.id)"))
        // The server's word, absent (false) from older servers.
        val dto = java.io.File("src/main/java/com/pingolin/track/data/remote/dto/Dtos.kt").readText()
        assertTrue(dto.contains("@SerializedName(\"name_withheld\") val nameWithheld: Boolean = false,"))
        // The export keeps the membership, with no name and the mark (format 1.13), before anything is opened.
        val export = java.io.File("src/main/java/com/pingolin/track/domain/repository/ExportRepository.kt").readText()
        val membership = export.substring(export.indexOf("private fun decryptCircleMembership("))
        assertTrue(membership.indexOf("if (membership.nameWithheld) {") in 0 until membership.indexOf("decryptDataV2("))
        assertTrue(java.io.File("src/main/java/com/pingolin/track/domain/backup/TrackBackupFile.kt").readText()
            .contains("if (c.nameWithheld) addProperty(\"name_withheld\", true)"))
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
        // The UK's line comes from the helpline table (HelplinesTest), with the same words.
        assertTrue(strings.contains("""<string name="report_helpline_gb">Talk to someone you trust. In the UK, call %1${'$'}s free on %2${'$'}s or visit %3${'$'}s.</string>"""))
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
