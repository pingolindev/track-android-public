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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import androidx.annotation.StringRes
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pingolin.track.R
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * The child helpline the report screen names. The region is the device's own region
 * setting, never its location or IP address, and nothing is sent or stored. Where a region has two lines (Canada,
 * the US), the language the app's words are in picks one. Any other region, or none, shows the neutral default.
 *
 * The names, numbers and keywords come from assets/helplines.json, the table the four apps share byte for byte
 * (HelplinesTest pins it and runs its checks). The words around them are report_helpline_<line>.
 */
internal object Helplines {

    /** A value as shown, and where tapping it goes (a tel:, sms: or web address), if anywhere. */
    data class Value(val shown: String, val link: String? = null)

    data class Line(val line: String, val values: Map<String, Value>)

    class Variant(val languages: List<String>?, val line: Line)

    class Table(val regions: Map<String, List<Variant>>, val default: Line)

    /** Each line's values in the order its words take them (%1$s, %2$s, …), the same in every language. */
    val ORDER: Map<String, List<String>> = mapOf(
        "gb" to listOf("name", "call", "site"),
        "ca" to listOf("name", "call", "keyword", "text"),
        "us" to listOf("lifeline", "name", "call"),
        "us_es" to listOf("lifeline", "keyword", "text", "name", "call"),
        "nz" to listOf("name", "call", "text"),
        "au" to listOf("name", "call"),
        "jp" to listOf("name", "call"),
        "kr" to listOf("call", "site"),
        "default" to listOf("site"),
    )

    /** The values that are numbers. */
    private val NUMBERS = setOf("call", "text", "lifeline")

    @StringRes
    fun words(line: String): Int = when (line) {
        "gb" -> R.string.report_helpline_gb
        "ca" -> R.string.report_helpline_ca
        "us" -> R.string.report_helpline_us
        "us_es" -> R.string.report_helpline_us_es
        "nz" -> R.string.report_helpline_nz
        "au" -> R.string.report_helpline_au
        "jp" -> R.string.report_helpline_jp
        "kr" -> R.string.report_helpline_kr
        else -> R.string.report_helpline_default
    }

    fun parse(json: String): Table {
        val root = JsonParser.parseString(json).asJsonObject
        val regions = root.getAsJsonObject("regions").entrySet().associate { (region, variants) ->
            region.uppercase(Locale.ROOT) to variants.asJsonArray.map { v ->
                val o = v.asJsonObject
                Variant(o.get("languages")?.asJsonArray?.map { it.asString }, line(o))
            }
        }
        return Table(regions, line(root.getAsJsonObject("default")))
    }

    private fun line(o: JsonObject): Line =
        Line(o.get("line").asString, o.getAsJsonObject("values").entrySet().associate { (k, v) -> k to value(k, v) })

    private fun value(key: String, v: JsonElement): Value {
        if (v.isJsonPrimitive) return Value(v.asString)
        val o = v.asJsonObject
        fun text(name: String) = o.get(name)?.asString
        val link = text("tel")?.let { "tel:$it" }
            ?: text("sms")?.let { sms -> "sms:$sms" + (text("body")?.let { "?&body=" + URLEncoder.encode(it, "UTF-8") } ?: "") }
            ?: text("web")
        // A number is never split over two lines: its hyphens don't break (its spaces are no-break in the table).
        val shown = text("shown").orEmpty().let { if (key in NUMBERS) it.replace('-', '\u2011') else it }
        return Value(shown, link)
    }

    /** The line for [region] (any case; null or blank for none) and [language] (a tag: its primary subtag counts). */
    fun choose(table: Table, region: String?, language: String?): Line {
        val variants = region?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let { table.regions[it] }
            ?: return table.default
        val primary = language?.substringBefore('-')?.lowercase(Locale.ROOT)
        return (
            variants.firstOrNull { v -> v.languages?.any { it.lowercase(Locale.ROOT) == primary } == true }
                ?: variants.firstOrNull { it.languages == null }
            )?.line ?: table.default
    }

    /** A filled line: its text, and where each tappable value sits in it (start, end, link). */
    data class Filled(val text: String, val links: List<Triple<Int, Int, String>>)

    /** [template] (a report_helpline_* string, unformatted) with [line]'s values in [ORDER]. */
    fun fill(template: String, line: Line): Filled {
        val order = ORDER[line.line] ?: ORDER.getValue("default")
        val values = order.map { line.values[it] ?: Value("") }
        // Each value goes in as a marker first, so a value used twice, or two values that read the same ("988"
        // to call and "988" to text), each keep their own place and link.
        val marked = String.format(Locale.ROOT, template, *order.indices.map { "\uE000$it\uE001" }.toTypedArray())
        val out = StringBuilder()
        val links = mutableListOf<Triple<Int, Int, String>>()
        var i = 0
        while (i < marked.length) {
            val open = marked.indexOf('\uE000', i)
            if (open < 0) {
                out.append(marked, i, marked.length)
                break
            }
            val close = marked.indexOf('\uE001', open)
            out.append(marked, i, open)
            val value = values[marked.substring(open + 1, close).toInt()]
            val start = out.length
            out.append(value.shown)
            value.link?.let { links += Triple(start, out.length, it) }
            i = close + 1
        }
        return Filled(out.toString(), links)
    }

    @Volatile
    private var table: Table? = null

    fun table(context: Context): Table =
        table ?: context.assets.open("helplines.json").use { parse(it.readBytes().decodeToString()) }.also { table = it }

    /** The line for this phone's region, in the app's language, with its numbers and site tappable. */
    fun text(context: Context): CharSequence {
        val line = choose(table(context), com.pingolin.track.util.DeviceRegion.of(context), context.getString(R.string.ui_language))
        val filled = fill(context.getString(words(line.line)), line)
        return SpannableString(filled.text).apply {
            filled.links.forEach { (start, end, link) ->
                setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) = open(widget.context, link)
                    },
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }

    /** What a tap on a value opens: the dialer with the number, messages with the keyword, or the site. */
    fun intentFor(link: String): Intent? {
        fun digits(n: String) = n.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        return when {
            // The dialer, never a call; only digits, so no dialer code (* or #) can be handed out.
            link.startsWith("tel:") -> digits(link.removePrefix("tel:"))?.let { Intent(Intent.ACTION_DIAL, Uri.parse("tel:$it")) }
            link.startsWith("sms:") -> {
                val number = digits(link.removePrefix("sms:").substringBefore('?')) ?: return null
                val body = link.substringAfter("&body=", "").takeIf { it.isNotEmpty() }?.let { URLDecoder.decode(it, "UTF-8") }
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number" + (body?.let { "?body=" + Uri.encode(it) } ?: ""))).apply {
                    body?.let { putExtra("sms_body", it) }
                }
            }
            link.startsWith("https://") -> Intent(Intent.ACTION_VIEW, Uri.parse(link))
            else -> null
        }
    }

    private fun open(context: Context, link: String) {
        val intent = intentFor(link) ?: return
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            android.util.Log.w("Helplines", "Nothing on this phone opens a ${link.substringBefore(':')} link")
        }
    }
}
