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

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import com.pingolin.track.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * A location-sharing app's privacy policy must be readable from inside it: Settings has a Privacy
 * Policy and a Terms of Service row, each opening the website's own page, the ones the iPhone app
 * links to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LegalLinksTest {

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is android.view.ViewGroup -> view.children.flatMap { texts(it).asSequence() }.toList()
        else -> emptyList()
    }

    @Test
    fun `Settings has a Privacy Policy and a Terms of Service row, each saying it opens the browser`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).get()
        activity.setTheme(R.style.Theme_Track)
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_settings, null)
        assertEquals(listOf("Privacy Policy", "Opens in your browser"), texts(root.findViewById(R.id.cardPrivacyPolicy)))
        assertEquals(listOf("US privacy notice", "Opens in your browser"), texts(root.findViewById(R.id.cardUsPrivacyNotice)))
        assertEquals(listOf("Terms of Service", "Opens in your browser"), texts(root.findViewById(R.id.cardTermsOfService)))
        assertEquals(listOf("Legal notice", "Opens in your browser"), texts(root.findViewById(R.id.cardLegalNotice)))
        assertEquals(listOf("Regional information", "Opens in your browser"), texts(root.findViewById(R.id.cardRegionalInformation)))
        // Right after the legal notice, in the same column.
        val legal = root.findViewById<View>(R.id.cardLegalNotice)
        val column = legal.parent as android.view.ViewGroup
        assertEquals(column.indexOfChild(legal) + 1, column.indexOfChild(root.findViewById(R.id.cardRegionalInformation)))
    }

    @Test
    fun `each row opens the website's own page`() {
        assertEquals("https://pingolin.com/privacy", SettingsFragment.PRIVACY_POLICY_URL)
        // California's notice at collection: straight to its section, never the top of the policy (11 CCR 7012(f)).
        assertEquals("https://pingolin.com/privacy#us-privacy-notice", SettingsFragment.US_PRIVACY_NOTICE_URL)
        assertEquals("https://pingolin.com/terms", SettingsFragment.TERMS_URL)
        val settings = File("src/main/java/com/pingolin/track/ui/settings/SettingsFragment.kt").readText()
        assertTrue(settings.contains("binding.cardPrivacyPolicy.setOnClickListener { openUrl(PRIVACY_POLICY_URL) }"))
        assertTrue(settings.contains("binding.cardUsPrivacyNotice.setOnClickListener { openUrl(US_PRIVACY_NOTICE_URL) }"))
        assertTrue(settings.contains("binding.cardTermsOfService.setOnClickListener { openUrl(TERMS_URL) }"))
        // The legal notice (Impressum, DDG section 5): the same page whatever the language.
        assertEquals("https://pingolin.com/legal-notice", SettingsFragment.LEGAL_NOTICE_URL)
        assertTrue(settings.contains("binding.cardLegalNotice.setOnClickListener { openUrl(LEGAL_NOTICE_URL) }"))
        // Regional information, in the screen's language.
        assertTrue(settings.contains("openUrl(regionalInformationUrl(com.pingolin.track.util.uiLocale(requireContext())))"))
    }

    /**
     * Regional information (the website's /regional): Australia's online safety codes ask it to be reachable from the
     * app (RES s 13(7)(b)), and India's Grievance Officer is on it. Translated at /regional/<lang>; there is no
     * /regional/en.
     */
    @Test
    fun `the regional page opens in the screen's language where the website has it, else in English`() {
        assertEquals("https://pingolin.com/regional", SettingsFragment.REGIONAL_URL)
        for (lang in listOf("de", "es", "fr", "ja", "ko", "pt")) {
            assertEquals("https://pingolin.com/regional/$lang", SettingsFragment.regionalInformationUrl(java.util.Locale.forLanguageTag(lang)))
        }
        // The app's Chinese is Simplified (values-b+zh+Hans), as is the website's.
        assertEquals("https://pingolin.com/regional/zh", SettingsFragment.regionalInformationUrl(java.util.Locale.forLanguageTag("zh-Hans-CN")))
        assertEquals("https://pingolin.com/regional/fr", SettingsFragment.regionalInformationUrl(java.util.Locale.CANADA_FRENCH))
        for (tag in listOf("en", "en-AU", "it")) {
            assertEquals("https://pingolin.com/regional", SettingsFragment.regionalInformationUrl(java.util.Locale.forLanguageTag(tag)))
        }
    }

    /** The website's words, as the page's heading has them in each language. */
    @Test
    fun `the regional row says the website's words in all eight languages`() {
        val words = mapOf(
            "values" to "Regional information", "values-fr" to "Informations régionales", "values-de" to "Regionale Informationen",
            "values-es" to "Información regional", "values-pt" to "Informações regionais", "values-ja" to "地域別情報",
            "values-ko" to "지역별 정보", "values-b+zh+Hans" to "地区信息",
        )
        for ((folder, word) in words) {
            val xml = File("src/main/res/$folder/strings.xml").readText()
            assertTrue(folder, xml.contains("<string name=\"settings_regional_information\">$word</string>"))
        }
    }
}
