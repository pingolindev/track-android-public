package com.pingolin.track.ui.circles

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The leave confirm speaks the reader's language, in the web's words for the same dialog ("Leave circle", "Are you
 * sure you want to leave {circle}?"). It was written in English in the code; it now reads string resources only.
 */
class LeaveDialogWordsTest {

    private val fragment = File("src/main/java/com/pingolin/track/ui/circles/CirclesFragment.kt").readText()

    private fun body(of: String): String {
        val start = fragment.indexOf("private fun $of(")
        assertTrue("$of exists", start >= 0)
        val end = fragment.indexOf("\n    private fun ", start + 1).let { if (it < 0) fragment.length else it }
        return fragment.substring(start, end)
    }

    private fun strings(folder: String): Map<String, String> {
        val xml = File("src/main/res/$folder/strings.xml").readText()
        return Regex("""<string name="([a-z_]+)">([^<]*)</string>""").findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun the_leave_confirm_reads_only_resources() {
        val leave = body("showLeaveConfirmation")
        assertTrue(leave.contains(".setTitle(R.string.circles_leave)"))
        assertTrue(leave.contains("getString(R.string.circles_leave_confirm, circle.name)"))
        assertTrue(leave.contains(".setNegativeButton(android.R.string.cancel, null)"))
        assertEquals(2, Regex("""setPositiveButton\(R\.string\.circles_leave\)""").findAll(leave).count())
        for (english in listOf("\"Leave Circle\"", "\"Leave\"", "\"Cancel\"", "Are you sure")) {
            assertFalse("no $english in the code", leave.contains(english))
        }
        assertFalse(body("showEraseMyLocationsConfirmation").contains("\"Cancel\""))
    }

    @Test
    fun the_words_are_the_webs_in_all_eight_languages() {
        val en = strings("values")
        assertEquals("Leave circle", en["circles_leave"])
        assertEquals("Are you sure you want to leave %1\$s?", en["circles_leave_confirm"])
        for (folder in listOf("values-de", "values-es", "values-fr", "values-ja", "values-ko", "values-pt", "values-b+zh+Hans")) {
            val local = strings(folder)
            for (key in listOf("circles_leave", "circles_leave_confirm")) {
                assertNotNull("$folder $key", local[key])
                assertNotEquals("$folder $key", en[key], local[key])
            }
            assertTrue("$folder keeps the circle's name", local["circles_leave_confirm"]!!.contains("%1\$s"))
        }
    }
}
