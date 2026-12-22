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

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.pingolin.track.R
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.data.remote.dto.CreateReportRequest
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * What a report is about, as this phone shows it (`POST api/v1/reports`; UK Online Safety Act, a
 * report tool beside the content). Locations and pictures are end-to-end encrypted, so the only
 * copy Pingolin can read is the one the reporter sends, and only while "Send a copy" is on.
 */
data class ReportSubject(
    val kind: Kind,
    /** The circle it was seen in. Not sent for an invitation: the server takes the invitation's. */
    val circleId: String?,
    /**
     * Named for a member, a picture and a check-in. A place's and a destination's maker and an invitation's sender are
     * the server's to find.
     */
    val reportedUserId: String?,
    /** The check-in, place, picture, invitation or destination. None for a member or a circle's name. */
    val subjectId: String?,
    /** What the screen shows of it, for "Send a copy". Null when there is nothing to copy. */
    val copyText: String? = null,
    /** A profile picture, as shown: a JPEG of at most [Reports.MAX_IMAGE] bytes. */
    val copyImage: ByteArray? = null,
) {
    enum class Kind(val wire: String, @StringRes val copyLabel: Int) {
        MEMBER("member", R.string.report_copy_name),
        CHECK_IN("check_in", R.string.report_copy_message),
        PLACE("place", R.string.report_copy_place),
        AVATAR("avatar", R.string.report_copy_picture),
        INVITATION("invitation", R.string.report_copy_invitation),
        DESTINATION("destination", R.string.report_copy_destination),
        /** A circle's name. It names nobody: any member may have sealed the name last. "Send a copy of this name". */
        CIRCLE("circle", R.string.report_copy_name),
    }

    val hasCopy: Boolean get() = !copyText.isNullOrBlank() || copyImage != null

    // A ByteArray compares by identity; a subject is compared by what it names.
    override fun equals(other: Any?): Boolean =
        other is ReportSubject && kind == other.kind && circleId == other.circleId &&
            reportedUserId == other.reportedUserId && subjectId == other.subjectId && copyText == other.copyText &&
            (copyImage?.contentEquals(other.copyImage) ?: (other.copyImage == null))

    override fun hashCode(): Int =
        listOf(kind, circleId, reportedUserId, subjectId, copyText, copyImage?.contentHashCode()).hashCode()
}

/** "What's wrong?", one of these, in this order. */
enum class ReportCategory(val wire: String, @StringRes val label: Int) {
    BULLYING("bullying", R.string.report_category_bullying),
    THREAT("threat", R.string.report_category_threat),
    SEXUAL("sexual", R.string.report_category_sexual),
    HATE("hate", R.string.report_category_hate),
    SELF_HARM("self_harm", R.string.report_category_self_harm),
    EATING_DISORDER("eating_disorder", R.string.report_category_eating_disorder),
    STRANGER("stranger", R.string.report_category_stranger),
    OTHER("other", R.string.report_category_other),
    ;

    /**
     * The support line shows at once for these, to everyone: Pingolin can't tell who is a child
     * or in the UK (Ofcom's children's codes, PCU F3).
     */
    val showsSupport: Boolean get() = this == BULLYING || this == SELF_HARM || this == EATING_DISORDER
}

object Reports {
    const val MAX_DETAILS = 1000
    const val MAX_COPY_TEXT = 2000
    const val MAX_IMAGE = 131_072

    /** The request for [subject]: only what its kind takes, and a copy only when [sendCopy] is on. */
    fun request(subject: ReportSubject, category: ReportCategory, details: String, sendCopy: Boolean): CreateReportRequest {
        val kind = subject.kind
        val copy = sendCopy && subject.hasCopy
        return CreateReportRequest(
            kind = kind.wire,
            circleId = subject.circleId.takeIf { kind != ReportSubject.Kind.INVITATION },
            reportedUserId = subject.reportedUserId.takeIf {
                kind == ReportSubject.Kind.MEMBER || kind == ReportSubject.Kind.AVATAR || kind == ReportSubject.Kind.CHECK_IN
            },
            subjectId = subject.subjectId.takeIf { kind != ReportSubject.Kind.MEMBER && kind != ReportSubject.Kind.CIRCLE },
            category = category.wire,
            details = details.trim().take(MAX_DETAILS).ifEmpty { null },
            includeContent = copy,
            contentText = if (copy) subject.copyText?.trim()?.take(MAX_COPY_TEXT)?.ifEmpty { null } else null,
            contentImage = if (copy && kind == ReportSubject.Kind.AVATAR) {
                subject.copyImage?.takeIf { it.size <= MAX_IMAGE }?.let { Base64.getEncoder().encodeToString(it) }
            } else {
                null
            },
        )
    }

    /**
     * What a copy of a place holds: its name, and its notes on the next line when it has any. Other members are
     * shown both, so a report about the place is about both (the same rule as the web's placeCopyText).
     */
    fun placeCopy(name: String?, notes: String?): String {
        val named = name?.trim().orEmpty()
        val noted = notes?.trim().orEmpty()
        return when {
            noted.isEmpty() -> named
            named.isEmpty() -> noted
            else -> "$named\n$noted"
        }
    }

    /** A picture as shown, as a JPEG small enough to send; null when it can't be made small enough. */
    fun jpegOf(bitmap: Bitmap): ByteArray? {
        for (quality in intArrayOf(85, 70, 50)) {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
            val bytes = out.toByteArray()
            if (bytes.size <= MAX_IMAGE) return bytes
        }
        return null
    }
}

/** Sends a report. Its reference, or why not, never the server's words. */
@Singleton
class ReportSender @Inject constructor(private val trackApi: TrackApi) {

    sealed interface Outcome {
        data class Sent(val reference: String) : Outcome
        data object TooMany : Outcome
        data object Failed : Outcome
    }

    suspend fun send(request: CreateReportRequest): Outcome = try {
        val response = trackApi.createReport(request)
        val reference = response.body()?.takeIf { response.isSuccessful && it.success }?.data?.reference
        when {
            !reference.isNullOrBlank() -> Outcome.Sent(reference)
            response.code() == 429 -> Outcome.TooMany
            else -> Outcome.Failed
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Outcome.Failed
    }

    /** Blocks whoever sent invitation [inviteId]. True when done; [listFull] when Blocked people is full. */
    suspend fun blockInviter(inviteId: String): BlockOutcome = try {
        val response = trackApi.blockInviter(inviteId)
        when {
            response.isSuccessful && response.body()?.success == true -> BlockOutcome.BLOCKED
            com.pingolin.track.data.remote.dto.ApiErrors.codeOf(response) == "blocked_people_limit" -> BlockOutcome.LIST_FULL
            else -> BlockOutcome.FAILED
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        BlockOutcome.FAILED
    }

    enum class BlockOutcome { BLOCKED, LIST_FULL, FAILED }
}
