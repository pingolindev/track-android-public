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

package com.pingolin.track.domain.repository

import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult
import java.util.Locale
import kotlin.math.log10

/*
 * Ranking for concrete places: venues and street addresses. Towns come from the
 * SDK in their order (CityIndex.searchRanked).
 *
 * Both weigh distance and the user's own country on one log10 scale: ten times
 * further away costs what ten times smaller costs, and being in your own country
 * is worth a tenfold advantage.
 */

/** Cost of distance, in log10(km). */
private const val DISTANCE_WEIGHT = 1.0

/** Worth of a country match, on the same log10 scale: ten times nearer. */
private const val HOME_COUNTRY_BONUS = 1.0

/**
 * Worth of the name being EXACTLY what was typed, rather than containing it,
 * on the same log10 scale. At 0.3 an exact name outranks a longer one that is
 * up to ~2x further away (10^0.3 = 2.0) and loses beyond that.
 *
 * Deliberately small. It is enough to keep "Target" above "Ulta Beauty at
 * Target" when both sit in the same retail park, the case that wants it, and
 * far too small to justify sending a Modesto user to an "In-N-Out" 500 km away
 * ahead of an "In-N-Out Burger" 69 km away, as an absolute preference for
 * exact names would.
 */
private const val EXACT_NAME_BONUS = 0.3

/**
 * Rank concrete places (venues and street addresses, as returned by the
 * server-side geocoder) for a user looking at [focusLat]/[focusLng] from a
 * device whose region is [homeCountry]. As towns are ranked, minus the prominence
 * term. Without a focus point the distance term drops out, and without a region
 * the country bonus does.
 *
 * A coffee shop has no population, and the server's rows carry none.
 * `confidence` cannot stand in for it (the gateway returns 1.00 for
 * essentially every row), and neither can the gateway's own rank order, which
 * is provably insufficient: "birmingham" (US one ranked 2nd, 3 109 km) and
 * "paris" (US one ranked 2nd, 2 333 km) have the identical shape but need
 * opposite winners, and only the real population gap (Birmingham UK is 5x
 * Birmingham AL; Paris FR is 86x Paris TX) separates them. No non-negative
 * weights satisfy both.
 *
 * So prominence is left to the channel that can actually price it, the city
 * index, which has population, and this ranks what remains by the two signals
 * that genuinely apply to a specific building: how far it is, and whether it
 * is in the user's country.
 */
internal fun rankPlaces(
    rows: List<GeocodingResult>,
    focusLat: Double?,
    focusLng: Double?,
    homeCountry: String?,
    query: String = "",
): List<GeocodingResult> {
    if (rows.size < 2) return rows
    val home = homeCountry?.takeIf { it.isNotBlank() }
    // The geocoder labels rows with alpha-3 ("USA") while the device region is
    // alpha-2 ("US"). Resolve the device's alpha-3 properly rather than
    // prefix-matching: "CHN".startsWith("CH") is true, so a Swiss user would
    // otherwise count every Chinese row as home.
    val homeAlpha3 = home?.let { runCatching { Locale.Builder().setRegion(it).build().isO3Country }.getOrNull() }
    val queryTokens = normalizeTokens(query)

    // Match quality FIRST, then geography, lexicographic, not blended.
    //
    // Distance alone is not enough: searching "pinks hot dogs" from Modesto,
    // the nearest rows the gateway returns are "Mark's Hot Dogs" (80 km) and
    // "Casper's Hot Dogs" (82 km), which would both outrank every actual
    // Pink's at ~420 km. Name match is the prominence analogue for a venue,
    // so it gates the comparison and distance only orders within a tier.
    return rows.sortedWith(
        // The GATE is "does the name answer the query at all", not "how
        // exactly". An exact name and a name that merely CONTAINS the query
        // both answer it, so they compete on geography; only partial and
        // non-matches are held below, which is what stops "Mark's Hot Dogs"
        // outranking a Pink's.
        compareBy<GeocodingResult> { matchGroup(queryTokens, it.name ?: it.text) }
            .thenByDescending { row ->
                var score = 0.0
                if (focusLat != null && focusLng != null) {
                    score -= DISTANCE_WEIGHT * log10(1.0 + haversineKm(row.lat, row.lng, focusLat, focusLng))
                }
                val cc = row.country?.takeIf { it.isNotBlank() }
                if (cc != null && (cc.equals(home, true) || cc.equals(homeAlpha3, true))) {
                    score += HOME_COUNTRY_BONUS
                }
                if (isExactName(queryTokens, row.name ?: row.text)) {
                    score += EXACT_NAME_BONUS
                }
                score
            }
    ).dropSameAddressDuplicates().let { oneRowPerRoad(it, query) }
}

/**
 * Collapse POI rows that name the same place at the same street address.
 *
 * The source really does carry duplicates: searching "pinks hot dogs" returns
 * two records for "201 Universal City Plaza" (and the data has other pairs like
 * "1065 Brea Mall"). The only thing separating such a pair is the neighbourhood,
 * and a row that shows its street drops the neighbourhood, the two don't fit
 * side by side, so without this collapse the user sees two identical lines.
 *
 * Runs AFTER the sort so the survivor is the best-ranked one (nearest, for a
 * given match tier) rather than whichever the gateway happened to list first.
 *
 * Deliberately narrow: it requires the same name AND the same non-blank street.
 * Rows with no street are never collapsed, because there the address is not
 * evidence of sameness, two genuinely different outlets in one city would both
 * have a blank street and merging them would hide one.
 */
private fun List<GeocodingResult>.dropSameAddressDuplicates(): List<GeocodingResult> {
    if (size < 2) return this
    val seen = HashSet<String>(size)
    return filter { row ->
        val street = row.address?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val name = row.name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (row.resultType != "poi" || street == null || name == null) {
            true
        } else {
            seen.add("$name|$street")
        }
    }
}

/**
 * Split to comparable tokens. Apostrophes are DELETED rather than turned into
 * separators, so "Pink's" becomes `pinks` and matches a user who typed
 * "pinks", split on the apostrophe instead and it becomes `pink` + `s`,
 * which matches nothing and silently drops the exact hit to the bottom tier.
 */
/** Accents, dropped after NFKD as the web's sameName drops them: "zuni cafe" is "Zuni Café". */
private val COMBINING_MARKS = Regex("[\u0300-\u036f]")

private fun normalizeTokens(s: String): List<String> =
    java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replace(COMBINING_MARKS, "")
        .lowercase()
        .replace("'", "")
        .replace("’", "")
        .map { if (it.isLetterOrDigit()) it else ' ' }
        .joinToString("")
        .split(' ')
        .filter { it.isNotBlank() }

/**
 * How well a row's name answers the query. Lower is better:
 *   0: the name IS the query ("pinks hot dogs" → "Pink's Hot Dogs")
 *   1: the name contains every query token
 *   2: it contains some of them
 *   3: none, or nothing to compare
 *
 * With an empty query every row lands in the same tier, so ranking degrades
 * to pure geography rather than to an arbitrary order.
 */
private fun matchTier(queryTokens: List<String>, name: String?): Int {
    if (queryTokens.isEmpty()) return 0
    val nameTokens = normalizeTokens(name.orEmpty())
    if (nameTokens.isEmpty()) return 3
    if (nameTokens == queryTokens) return 0
    val nameSet = nameTokens.toSet()
    val hits = queryTokens.count { it in nameSet }
    return when {
        hits == queryTokens.size -> 1
        hits > 0 -> 2
        else -> 3
    }
}

/**
 * Coarser than [matchTier], and it is the coarseness that matters: tiers 0 and
 * 1 both mean "the name contains everything the user typed", so they belong in
 * ONE group that competes on distance.
 *
 * Keeping them apart would let an exact name beat a fuller one at any
 * distance: searching "in n out" from Modesto would rank an "In-N-Out" in
 * Crane, Missouri, 2,419 km away, above every "In-N-Out Burger" in
 * California, including one 69 km away, because the shorter name happens to
 * equal the query exactly.
 */
private fun matchGroup(queryTokens: List<String>, name: String?): Int =
    when (matchTier(queryTokens, name)) {
        0, 1 -> 0   // the name answers the query in full
        2 -> 1      // partial
        else -> 2   // no overlap
    }

/** True when the name is exactly what was typed, no extra words. */
private fun isExactName(queryTokens: List<String>, name: String?): Boolean =
    queryTokens.isNotEmpty() && normalizeTokens(name.orEmpty()) == queryTokens

/** A search's rows as the list shows them, top to bottom. */
internal data class SearchRows(
    val leadingPlaces: List<GeocodingResult>,
    val leadingCities: List<CityResult>,
    val places: List<GeocodingResult>,
    val cities: List<CityResult>,
)

/**
 * The rows that lead the list, the same on every platform: every place whose whole
 * name is what was typed, then the towns that are called that, ahead of everything
 * that only starts with it. "Hamburg" over San Francisco lists Hamburg before
 * "Hamburger Mary's", and "München" over Basel lists Munich before the streets
 * named for it. The rest keeps its order.
 *
 * A town called that does not lead when another came before it: "kin" typed in
 * Kinshasa finds Kinshasa, then Kin in Japan, and that order stays.
 */
internal fun searchRows(addresses: List<GeocodingResult>, cities: List<CityResult>, query: String): SearchRows {
    val tokens = normalizeTokens(query)
    val (leadingPlaces, places) = addresses.partition { isExactName(tokens, it.name ?: it.text) }
    val leadingCities = cities.takeWhile { it.called }
    return SearchRows(leadingPlaces, leadingCities, places, cities.drop(leadingCities.size))
}

/** Great-circle distance in km. Shared by the city and address rankers. */
internal fun haversineKm(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
    val r = 6371.0
    val dLat = Math.toRadians(bLat - aLat)
    val dLng = Math.toRadians(bLng - aLng)
    val lat1 = Math.toRadians(aLat)
    val lat2 = Math.toRadians(bLat)
    val a = Math.sin(dLat / 2).let { it * it } +
        Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2).let { it * it }
    return 2 * r * Math.asin(minOf(1.0, Math.sqrt(a)))
}

