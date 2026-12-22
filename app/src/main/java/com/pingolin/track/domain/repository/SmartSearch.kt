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

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import uniffi.pingolin_mobile.CityResult
import uniffi.pingolin_mobile.GeocodingResult

/**
 * Smart-fallback address search shared by [com.pingolin.track.ui.places.PlacesFragment]
 * and [com.pingolin.track.ui.map.MapAddressSearchSheet]. The flow is:
 *
 *   1. Run plain forward search ([GeocodingRepository.search]) AND the
 *      cities-tier index ([GeocodingRepository.searchCities]) in
 *      parallel against tiles already on disk + the cities database.
 *   2. If either yields hits, return them directly.
 *   3. If both empty, peel a city/state hint out of the query (commas
 *      OR trailing whitespace tokens), resolve via cities-tier,
 *      surgically download the per-city addr+POI shard's tile_ids
 *      (or fall back to centroid + 8 geohash neighbors), then
 *      re-search the address remainder against the freshly-loaded
 *      tile(s). Return the first candidate that produces results.
 *
 * The helper is UI-free: callers wire results back to their own
 * state. A `progress` callback fires with the resolved scope city
 * while we're loading tiles so the UI can show a "Loading addresses
 * for Austin, TX…" line.
 *
 * Cancellation: callers should run this inside a coroutine they own
 * and cancel the parent Job when starting a newer search; ongoing
 * geocoding I/O cooperates with the standard kotlinx.coroutines
 * cancellation mechanism. Every repository call below goes through
 * [catching], NOT `runCatching`. See the note there.
 */
data class SmartSearchScope(
    val name: String,
    val admin1: String,
    val countryCode: String,
    /** The region by name ("England" for ENG), as the town list has it; empty where it has none. */
    val admin1Name: String = "",
    /** The map's own area, not a town: the screens say "this area" in their own sentences (searchScopeLine). */
    val nearby: Boolean = false,
)

/**
 * `runCatching` that stays cancellation-transparent.
 *
 * The stdlib's `runCatching` catches `Throwable`, which includes the
 * `CancellationException` a cancelled coroutine throws out of its next
 * suspension point. Swallowing that turns "the caller went away" into
 * "that call returned nothing" and the function runs on to completion,
 * firing `onProgress` and returning a result to a caller whose views
 * are already torn down (in the map search sheet, an NPE on a
 * `_binding!!` read from the progress callback).
 *
 * Rethrow cancellation, keep swallowing genuine I/O failures.
 */
private inline fun <T> catching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

/**
 * The slice of the world a search is confined to: the map viewport the
 * user can actually see.
 *
 * Built by [searchAreaFromViewport], which pads the raw bounds a little
 * (a hit just past the edge of the screen is still "here") and floors the
 * span so a street-level zoom searches its neighbourhood instead of one
 * block.
 */
data class SearchArea(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
) {
    /** True when `(lat, lng)` falls inside the box, antimeridian included. */
    fun contains(lat: Double, lng: Double): Boolean {
        if (lat < south || lat > north) return false
        // west > east means the box wraps past ±180 (e.g. a map over Fiji).
        // The inside is then the UNION of [west, 180] and [-180, east];
        // as a plain `in west..east` would test the gap and exclude everything.
        return if (west <= east) lng in west..east else lng >= west || lng <= east
    }
}

/** Slack added to each side of the viewport, as a fraction of its half-span. */
private const val AREA_PAD_FRACTION = 0.25

/**
 * Floor on the search box's half-span. Without it, a user zoomed to a
 * single street searching "starbucks" would be asking about ~200 m of road
 * and get nothing; a couple of km reads as "around here".
 */
private const val AREA_MIN_HALF_SPAN_KM = 2.0

private const val KM_PER_DEGREE_LAT = 111.32

/**
 * Build the [SearchArea] for a map viewport. Inputs are the raw visible
 * bounds; `east < west` is accepted and means the view crosses ±180.
 */
fun searchAreaFromViewport(
    south: Double,
    west: Double,
    north: Double,
    east: Double,
): SearchArea {
    val latCenter = (south + north) / 2
    // Normalize an antimeridian-crossing span to a positive width before
    // halving it, otherwise the centre lands on the far side of the planet.
    val lngSpan = (east - west).let { if (it < 0) it + 360.0 else it }
    val lngCenter = normalizeLng(west + lngSpan / 2)

    var latHalf = ((north - south) / 2) * (1 + AREA_PAD_FRACTION)
    var lngHalf = (lngSpan / 2) * (1 + AREA_PAD_FRACTION)

    // A degree of longitude narrows towards the poles; clamp the cosine so
    // a polar viewport doesn't divide by ~0 and produce an infinite box.
    val kmPerDegreeLng =
        (KM_PER_DEGREE_LAT * Math.cos(Math.toRadians(latCenter))).coerceAtLeast(0.001)
    latHalf = maxOf(latHalf, AREA_MIN_HALF_SPAN_KM / KM_PER_DEGREE_LAT)
    lngHalf = maxOf(lngHalf, AREA_MIN_HALF_SPAN_KM / kmPerDegreeLng)

    val southEdge = (latCenter - latHalf).coerceAtLeast(-90.0)
    val northEdge = (latCenter + latHalf).coerceAtMost(90.0)
    // Once the box spans every meridian, wrapping it would make west > east
    // and read as an antimeridian box that excludes the middle of the world.
    return if (lngHalf >= 180.0) {
        SearchArea(south = southEdge, west = -180.0, north = northEdge, east = 180.0)
    } else {
        SearchArea(
            south = southEdge,
            west = normalizeLng(lngCenter - lngHalf),
            north = northEdge,
            east = normalizeLng(lngCenter + lngHalf),
        )
    }
}

private fun normalizeLng(lng: Double): Double {
    var l = lng
    while (l > 180.0) l -= 360.0
    while (l < -180.0) l += 360.0
    return l
}

data class SmartSearchResult(
    /** Address/POI hits, from direct search or, if that was empty,
     *  from the resolved scoped search. Empty when neither path
     *  matched. */
    val addresses: List<GeocodingResult>,
    /** City-index hits, only when the direct path produced them.
     *  The scoped fallback never surfaces cities because tapping the
     *  scoping city would drop a pin at the centroid instead of the
     *  typed street address. */
    val cities: List<CityResult>,
    /** When the scoped fallback resolved a city, this is filled in
     *  even if `addresses` is empty; it lets the UI show a scope-aware
     *  empty state ("Couldn't find that address in <city>"). */
    val scopedTo: SmartSearchScope?,
    /** The whole-city search left tiles of the city undownloaded (a metered network): the sheet offers them on a tap. */
    val moreToDownload: Boolean = false,
    /** A town the query names was searched and missed: that is the answer, and the farther-away step stays out. */
    val namedTownMissed: Boolean = false,
    /** The rows come from the farther-away step: the sheet heads them "Farther away", each with its distance. */
    val farther: Boolean = false,
    /**
     * The rows are already in their order (the well-known places a query names, by where they stand): no row leads for
     * being named exactly what was typed, or Auckland's "Ferry Building" would lead San Francisco's.
     */
    val ordered: Boolean = false,
)

private val EMPTY = SmartSearchResult(
    addresses = emptyList(),
    cities = emptyList(),
    scopedTo = null,
)

/** How a query places a town: the web's AddressHint.kind and iOS's Candidate.Kind. */
internal enum class HintKind {
    /** After a comma, a road type or a leading house number: the person said where the town is. */
    MARKED,

    /** Only where it stands: the last of two words ("pink salon"), or the last two. */
    PLAIN,

    /** One word taken from where it stands alone: the first word, the last, the word before a state code, or the first word of a longer name. */
    GUESS,

    /** The first of two words, a town written first ("modesto starbucks", "sacramento capitol"). */
    LEADING,

    /** After a street and its house number, as most of Europe writes an address ("unter den linden 77 berlin"); it may be misspelt. */
    NUMBERED,

    /**
     * The last of three or more parts, the town after a district ("10 Downing St, Westminster, London"), tried before
     * the part after the street. Not a region ("…, Santa Fe, New Mexico").
     */
    LAST,
}

/**
 * One attempt at "resolve this city, download its tiles, search the rest".
 *
 * [kind]: how the query places the town. A plain or guessed one is only a word of the query when
 * the reading is wrong, and resolving it anyway would head "pinks hot dogs" with "In Hohhot, 20" or
 * search "pink salon" in Salon, India: those must clear [cityCorroborates].
 */
internal data class SmartCandidate(
    val hint: String,
    val address: String,
    val kind: HintKind = HintKind.MARKED,
) {
    val isPositionalGuess: Boolean get() = kind == HintKind.GUESS
}

/**
 * Does [city] actually justify the hint that produced it?
 *
 * A town the query marks ("350 5th ave, nyc") is taken at face value. A plain one, the last of two
 * words ("starbucks nyc"), has to be called the word, or have a name that begins with it or is it
 * (NYC is "nyc" through its other names), and to stand at [TOWN_FLOOR]: "pink salon" searched Salon
 * in India (0.04 from Modesto) and "corner store" Štore in Slovenia (-0.6).
 *
 * The bar for a guess: the city must be called the hint, in its own language, in
 * English or in one of the user's. Not start with it, not contain it.
 *
 * A prefix test is not enough. "pinks hot dogs" makes the guess "hot", and
 * "hot" is a legitimate prefix of the real city **Hot Springs**, so
 * corroborating against the index alone can never reject it. Nothing in the
 * cities data can tell you "hot" is a hot dog rather than a town; the only
 * usable signal is that a bare one-word city hint should name a city outright.
 *
 * Against the tier-1 index this rejects "hot" and "dogs" and keeps springfield,
 * austin, modesto, delhi and ely, which the bare-hint rescue needs,
 * because "1 main st springfield illinois" has a full state name that
 * does not index (only the code does).
 */
internal fun cityCorroborates(
    city: uniffi.pingolin_mobile.CityResult,
    candidate: SmartCandidate,
): Boolean = when (candidate.kind) {
    HintKind.MARKED -> true
    HintKind.PLAIN -> city.matchRank <= 2u && city.standing >= TOWN_FLOOR
    // A town written first, after a house number or last: [townMeant] asks more of the first and the last, and less of
    // the second.
    HintKind.GUESS, HintKind.LEADING, HintKind.NUMBERED, HintKind.LAST -> city.called && city.standing >= TOWN_FLOOR
}

/**
 * Whether [city]'s address index (its shard) holds [address]: "capitol" in Sacramento's, "unter den linden" in
 * Berlin's. A town without one holds nothing.
 */
private suspend fun GeocodingRepository.holds(city: uniffi.pingolin_mobile.CityResult, address: String): Boolean =
    city.hasShard && catching { lookupCityShardTiles(city.geonameId, address) }.getOrDefault(emptyList()).isNotEmpty()

/**
 * Whether [candidate] could mean [city] ([cityCorroborates]). A town written first must also hold the rest of the
 * query in its address index: "home depot" never searches Home, WA, which has none. So must the last part's: "new
 * mexico" names no town, and its towns' index entries would take Albuquerque. A town after a house number that the
 * word doesn't name outright, as a misspelt one ("berln"), or that stands low, is taken when its index holds the
 * street: Bar, Montenegro, holds no "studio" for "studio 54 bar". The web's townsMeant and iOS's alike.
 */
internal suspend fun GeocodingRepository.townMeant(city: uniffi.pingolin_mobile.CityResult, candidate: SmartCandidate): Boolean {
    val could = cityCorroborates(city, candidate)
    return when (candidate.kind) {
        HintKind.LEADING, HintKind.LAST -> could && holds(city, candidate.address)
        HintKind.NUMBERED -> could || holds(city, candidate.address)
        else -> could
    }
}

/**
 * How well a town the query doesn't mark has to stand ([CityResult.standing]) to be searched: as
 * many people as it is kilometres away at home, or ten times as many abroad. A town called the word
 * is not enough: "pinks hot dogs" took Hot, in Albania (1,473 people, 10,000 km from Modesto, -0.8),
 * for a town, as "best buy" would Best in the Netherlands (0.5). Measured on the lists from six homes,
 * 1 loses no town people type near where they live and no nickname (nyc, philly, vegas, atl). The
 * web's and iOS's TOWN_FLOOR.
 */
internal const val TOWN_FLOOR = 1.0

/**
 * The guesses to search, in order: each with the town the town search puts first for its word, when
 * [cityCorroborates] takes it; the best-placed first, ties in the rule's order. The web's and iOS's
 * pickGuesses alike.
 */
internal fun pickGuesses(
    guesses: List<Pair<SmartCandidate, uniffi.pingolin_mobile.CityResult?>>,
): List<Pair<SmartCandidate, uniffi.pingolin_mobile.CityResult>> =
    guesses.mapNotNull { (candidate, town) -> town?.takeIf { cityCorroborates(it, candidate) }?.let { candidate to it } }
        .sortedByDescending { it.second.standing }

/**
 * Whether [query] is long enough to name a place: three characters, or two of Chinese, Japanese or Korean, where
 * "東京" is a name.
 */
internal fun isLongEnough(query: String): Boolean {
    val text = jsTrim(query)
    if (text.codePointCount(0, text.length) >= 3) return true
    val scripts = text.codePoints().toArray().map { Character.UnicodeScript.of(it) }
    return scripts.zipWithNext().any { (a, b) -> a in TWO_ARE_A_NAME && b in TWO_ARE_A_NAME }
}

private val TWO_ARE_A_NAME = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
)

/**
 * [query] with the comma an IME types in CJK text, the ideographic "、" (U+3001), the fullwidth "，" (U+FF0C)
 * or the halfwidth ideographic "､" (U+FF64), read as the ASCII "," every comma read here splits on:
 * "東京タワー、東京" peels its city hint as "Tokyo Tower, Tokyo" does. The iOS app reads them too.
 */
internal fun normalizeQueryCommas(query: String): String =
    query.replace('\u3001', ',').replace('\uFF0C', ',').replace('\uFF64', ',')

// What the web reads as space in a query (JavaScript's `\s` and `trim()`), so that a query splits
// into the same words here: the ideographic space a Japanese keyboard types, a no-break space.
private const val SPACE_CHARS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
private val SPACE = Regex("[$SPACE_CHARS]+")
private val EDGE_SPACE = Regex("^[$SPACE_CHARS]+|[$SPACE_CHARS]+$")

private fun jsTrim(text: String): String = text.replace(EDGE_SPACE, "")

private fun words(text: String): List<String> = text.split(SPACE).filter { it.isNotEmpty() }

// The web's word lists (smartSearch.ts buildSmartCandidates), copied as they are.
private val STREET_SUFFIXES = setOf(
    "st", "street", "rd", "road", "ave", "avenue", "blvd", "boulevard", "dr", "drive", "ln", "lane", "ct", "court",
    "way", "pl", "place", "pkwy", "parkway", "hwy", "highway", "cir", "circle", "ter", "terrace", "sq", "square",
    "trl", "trail", "aly", "alley", "fwy", "freeway", "expy", "expressway", "rte", "route", "n", "s", "e", "w",
    "ne", "nw", "se", "sw", "apt", "unit", "ste", "suite", "fl", "floor", "rm", "room", "rue", "chemin", "impasse",
    "quai", "allee", "allée", "calle", "avenida", "carrera", "paseo", "camino", "ronda", "strasse", "straße",
    "str", "gasse", "weg", "platz", "ufer", "via", "viale", "corso", "piazza", "vicolo", "largo", "rua",
    "travessa", "praca", "praça", "estrada", "straat", "laan", "gracht", "plein", "gata", "gatan", "vag", "vägen",
    "gade", "vei", "veien", "ulica", "ulice", "utca", "sokak", "cadde",
)

/** Road types that end a street's name, so the town follows them when no comma says where it starts. */
private val ROAD_TYPES = setOf(
    "st", "street", "rd", "road", "ave", "avenue", "blvd", "boulevard", "dr", "drive", "ln", "lane", "ct", "court",
    "way", "pl", "place", "pkwy", "parkway", "hwy", "highway", "cir", "circle", "ter", "terrace", "sq", "square",
    "trl", "trail", "aly", "alley", "fwy", "freeway", "expy", "expressway", "rte", "route", "rue", "chemin",
    "impasse", "quai", "allee", "allée", "calle", "avenida", "carrera", "paseo", "plaza", "camino", "ronda",
    "strasse", "straße", "str", "gasse", "weg", "platz", "ufer", "via", "viale", "corso", "piazza", "vicolo",
    "largo", "rua", "travessa", "praca", "praça", "estrada", "straat", "laan", "gracht", "plein", "gata", "gatan",
    "vag", "vägen", "gade", "vei", "veien", "ulica", "ulice", "utca", "sokak", "cadde",
)

private val ADDRESS_LINE_PREFIX = setOf(
    "apt", "unit", "ste", "suite", "fl", "floor", "rm", "room", "#",
)

private val DIRECTIONALS = setOf(
    "n", "s", "e", "w", "ne", "nw", "se", "sw", "north", "south", "east", "west", "northeast", "northwest",
    "southeast", "southwest",
)

/** First words of compound place names: alone, "new" resolves to Newark or New Delhi. */
private val COMPOUND_PLACE_PREFIX = setOf(
    "new", "san", "santa", "sao", "são", "los", "las", "saint", "st", "ste", "fort", "ft", "lake", "port", "mount",
    "mt", "north", "south", "east", "west", "el", "la", "le", "les", "rio", "villa", "playa", "puerto", "upper",
    "lower", "great", "little", "old", "grand",
)

private val STOP_WORDS = setOf(
    "the", "a", "an", "of", "and", "or", "in", "at", "on", "by", "to", "for", "with", "mr", "mrs", "ms", "dr",
)

private val POSTCODE = Regex("^[0-9]{3,}(?:-[0-9]+)?$")
private val STATE_CODE = Regex("^[A-Za-z]{2}$")
private val SINGLE_LETTER = Regex("^[a-z]$")
private val UNIT_NUMBER = Regex("^[a-z0-9-]+$")
private val STREET_FIRST = Regex("^[a-zA-Z\\u00C0-\\u024F]{3,}$")
/** A house number after a street: "77", "12a", "43-45". */
private val STREET_NUMBER = Regex("^[0-9]+[a-zA-Z]?(?:-[0-9]+[a-zA-Z]?)?$")
private val LATIN_START = Regex("^[a-zA-Z\\u00C0-\\u024F]")
private val LATIN_WORD = Regex("^[a-zA-Z]{3,}$")
private val LAST_WORD = Regex("^[a-zA-Z\\u00C0-\\u024F'-]+$")

/**
 * Countries as an address may end with them, in English and as their own people write them, without accents,
 * apostrophes or full stops ([plainCountry]): the web's COUNTRY_NAMES (smartSearch.ts), which the vector holds
 * ([AddressHintsVectorTest]). No town is called one, so a trailing one is no part of the town.
 */
internal val COUNTRY_NAMES = listOf(
    "afghanistan", "albania", "algeria", "american samoa", "andorra", "angola", "antigua and barbuda", "argentina",
    "armenia", "aruba", "australia", "austria", "azerbaijan", "bahamas", "bahrain", "bangladesh", "barbados",
    "belarus", "belgie", "belgique", "belgium", "belize", "benin", "bermuda", "bhutan", "bolivia", "bosnia",
    "bosnia and herzegovina", "botswana", "brasil", "brazil", "britain", "british virgin islands", "brunei",
    "bulgaria", "burkina faso", "burma", "burundi", "cabo verde", "cambodia", "cameroon", "canada", "cape verde",
    "cayman islands", "central african republic", "ceska republika", "cesko", "chad", "chile", "china", "colombia",
    "comoros", "congo", "costa rica", "cote divoire", "crna gora", "croatia", "cuba", "curacao", "cymru", "cyprus",
    "czech republic", "czechia", "danmark", "democratic republic of the congo", "denmark", "deutschland",
    "djibouti", "dominica", "dominican republic", "dr congo", "east timor", "ecuador", "eesti", "egypt", "eire",
    "el salvador", "england", "equatorial guinea", "eritrea", "espana", "estonia", "eswatini", "ethiopia",
    "faroe islands", "fiji", "finland", "france", "french guiana", "french polynesia", "gabon", "gambia", "germany",
    "ghana", "gibraltar", "great britain", "greece", "greenland", "grenada", "guadeloupe", "guam", "guatemala",
    "guinea", "guinea bissau", "guyana", "haiti", "holland", "honduras", "hong kong", "hrvatska", "hungary",
    "iceland", "india", "indonesia", "iran", "iraq", "ireland", "isle of man", "israel", "italia", "italy",
    "ivory coast", "jamaica", "japan", "jordan", "kazakhstan", "kenya", "kiribati", "korea", "kosovo", "kuwait",
    "kyrgyzstan", "laos", "latvia", "latvija", "lebanon", "lesotho", "liberia", "libya", "liechtenstein", "lietuva",
    "lithuania", "luxembourg", "macao", "macau", "macedonia", "madagascar", "magyarorszag", "malawi", "malaysia",
    "maldives", "mali", "malta", "marshall islands", "martinique", "mauritania", "mauritius", "mexico",
    "micronesia", "moldova", "monaco", "mongolia", "montenegro", "morocco", "mozambique", "myanmar", "namibia",
    "nauru", "nederland", "nepal", "netherlands", "new caledonia", "new zealand", "nicaragua", "niger", "nigeria",
    "norge", "north korea", "north macedonia", "northern ireland", "norway", "oman", "osterreich", "pakistan",
    "palau", "palestine", "panama", "papua new guinea", "paraguay", "peru", "philippines", "poland", "polska",
    "portugal", "puerto rico", "qatar", "republic of the congo", "reunion", "romania", "russia",
    "russian federation", "rwanda", "saint kitts and nevis", "saint lucia", "saint vincent and the grenadines",
    "samoa", "san marino", "sao tome and principe", "saudi arabia", "schweiz", "scotland", "senegal", "serbia",
    "seychelles", "shqiperia", "sierra leone", "singapore", "slovakia", "slovenia", "slovenija", "slovensko",
    "solomon islands", "somalia", "south africa", "south korea", "south sudan", "spain", "srbija", "sri lanka",
    "sudan", "suisse", "suomi", "suriname", "sverige", "svizzera", "swaziland", "sweden", "switzerland", "syria",
    "taiwan", "tajikistan", "tanzania", "thailand", "the bahamas", "the gambia", "the netherlands",
    "the philippines", "timor leste", "togo", "tonga", "trinidad and tobago", "tunisia", "turkey", "turkiye",
    "turkmenistan", "tuvalu", "uae", "uganda", "uk", "ukraine", "united arab emirates", "united kingdom",
    "united states", "united states of america", "uruguay", "us", "us virgin islands", "usa", "uzbekistan",
    "vanuatu", "vatican", "vatican city", "venezuela", "viet nam", "vietnam", "wales", "yemen", "zambia",
    "zimbabwe",
)
private val COUNTRIES = COUNTRY_NAMES.toSet()
private val COMBINING_MARK = Regex("[\\u0300-\\u036f]")
private val APOSTROPHE_OR_STOP = Regex("['\\u2019.]")

/** Words as [COUNTRY_NAMES] writes them: lower case, without accents, apostrophes or full stops (the web's plainCountry). */
internal fun plainCountry(text: String): String =
    words(java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(COMBINING_MARK, "").replace(APOSTROPHE_OR_STOP, ""))
        .joinToString(" ")

/** A UK postcode's halves ("NW1", "6XE"), and the two written as one ("NW16XE"). */
private val UK_OUTWARD = Regex("^[a-z]{1,2}[0-9][a-z0-9]?$", RegexOption.IGNORE_CASE)
private val UK_INWARD = Regex("^[0-9][a-z]{2}$", RegexOption.IGNORE_CASE)
private val UK_POSTCODE = Regex("^[a-z]{1,2}[0-9][a-z0-9]?[0-9][a-z]{2}$", RegexOption.IGNORE_CASE)

/** A flat or unit, the word before its number ("Flat 3", "apt 4b", "Suite 200"), and the number; "#12" as one. */
private val UNIT_WORDS = setOf("flat", "apt", "apartment", "unit", "suite", "ste", "room", "rm", "floor", "fl", "#")
private val UNIT_ID = Regex("^(?:[0-9]{1,4}[a-z]?|[a-z][0-9]{0,3}|[0-9]{1,4}[a-z]?[-/][0-9]{1,4}[a-z]?)$", RegexOption.IGNORE_CASE)
private val HASH_UNIT = Regex("^#[a-z0-9]{1,5}$", RegexOption.IGNORE_CASE)

/** Words that, before a country's one-word name, end the name of a part of a country ("new mexico"). */
private val REGION_WORD_BEFORE = setOf("new", "north", "south", "east", "west", "northern", "southern", "eastern", "western")

private fun stripTrailingPostcode(hint: String): String {
    val tokens = words(hint).toMutableList()
    while (true) {
        val n = tokens.size
        if (n > 0 && (POSTCODE.matches(tokens[n - 1]) || UK_POSTCODE.matches(tokens[n - 1]))) {
            tokens.removeAt(n - 1)
        } else if (n > 1 && UK_OUTWARD.matches(tokens[n - 2]) && UK_INWARD.matches(tokens[n - 1])) {
            tokens.subList(n - 2, n).clear()
        } else {
            break
        }
    }
    return tokens.joinToString(" ")
}

/** A postcode before the town as well, as most of Europe writes one ("10117 Berlin"). */
private fun stripPostcodes(hint: String): String {
    val tokens = words(stripTrailingPostcode(hint)).toMutableList()
    while (true) {
        if (tokens.isNotEmpty() && (POSTCODE.matches(tokens[0]) || UK_POSTCODE.matches(tokens[0]))) {
            tokens.removeAt(0)
        } else if (tokens.size > 1 && UK_OUTWARD.matches(tokens[0]) && UK_INWARD.matches(tokens[1])) {
            tokens.subList(0, 2).clear()
        } else {
            break
        }
    }
    return tokens.joinToString(" ")
}

/**
 * A country after the town's words ("berlin deutschland", "london uk"): the town is the words before it. Not a
 * one-word name after "new", "north" and the like, which end the name of a part of a country ("new mexico", "new south
 * wales", "western australia").
 */
private fun stripTrailingCountry(hint: String): String {
    val tokens = words(hint)
    for (k in minOf(5, tokens.size - 1) downTo 1) {
        if (plainCountry(tokens.takeLast(k).joinToString(" ")) !in COUNTRIES) continue
        if (k == 1 && tokens[tokens.size - 2].lowercase() in REGION_WORD_BEFORE) return hint
        return tokens.dropLast(k).joinToString(" ")
    }
    return hint
}

/** [tokens] without a flat or unit and its number ("Flat 3", "apt 4b", "#12"). */
private fun withoutUnits(tokens: List<String>): List<String> {
    val out = mutableListOf<String>()
    var i = 0
    while (i < tokens.size) {
        when {
            HASH_UNIT.matches(tokens[i]) -> i++
            tokens[i].lowercase() in UNIT_WORDS && i + 1 < tokens.size && UNIT_ID.matches(tokens[i + 1]) -> i += 2
            else -> {
                out += tokens[i]
                i++
            }
        }
    }
    return out
}

private fun stripTrailingStateCode(hint: String): String {
    val tokens = words(hint).toMutableList()
    if (tokens.size >= 2 && STATE_CODE.matches(tokens.last())) tokens.removeAt(tokens.lastIndex)
    return tokens.joinToString(" ")
}

/** Street words and single letters alone: "i st", "n ave", "rd 27". No town is called that. */
private fun looksLikeStreetFragment(hint: String): Boolean {
    val toks = words(hint.lowercase())
    if (toks.isEmpty()) return false
    return toks.all { it in STREET_SUFFIXES || SINGLE_LETTER.matches(it) }
}

private fun Char.isAsciiDigit() = this in '0'..'9'

/**
 * The towns an address search tries, in order, read out of [rawQuery]: the web's buildSmartCandidates
 * (track ui/src/lib/geocoding/smartSearch.ts) and iOS's SmartSearch.buildCandidates, the same rule.
 * The three answer address-hints-vector.json alike (AddressHintsVectorTest); change the web's first.
 *
 * With a comma the town follows it. Without one it follows a road type ("1010 10th st modesto"), a
 * house number at the start ("900 e 11th austin") or a street and its number ("Bahnhofstrasse 12
 * Zurich"); then the first word ("Modesto High School") and the last words ("starbucks austin tx",
 * "the white horse london") are tried. A one-word town read from where it stands alone is a guess,
 * and is searched only for a town called that ([cityCorroborates]).
 */
internal fun buildSmartCandidates(rawQuery: String): List<SmartCandidate> {
    val query = normalizeQueryCommas(rawQuery)
    val out = mutableListOf<SmartCandidate>()
    fun push(hint: String, address: String, kind: HintKind = HintKind.MARKED) {
        if (hint.isEmpty() || address.isEmpty()) return
        if (!isLongEnough(hint) || looksLikeStreetFragment(hint)) return
        if (out.any { it.hint == hint && it.address == address }) return
        out += SmartCandidate(hint, address, kind)
    }
    // `placed`: MARKED when the place's words follow a road type or a leading house number, so they are
    // the town's; NUMBERED when they follow a street and its house number. Otherwise they are only the
    // query's last words (PLAIN), and the word a state code is taken off is a guess, as the first word
    // of a longer name always is.
    fun pushPlaceHints(place: List<String>, address: String, placed: HintKind) {
        if (place.isEmpty()) return
        val full = place.joinToString(" ")
        push(full, address, placed)
        val zipStripped = stripTrailingPostcode(full)
        push(zipStripped, address, placed)
        // And a postcode the country followed ("sf ca 94105 usa").
        val countryStripped = stripTrailingPostcode(stripTrailingCountry(zipStripped))
        push(countryStripped, address, placed)
        push(stripTrailingStateCode(countryStripped), address, if (placed == HintKind.PLAIN) HintKind.GUESS else placed)
        val first = place[0]
        if (place.size == 1 || first.lowercase() !in COMPOUND_PLACE_PREFIX) push(first, address, HintKind.GUESS)
    }

    // A flat or unit and its number ("Flat 3", "apt 4b", "#12"): no address row holds them, so they are no part of the
    // street, nor of the town. Only beside a house number: "Room 39" alone may be a place's.
    val queryWords = words(query.replace(',', ' '))
    val unitsGo = withoutUnits(queryWords).let { kept -> kept.size < queryWords.size && kept.any { it[0].isAsciiDigit() } }
    fun dropUnits(tokens: List<String>): List<String> = if (unitsGo) withoutUnits(tokens) else tokens

    if (query.contains(',')) {
        // A part that is only a flat goes ("Flat 3, 221B Baker Street"), and a country after the town ("..., Berlin,
        // Deutschland").
        val parts = query.split(',').map { dropUnits(words(it)).joinToString(" ") }.filter { it.isNotEmpty() }.toMutableList()
        while (parts.size > 2 && plainCountry(parts.last()) in COUNTRIES) parts.removeAt(parts.lastIndex)
        if (parts.size >= 2) {
            val address = parts[0]
            if (parts.size >= 3) {
                // Most specific first ("Hickman CA 95323"), then without the postcode: no town's
                // columns hold one.
                val fullHint = parts.drop(1).joinToString(" ")
                push(fullHint, address)
                push(stripTrailingPostcode(fullHint), address)
                // The town after a district ("10 Downing St, Westminster, London SW1A 2AA"): the last part, before the
                // one after the street, which took Westminster in Colorado.
                push(stripPostcodes(parts.last()), address, HintKind.LAST)
            }
            // The town without a postcode before or after it ("10117 Berlin").
            push(stripPostcodes(parts[1]), address)
        }
        return out
    }

    // A trailing UK postcode ("... London NW1 6XE") is no part of any town.
    val all = dropUnits(words(query))
    val n = all.size
    val tokens = when {
        n > 2 && UK_OUTWARD.matches(all[n - 2]) && UK_INWARD.matches(all[n - 1]) -> all.dropLast(2)
        n > 1 && UK_POSTCODE.matches(all[n - 1]) -> all.dropLast(1)
        else -> all
    }
    if (tokens.size < 2) return out
    val lower = tokens.map { it.lowercase() }
    val lastRoad = lower.indexOfLast { it in ROAD_TYPES }
    // In "Rue de Rivoli" or "Calle Mayor" the road type comes first and says nothing of where the
    // town starts.
    val typeFirstOrder = lastRoad in 0..1
    // Street, house number, town: "Kurfürstendamm 231 Berlin", "Unter den Linden 77 Berlin", "Piazza Navona 1
    // Roma", as most of Europe writes an address. The number ends the street, whatever its words, and a postcode
    // after it ("Unter den Linden 77 10117 Berlin") is no part of the town.
    val numberAt = tokens.indices.firstOrNull { i ->
        i >= 1 && STREET_NUMBER.matches(tokens[i]) &&
            tokens.take(i).all { LATIN_START.containsMatchIn(it) } && tokens.take(i).any { STREET_FIRST.matches(it) }
    } ?: -1
    var townAt = numberAt + 1
    while (numberAt > 0 && townAt < tokens.size && POSTCODE.matches(tokens[townAt])) townAt++
    if (lastRoad >= 2 && lastRoad < lower.size - 1) {
        var cityStart = lastRoad + 1
        if (lower[cityStart] in ADDRESS_LINE_PREFIX) {
            cityStart++
            if (cityStart < lower.size && UNIT_NUMBER.matches(lower[cityStart])) cityStart++
        }
        if (cityStart < tokens.size) {
            // A direction after the road type is the street's ("Pennsylvania Ave NW") more often
            // than the town's ("West Springfield"): both, the street's first.
            if (lower[cityStart] in DIRECTIONALS && cityStart + 1 < tokens.size) {
                pushPlaceHints(tokens.drop(cityStart + 1), tokens.take(cityStart + 1).joinToString(" "), HintKind.MARKED)
            }
            pushPlaceHints(tokens.drop(cityStart), tokens.take(cityStart).joinToString(" "), HintKind.MARKED)
        }
    } else if (numberAt > 0 && townAt < tokens.size) {
        // Without this the leading-city reading took the street's name for a town and the real one was
        // never tried at all.
        pushPlaceHints(tokens.drop(townAt), tokens.take(numberAt + 1).joinToString(" "), HintKind.NUMBERED)
    } else if (typeFirstOrder) {
        // Nothing: the last words below give "Paris France", "Paris".
    } else if (tokens[0][0].isAsciiDigit() && lastRoad != tokens.size - 1) {
        // A house number, and what is shaped like an address after it; then the town. Not when the
        // query ends in a road type: "12 n main st" has no town in it.
        var cityStart = 0
        while (cityStart < tokens.size) {
            val t = lower[cityStart]
            if (t[0].isAsciiDigit() || t.length == 1 || t in ADDRESS_LINE_PREFIX) cityStart++ else break
        }
        if (cityStart > 0 && cityStart < tokens.size) {
            pushPlaceHints(tokens.drop(cityStart), tokens.take(cityStart).joinToString(" "), HintKind.MARKED)
        }
    }

    // The first word ("Modesto High School"), unless it is a stop word, a road type or a unit, or the
    // second word is a road type: then it names the street ("Oak Street Austin").
    val first = lower[0]
    if (tokens.size >= 3 && LATIN_WORD.matches(tokens[0]) && first !in STOP_WORDS && first !in ROAD_TYPES &&
        first !in ADDRESS_LINE_PREFIX && lower[1] !in ROAD_TYPES
    ) {
        push(tokens[0], tokens.drop(1).joinToString(" "), HintKind.GUESS)
    }

    if (tokens.size >= 3) {
        pushPlaceHints(tokens.takeLast(2), tokens.dropLast(2).joinToString(" "), HintKind.PLAIN)
        // The last word alone ("the white horse london"), when it is a word.
        val last = tokens.last()
        if (LAST_WORD.matches(last)) push(last, tokens.dropLast(1).joinToString(" "), HintKind.GUESS)
    } else {
        push(tokens.last(), tokens.dropLast(1).joinToString(" "), HintKind.PLAIN)
        // The town written first ("modesto starbucks", "sacramento capitol"), a word as the first word above is,
        // before a word that could be a place's.
        if (STREET_FIRST.matches(tokens[0]) && first !in STOP_WORDS && first !in ROAD_TYPES && first !in ADDRESS_LINE_PREFIX &&
            !tokens[1][0].isAsciiDigit() && isLongEnough(tokens[1]) && !looksLikeStreetFragment(tokens[1])
        ) {
            push(tokens[0], tokens[1], HintKind.LEADING)
        }
    }
    return out
}

suspend fun GeocodingRepository.smartSearch(
    query: String,
    limit: Int = 8,
    focusLat: Double? = null,
    focusLng: Double? = null,
    allowMeteredTileLoad: Boolean = true,
    cityWide: Boolean = false,
    area: SearchArea? = null,
    onProgress: ((SmartSearchScope?) -> Unit)? = null,
): SmartSearchResult {
    val result = searchOnce(query, limit, focusLat, focusLng, allowMeteredTileLoad, cityWide, area, onProgress)
    // Nothing found: the place may be a well-known one, and its lists download in the background for the next search.
    if (result.addresses.isEmpty() && result.cities.isEmpty() && isLongEnough(query.trim())) catching { fetchLandmarksAfterMiss() }
    return result
}

private suspend fun GeocodingRepository.searchOnce(
    query: String,
    limit: Int,
    focusLat: Double?,
    focusLng: Double?,
    allowMeteredTileLoad: Boolean,
    cityWide: Boolean,
    area: SearchArea?,
    onProgress: ((SmartSearchScope?) -> Unit)?,
): SmartSearchResult {
    // Every comma read below (the candidates, the city-wide and on-screen paths, the postcode) reads an IME's
    // comma as ",".
    val q = normalizeQueryCommas(query).trim()
    if (q.isEmpty()) return EMPTY

    val hasFocus = focusLat != null && focusLng != null

    // Expand-to-city: explicitly broaden to the focused city's whole tile set
    // (the "Search all of <City>" control). Resolves the city at the map center
    // and loads every tile it occupies, so a POI/address anywhere in the city is
    // searchable, not just the cell under the cursor.
    if (cityWide && hasFocus) {
        return cityWideSearch(q, limit, focusLat!!, focusLng!!, onProgress, mayDownload = allowMeteredTileLoad)
    }
    // When we can proximity-rank (a map-center focus point is known), over-fetch
    // so the nearest match isn't dropped by the geocoder's confidence /
    // iteration-order truncation before we rank it.
    //
    // 2x is headroom for the rows the viewport clamp and the dedup discard. It can
    // stay this low only because forward_near() orders each tile by distance from
    // the focus point, so the nearest rows arrive at the front. If that ordering
    // ever goes away, `fetch` becomes an arbitrary slice of the matches and the
    // multiplier has to grow again to compensate.
    val fetch = if (hasFocus) limit * 2 else limit
    val cached = catching { search(q, fetch, focusLat, focusLng) }.getOrDefault(emptyList())
    val cities = catching { searchCities(q, limit = 6, focusLat = focusLat, focusLng = focusLng) }
        .getOrDefault(emptyList())

    // Viewport clamp. search() is global over every tile on disk, so without this
    // an unqualified query matches same-named streets and POIs anywhere the user
    // has ever looked: "starbucks" on a Sacramento map surfacing a Tokyo hit some
    // earlier search cached, merely sorted further down. Google Maps semantics
    // instead: what's on screen wins, and you reach anywhere else by naming it.
    // Naming still works precisely because clamping to empty falls through to the
    // candidate loop below, which resolves the typed city and is deliberately NOT
    // clamped.
    // Tile rows are whatever this device happens to have cached: a city visited months ago leaks in, which is what the
    // clamp is for. Not a query that names a postcode, which places it as a town would: the SDK keeps only the rows that carry the
    // postcode. "starbucks 95354" with the map on Sacramento found nothing.
    val clamped = area != null && !namesPostcode(q)
    val onScreen = if (clamped) cached.filter { area.contains(it.lat, it.lng) } else cached

    if (onScreen.isNotEmpty()) {
        val ranked = rankPlaces(onScreen, focusLat, focusLng, deviceCountry(), q).take(limit)
        return SmartSearchResult(
            addresses = ranked,
            cities = cities,
            // Attribute hits served from the current map tile/city to
            // "this area" rather than the generic "Cached areas". This
            // is also what keeps the label stable: once the current-area
            // tile is warm, the debounced re-search comes back through
            // this direct path, and a nearest hit close to the map
            // center still reads as the current area instead of
            // reverting to "Cached areas".
            //
            // "Every hit is on screen" holds only when the
            // clamp actually ran. Server rows deliberately skip
            // it: they are global and clamping deletes the
            // answer, so keying the label on `area != null`
            // alone would put a store hundreds of miles away
            // under the heading "In this area". When the rows
            // were not clamped, let the distance test decide.
            scopedTo = if (clamped) {
                nearbyAreaScope()
            } else {
                currentAreaScope(ranked, focusLat, focusLng)
            },
        )
    }

    // No already-cached address/POI hit, but the global cities index matched. For
    // a one-word query that match is often a distant same-name city (e.g.
    // "firestone" → Firestone, CO); buildSmartCandidates() below can't peel a
    // city hint off a single token, so without this we'd return only that city
    // and never look where the user is actually pointed. Probe the focused
    // map-area tile for a same-name POI first and surface those above the city.
    // Gated to a known focus point, and on a metered network to METERED_AREA_BYTES
    // a part; when nothing local turns up we fall back to the city alone.
    if (cities.isNotEmpty()) {
        if (hasFocus) {
            val near = probeFocusAreaForPoi(q, focusLat!!, focusLng!!, limit, area, onProgress, meteredLimit(allowMeteredTileLoad))
            if (!near.isNullOrEmpty()) {
                return SmartSearchResult(
                    addresses = near,
                    cities = cities,
                    scopedTo = nearbyAreaScope(),
                )
            }
        }
        return SmartSearchResult(
            addresses = emptyList(),
            cities = cities,
            scopedTo = null,
        )
    }

    // A well-known place the query names, before its words are read as an address in a town: "golden gate bridge"
    // was looked for as "gate bridge" in Golden, CO. Only a place it names outright ([namesLandmark]); one whose
    // name merely starts with it, or nearly is it, comes last, when nothing else is found. Not for a query that
    // starts with a house number, which is an address.
    val landmarkShaped = q.firstOrNull()?.isAsciiDigit() != true
    var landmarks: List<uniffi.pingolin_mobile.CityResult> = emptyList()
    if (landmarkShaped) {
        // Not a business: of a shop's or a café's name a nearer branch is meant ([isBusiness]).
        landmarks = catching {
            searchLandmarks(q, limit, focusLat, focusLng, nearly = false, download = allowMeteredTileLoad)
        }.getOrDefault(emptyList()).filter { !isBusiness(it) }
        val named = namedLandmarks(q, landmarks)
        if (named.isNotEmpty()) {
            return SmartSearchResult(addresses = named.map { it.asPlaceRow() }, cities = emptyList(), scopedTo = null, ordered = true)
        }
    }

    val candidates = buildSmartCandidates(q)
    var triedScope: SmartSearchScope? = null
    // A town the query names was searched and missed: one the words around it make an address in ([ADDRESS_IN_TOWN])
    // that is called what was typed or follows a comma. Not a town read from where a word stands ("micke grove" as
    // "micke" in Grove, OK), nor one the words only led to ("1 infinite loop" read as house 1 in a town like
    // "infinite loop").
    var namedTownMissed = false

    // Focus-aware: the top match decides which city's tiles get downloaded, so
    // "main street, springfield" has to resolve to the Springfield the user is
    // near, not the most populous one on earth.
    suspend fun townFor(candidate: SmartCandidate) =
        catching { searchCities(candidate.hint, limit = 3, focusLat = focusLat, focusLng = focusLng, typing = false) }
            .getOrDefault(emptyList()).firstOrNull()
    // The towns the query marks or places first, in the rule's order, a placed
    // one only when the person could mean it ([cityCorroborates]): "pink salon"
    // searched Salon in India. Then the guesses ([pickGuesses]), looked up only
    // once those are spent: "home depot modesto" tried Home, WA before Modesto,
    // and "pinks hot dogs" took Hot, in Albania, for a town.
    val placed = candidates.filter { !it.isPositionalGuess }
    val done = mutableSetOf<SmartCandidate>()
    val queued = ArrayDeque<Pair<SmartCandidate, uniffi.pingolin_mobile.CityResult>>()
    var guessed: Iterator<Pair<SmartCandidate, uniffi.pingolin_mobile.CityResult>>? = null
    suspend fun nextAttempt(): Pair<SmartCandidate, uniffi.pingolin_mobile.CityResult>? {
        queued.removeFirstOrNull()?.let { return it }
        for (candidate in placed) {
            if (!done.add(candidate)) continue
            if (candidate.hint.isBlank() || candidate.address.isBlank()) continue
            val town = townFor(candidate)?.takeIf { townMeant(it, candidate) }
            // A plain town that is only the start of its name gives way to the town written first: "sacramento
            // capitol" searched Capitola, and found "205 Sacramento" there.
            if (candidate.kind == HintKind.PLAIN && town?.called != true) {
                val lead = placed.firstOrNull { it.kind == HintKind.LEADING && it !in done }
                if (lead != null) {
                    done += lead
                    townFor(lead)?.takeIf { townMeant(it, lead) }?.let { first ->
                        if (town != null) queued += candidate to town
                        return lead to first
                    }
                }
            }
            if (town != null) return candidate to town
        }
        val guesses = guessed
            ?: pickGuesses(candidates.filter { it.isPositionalGuess }.map { it to townFor(it) }).iterator().also { guessed = it }
        return if (guesses.hasNext()) guesses.next() else null
    }

    // NOTE: nothing below this point is viewport-clamped. Reaching here means
    // the query named somewhere the map isn't looking, which is exactly the
    // "unless a different city/state is stated" escape hatch.
    //
    // One town's search for the candidate's address: its cells loaded and searched, and the eight around its own
    // cell on a miss. The result, or null for a miss (triedScope then names the first town tried).
    suspend fun tryTown(candidate: SmartCandidate, top: uniffi.pingolin_mobile.CityResult): SmartSearchResult? {
        val addressPart = candidate.address
        if (top.tileId.isBlank()) return null

        val scope = SmartSearchScope(
            name = top.name,
            admin1 = top.admin1,
            countryCode = top.countryCode,
            admin1Name = top.admin1Name,
        )
        onProgress?.invoke(scope)

        // The town's own cell always (loadTownCell), then
        // three tile-loading strategies in priority order:
        //   1. Per-city addr+POI shard: surgical, when it exists.
        //   2. Pre-computed city tile_ids: the build pipeline writes
        //      the set of tiles overlapping the city's extent. Avoids
        //      the blunt centroid+8 neighbors load when the shard isn't
        //      there. Falls through if older cities-tier rebuilds don't
        //      have the column populated. It leaves out split cells.
        //   3. Centroid + 8 geohash neighbors: legacy last resort, when not
        //      even the town's own cell loaded.
        // Skip the shard fetch when the cities row says one was never
        // built (saves a CDN round-trip + 404 for small cities).
        // Cells the results may be filtered to. Null means "loaded, but we do not
        // know which cells" (the neighbours blunderbuss), and the caller must
        // then NOT filter, because it has no cell list to test against.
        var loadedCells: Set<String>? = null
        // The town's own cell, always, beside the shard's or the index's tiles: the index leaves
        // out a split cell, so without it "1 Infinite Loop, Cupertino", in 9q9hr, is never
        // searched. The eight around it come below, on a miss.
        var townCell: String? = null
        coroutineScope {
            // The town's own cell loads while the shard is looked up and the town's tiles load,
            // four at a time in the SDK; a cell in both is fetched once.
            val ownCell = async { loadTownCell(top.lat, top.lng, top.tileId) }
            val shardTiles = if (top.hasShard) {
                catching {
                    lookupCityShardTiles(top.geonameId, addressPart)
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val tiles = shardTiles.ifEmpty { top.tileIds }
            if (tiles.isNotEmpty()) {
                catching { ensureTilesLoadedByIds(tiles) }
            }
            townCell = ownCell.await()
            val townCells = setOfNotNull(townCell)
            if (shardTiles.isNotEmpty()) {
                // Union with tile_ids: the shard is per-city, so its tiles are
                // in-city even when the pipeline's tile_ids list
                // does not happen to contain them. Filtering against tile_ids
                // alone would throw away the very rows we just fetched.
                loadedCells = townCells + shardTiles.toSet() + top.tileIds.toSet()
            } else if (top.tileIds.isNotEmpty()) {
                loadedCells = townCells + top.tileIds.toSet()
            } else if (townCells.isNotEmpty()) {
                loadedCells = townCells
            } else {
                catching { ensureTileAndNeighborsLoaded(top.lat, top.lng) }
            }
        }

        // The town's own cells only (searchIn): the rest of what is loaded neither crowds the town's rows out nor
        // hides a typo the town's own words would correct. Without a cell list (the neighbour blunderbuss loaded the
        // tiles), every loaded tile. More rows than the user-facing limit, so the ranker below has room to reorder.
        suspend fun inTown(cells: Set<String>?): List<uniffi.pingolin_mobile.GeocodingResult> = catching {
            if (cells.isNullOrEmpty()) {
                search(addressPart, TOWN_ROWS, top.lat, top.lng)
            } else {
                searchIn(addressPart, TOWN_ROWS, top.lat, top.lng, cells)
            }
        }.getOrDefault(emptyList())
        var hits = inTown(loadedCells)

        // Restrict to the city's own cells. search() is global over every loaded
        // tile, so without this the rows under an "In <city>" header can come from
        // anywhere the device happens to have cached; the header and the rows
        // would disagree, and the header is the only thing telling the user where
        // we looked. cityWideSearch applies the same restriction.
        //
        // Empty is then a truthful "not in this city" rather than cross-region
        // noise. A centroid-only city whose own cell didn't load either (the
        // neighbour blunderbuss loaded the tiles) has no cell list to test against
        // and stays unfiltered. The cells are tile ids at any precision, so the
        // test is a prefix one: a split cell's child never equals a geohash-4.
        val cells = loadedCells
        var searchedCells = cells
        var scoped = if (cells.isNullOrEmpty()) {
            hits
        } else {
            hits.filter { inCells(it.lat, it.lng, cells) }
        }
        // A miss in the town's own cell and its tiles: the eight cells around its own,
        // within NEIGHBOUR_WINDOW_MS, on any network. 21810 Stevens Creek Blvd is in
        // 9q9hq, beside Cupertino's 9q9hr, and a phone searches on cellular as often as
        // not; the extra tiles are spent only when the town's own found nothing.
        val own = townCell
        if (scoped.isEmpty() && own != null) {
            val around = loadTownNeighbours(own, top.lat, top.lng)
            if (around.isNotEmpty()) {
                val wider = (cells ?: emptySet()) + around
                searchedCells = wider
                hits = inTown(wider)
                scoped = hits.filter { inCells(it.lat, it.lng, wider) }
            }
        }
        // The well-known places in the town that the words name: other geocoders rank by how well the words match,
        // then by how well known a place is, then by distance. "sacramento capitol" put the Capitol Plaza Building, nearer
        // the town's point, before the California State Capitol. Not for an address.
        val known = if (addressPart.firstOrNull()?.isAsciiDigit() == true) {
            emptyList()
        } else {
            catching { landmarksIn(addressPart, top.lat, top.lng, allowMeteredTileLoad) }.getOrDefault(emptyList())
                .filter { place -> namesEveryWord(place.name, addressPart) && inTownCells(place, top, searchedCells) }
        }
        if (scoped.isNotEmpty() || known.isNotEmpty()) {
            val ranked = rankScopedResults(scoped, q, top.lat, top.lng, known, top.name, addressPart)
                .take(limit)
            onProgress?.invoke(null)
            return SmartSearchResult(
                addresses = ranked,
                cities = emptyList(),
                scopedTo = scope,
            )
        }
        // A miss names the town the query most likely meant: the first tried, not a namesake tried after it (iOS's
        // alike). "311 union street san francisco" said it was not in San Francisco, Costa Rica.
        if (triedScope == null) triedScope = scope
        if (candidate.kind in ADDRESS_IN_TOWN && (top.called || q.contains(','))) namedTownMissed = true
        return null
    }

    while (true) {
        val (candidate, top) = nextAttempt() ?: break
        tryTown(candidate, top)?.let { return it }
        // An address not in the first town called the word may be in the next one that stands as well (TOWN_FLOOR):
        // "1 via del corso, roma" from Texas is Roma, TX first. Once, for a town the query marks or puts after a
        // house number.
        if ((candidate.kind == HintKind.MARKED || candidate.kind == HintKind.NUMBERED) && top.tileId.isNotBlank()) {
            val namesake = catching {
                searchCities(candidate.hint, limit = 3, focusLat = focusLat, focusLng = focusLng, typing = false)
            }.getOrDefault(emptyList()).firstOrNull { it.called && it.standing >= TOWN_FLOOR && it.geonameId != top.geonameId }
            if (namesake != null) tryTown(candidate, namesake)?.let { return it }
        }
    }

    // Default the scope to the current city/viewport. Reached only when the
    // direct search and any typed-city candidates produced nothing AND no typed
    // city resolved (triedScope == null), so we never override a city the user
    // explicitly typed. Loads exactly one tile (the cell under the map center
    // covers the whole city), on a metered network only within METERED_AREA_BYTES
    // a part.
    if (hasFocus && triedScope == null) {
        val near = probeFocusAreaForPoi(q, focusLat!!, focusLng!!, limit, area, onProgress, meteredLimit(allowMeteredTileLoad))
        if (near != null) {
            // near != null means the tile actually loaded, so an empty result is
            // a real "looked, found nothing" and earns the scope-aware empty state.
            if (near.isNotEmpty()) {
                return SmartSearchResult(
                    addresses = near,
                    cities = emptyList(),
                    scopedTo = nearbyAreaScope(),
                )
            }
            triedScope = nearbyAreaScope()
        }
    }

    // Nothing in a town or on the map: a well-known place whose name starts with what was typed ("golden gate").
    val starting = if (landmarkShaped) landmarks.filter { startsLandmark(q, it) } else emptyList()
    if (starting.isNotEmpty()) {
        onProgress?.invoke(null)
        return SmartSearchResult(addresses = starting.map { it.asPlaceRow() }, cities = emptyList(), scopedTo = null)
    }

    // Then the cells the worldwide name index names for the words, when the query named no town (a miss in a town it
    // named is the answer; a town it only led to or guessed at is not one): "zuni cafe" with the map on Modesto,
    // "1 infinite loop", "94133".
    if (!namedTownMissed) {
        val named = searchNamedCells(q, limit, focusLat, focusLng, allowMeteredTileLoad)
        if (named.isNotEmpty()) {
            onProgress?.invoke(null)
            return SmartSearchResult(addresses = named, cities = emptyList(), scopedTo = null)
        }
    }

    // Last, when no well-known place is called anything like it, the ones nearly called it ("eifel tower").
    if (landmarkShaped && landmarks.isEmpty()) {
        val nearly = catching {
            searchLandmarks(q, limit, focusLat, focusLng, nearly = true, download = false)
        }.getOrDefault(emptyList()).filter { !isBusiness(it) }
        if (nearly.isNotEmpty()) {
            onProgress?.invoke(null)
            return SmartSearchResult(addresses = nearly.map { it.asPlaceRow() }, cities = emptyList(), scopedTo = null)
        }
    }

    onProgress?.invoke(null)
    return SmartSearchResult(
        addresses = emptyList(),
        cities = emptyList(),
        scopedTo = triedScope,
        namedTownMissed = namedTownMissed,
    )
}

/** The words of [text], lowercased, without punctuation: "Champs-Élysées" is "champs élysées". */
private fun landmarkWords(text: String): String =
    text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

/** Kinds of well-known places that are businesses: a shop, a place to eat, a clinic, a bank, an office, a hotel, a bar, a works. */
private val BUSINESS_KINDS = setOf("retail", "food", "health", "finance", "professional", "accommodation", "nightlife", "industry")

/**
 * A well-known place that is a business: every kind it has is one of [BUSINESS_KINDS] ("Walgreens" in Seattle,
 * "Starbucks" in West Drayton). Its name is a chain's as often as its own, so the landmark step neither names nor starts
 * it: a branch nearer (the area, the whole city, farther away) answers, or the name index for a name of its own.
 * "walgreens" with the map on Sonora is the one 48 km away, not Seattle's. The web's isBusiness and iOS's alike.
 */
internal fun isBusiness(place: uniffi.pingolin_mobile.CityResult): Boolean {
    val kinds = place.category.split(',').map { it.substringBefore(':') }.filter { it.isNotEmpty() }
    return kinds.isNotEmpty() && kinds.all { it in BUSINESS_KINDS }
}

/**
 * The well-known places [q] names. Distance from the map counts, so the nearer one wins unless the query names the town.
 * They are each that [namesLandmark] says it names outright, and each whose name, its own town's words aside, is what
 * was typed ("San Francisco Ferry Building" for "ferry building"); ordered by where they stand (CityResult.standing:
 * size against distance from the map, and home), not by how exactly the name matches, which would put
 * Auckland's "Ferry Building" first from Modesto. From Auckland, Auckland's. A query that names the town finds only that
 * town's ("ferry building auckland"). The web's namedLandmarks and iOS's alike.
 */
internal fun namedLandmarks(
    q: String,
    landmarks: List<uniffi.pingolin_mobile.CityResult>,
): List<uniffi.pingolin_mobile.CityResult> =
    landmarks.withIndex()
        .filter { (_, place) -> namesLandmark(q, place) || namedInItsTown(q, place) }
        .sortedWith(compareByDescending<IndexedValue<uniffi.pingolin_mobile.CityResult>> { it.value.standing }.thenBy { it.index })
        .map { it.value }

/** The place's name, its own town's words aside, is what was typed: "San Francisco Ferry Building" for "ferry building". */
internal fun namedInItsTown(q: String, place: uniffi.pingolin_mobile.CityResult): Boolean {
    val town = plainWords(place.admin1Name).split(' ').filter { it.isNotEmpty() }.toSet()
    if (town.isEmpty()) return false
    val typed = plainWords(q).split(' ').filter { it.isNotEmpty() }
    val rest = plainWords(place.name).split(' ').filter { it.isNotEmpty() && it !in town }
    return typed.isNotEmpty() && rest == typed
}

/**
 * [q] names the place outright: its name is what was typed, or the first words of it ("golden gate bridge san
 * francisco"); or the person is typing its name, two words or more and three letters into the last ("golden gate
 * bri"). Not a name the query is only the start of in whole words: "home depot" is the store, not the Home Depot
 * Center, and "starbucks modesto" is never a place called "Starbucks" anything.
 */
internal fun namesLandmark(q: String, place: uniffi.pingolin_mobile.CityResult): Boolean {
    if (place.called || place.matchRank <= 1u) return true
    val typed = landmarkWords(q)
    val words = typed.split(' ')
    if (words.size < 2 || words.last().length < 3) return false
    return listOf(place.name, place.asciiName).map(::landmarkWords).any { name ->
        name.length > typed.length && name.startsWith(typed) && name[typed.length] != ' '
    }
}

/** The place's name starts with what was typed, in whole words or not: "golden gate", Golden Gate Park. */
internal fun startsLandmark(q: String, place: uniffi.pingolin_mobile.CityResult): Boolean {
    if (namesLandmark(q, place)) return true
    val typed = landmarkWords(q)
    return listOf(place.name, place.asciiName).map(::landmarkWords).any { it.startsWith(typed) }
}

/** A well-known place as a place row: its name, and the town it is in. */
private fun uniffi.pingolin_mobile.CityResult.asPlaceRow() = uniffi.pingolin_mobile.GeocodingResult(
    text = if (admin1Name.isNotBlank()) "$name, $admin1Name" else name,
    lat = lat,
    lng = lng,
    resultType = "poi",
    confidence = 1.0,
    name = name,
    city = admin1Name.ifBlank { null },
    state = null,
    postcode = null,
    country = countryCode,
    address = null,
)

/**
 * Expand-to-city: resolve the city at (focusLat, focusLng) and load its entire
 * tile set, then search across them. Precise path = reverse-geocode the center →
 * city name → cities-tier `tile_ids` (the cells the city occupies). Fallback
 * when no city resolves (rural/unincorporated) = the focus cell + 8 neighbors,
 * which over-covers any locality. Reuses the existing tile-load primitives, so
 * the enriched POI tiles ride along (ensureTileLoadedById loads the pois/ tile).
 * The city's own cell is loaded too, and on a miss the eight around it, as the
 * comma path loads them (loadTownCell, loadTownNeighbours): the tile_ids leave
 * out a split cell, so without it "all of Cupertino" would never search 9q9h,
 * the cell the town is in.
 */
private suspend fun GeocodingRepository.cityWideSearch(
    q: String,
    limit: Int,
    focusLat: Double,
    focusLng: Double,
    onProgress: ((SmartSearchScope?) -> Unit)?,
    mayDownload: Boolean = true,
): SmartSearchResult {
    if (!mayDownload) return cityWideOnPhone(q, limit, focusLat, focusLng)
    var scope: SmartSearchScope? = null
    // The city's own cells, at any precision, which keep results inside the city.
    var scopeTiles: Set<String>? = null
    var townCell: String? = null
    var town: uniffi.pingolin_mobile.CityResult? = null
    val cityName = catching { reverseGeocode(focusLat, focusLng) }
        .getOrNull()?.city?.takeIf { it.isNotBlank() }
    if (cityName != null) {
        // The nearest town called that, whatever its size: it is the one on screen.
        val towns = catching { searchCities(cityName, limit = 6, focusLat = focusLat, focusLng = focusLng, typing = false) }
            .getOrDefault(emptyList())
        val top = towns.filter { it.called }.ifEmpty { towns }
            .minByOrNull { haversineKm(it.lat, it.lng, focusLat, focusLng) }
        if (top != null) {
            val cityScope = SmartSearchScope(top.name, top.admin1, top.countryCode, top.admin1Name)
            onProgress?.invoke(cityScope)
            town = top
            coroutineScope {
                // The town's own cell beside its index tiles, as the comma path loads them.
                val ownCell = async { loadTownCell(top.lat, top.lng, top.tileId) }
                if (top.tileIds.isNotEmpty()) {
                    catching { ensureTilesLoadedByIds(top.tileIds) }
                }
                townCell = ownCell.await()
            }
            val cells = setOfNotNull(townCell) + top.tileIds.toSet()
            if (cells.isNotEmpty()) {
                scope = cityScope
                scopeTiles = cells
            }
        }
    }
    if (scope == null) {
        // No resolvable city (rural/unincorporated): load the focus cell + 8
        // neighbors, which over-covers any locality. Generic "your area" label.
        scope = nearbyAreaScope()
        onProgress?.invoke(scope)
        catching { ensureTileAndNeighborsLoaded(focusLat, focusLng) }
    }
    // Drop a (possibly mistyped) trailing city hint for the local search.
    val local = q.substringBefore(",").trim().ifBlank { q }
    // As many rows as the comma path asks for, from the city's own cells (searchIn) when it has them.
    suspend fun inCity(cells: Set<String>?) = catching {
        if (cells.isNullOrEmpty()) search(local, TOWN_ROWS, focusLat, focusLng) else searchIn(local, TOWN_ROWS, focusLat, focusLng, cells)
    }.getOrDefault(emptyList())
    var hits = inCity(scopeTiles)
    // search() is global over every loaded tile, so a "whole city" search would
    // otherwise surface same-name hits from unrelated regions that happen to be
    // loaded for other map markers (e.g. circle members in another state) under
    // this city's header. Restrict to the city's own cells: a hit is in-city iff
    // it lies in one of the cells we loaded (the tile_ids and the town's own, by
    // a prefix test: a split cell's child is a precision-5 id). Empty is then a
    // truthful "nothing in this city" rather than cross-region noise. The rural
    // neighbor fallback has no tile set, so it keeps proximity ranking
    // unfiltered.
    val tiles = scopeTiles
    var inScope = if (tiles != null) {
        hits.filter { inCells(it.lat, it.lng, tiles) }
    } else {
        hits
    }
    // A miss in the city's own cell and its tiles: the eight around its own, as the comma path widens.
    val own = townCell
    val point = town
    if (inScope.isEmpty() && tiles != null && own != null && point != null) {
        val around = loadTownNeighbours(own, point.lat, point.lng)
        if (around.isNotEmpty()) {
            val wider = tiles + around
            hits = inCity(wider)
            inScope = hits.filter { inCells(it.lat, it.lng, wider) }
        }
    }
    onProgress?.invoke(null)
    return SmartSearchResult(
        addresses = rankPlaces(inScope, focusLat, focusLng, deviceCountry(), local).take(limit),
        cities = emptyList(),
        scopedTo = scope,
    )
}

/**
 * The whole city on a metered network, as iOS searches it there: only what is on the phone, nothing fetched (a load
 * fetches a stale copy or a missing places file). The city's cells and the eight beside the town's own that are on the
 * phone are searched; [SmartSearchResult.moreToDownload] says that some are not, and the sheet offers them on a tap.
 * With the cell under the map not on the phone there is no city to search: nothing, and more to download.
 */
private suspend fun GeocodingRepository.cityWideOnPhone(
    q: String,
    limit: Int,
    focusLat: Double,
    focusLng: Double,
): SmartSearchResult {
    val onPhone = catching { tilesOnPhone() }.getOrDefault(emptySet())
    if (!cellOnPhone(geohash4(focusLat, focusLng), onPhone)) {
        return SmartSearchResult(addresses = emptyList(), cities = emptyList(), scopedTo = null, moreToDownload = true)
    }
    val cityName = catching { reverseGeocode(focusLat, focusLng) }.getOrNull()?.city?.takeIf { it.isNotBlank() }
    val towns = if (cityName == null) emptyList() else {
        catching { searchCities(cityName, limit = 6, focusLat = focusLat, focusLng = focusLng, typing = false) }.getOrDefault(emptyList())
    }
    val top = towns.filter { it.called }.ifEmpty { towns }.minByOrNull { haversineKm(it.lat, it.lng, focusLat, focusLng) }
        ?: return SmartSearchResult(addresses = emptyList(), cities = emptyList(), scopedTo = null, moreToDownload = true)
    val scope = SmartSearchScope(top.name, top.admin1, top.countryCode, top.admin1Name)
    val townTile = listOf(4, 5, 3).map { geohash(top.lat, top.lng, it) }.firstOrNull { it in onPhone }
    val cityCells = (top.tileIds + listOfNotNull(townTile)).filter { cellOnPhone(it, onPhone) }.toSet()
    val missing = top.tileIds.any { !cellOnPhone(it, onPhone) } || townTile == null
    val local = q.substringBefore(",").trim().ifBlank { q }
    suspend fun inCity(cells: Set<String>) = if (cells.isEmpty()) emptyList() else {
        catching { searchIn(local, TOWN_ROWS, focusLat, focusLng, cells) }.getOrDefault(emptyList()).filter { inCells(it.lat, it.lng, cells) }
    }
    var rows = inCity(cityCells)
    if (rows.isEmpty() && townTile != null) {
        val beside = geohashNeighbours(townTile).filter { it in onPhone }.toSet()
        if (beside.isNotEmpty()) rows = inCity(cityCells + beside)
    }
    return SmartSearchResult(
        addresses = rankPlaces(rows, focusLat, focusLng, deviceCountry(), local).take(limit),
        cities = emptyList(),
        scopedTo = scope,
        moreToDownload = missing,
    )
}

/** Cell [id] is on the phone: its own tile, or a tile it was split into (`<id><c>`). */
internal fun cellOnPhone(id: String, onPhone: Set<String>): Boolean =
    id in onPhone || onPhone.any { it.length == id.length + 1 && it.startsWith(id) }

/**
 * Does the whole-city search follow the map-view answer [first] by itself? Not after a city the query named (the person
 * chose where to look), and not without a map to search around. iOS's SmartSearch.widens.
 */
internal fun widens(first: SmartSearchResult, hasFocus: Boolean): Boolean =
    hasFocus && (first.scopedTo == null || first.scopedTo.nearby)

/**
 * The map-view answer and the whole-city one as one list: every row once, ranked again around the focus, the first
 * answer's towns kept. The city heads the list only when the wider search added rows. iOS's SmartSearch.widened.
 */
internal fun widened(
    first: SmartSearchResult,
    wide: SmartSearchResult,
    limit: Int,
    focusLat: Double,
    focusLng: Double,
    query: String,
): SmartSearchResult {
    val seen = HashSet<String>()
    val key = { r: GeocodingResult -> "${r.text}|${Math.round(r.lat * 100_000)}|${Math.round(r.lng * 100_000)}" }
    val rows = (first.addresses + wide.addresses).filter { seen.add(key(it)) }
    val added = rows.size > first.addresses.size
    return first.copy(
        addresses = if (added) rankPlaces(rows, focusLat, focusLng, deviceCountry(), query).take(limit) else first.addresses,
        scopedTo = if (added) wide.scopedTo ?: first.scopedTo else first.scopedTo,
        moreToDownload = wide.moreToDownload,
        namedTownMissed = first.namedTownMissed || wide.namedTownMissed,
    )
}

/**
 * Whether a search that found nothing looks farther away: the query does not start
 * with a digit (an address), no town it names was searched and missed, and there is a map to search around.
 */
internal fun looksFarther(q: String, result: SmartSearchResult, hasFocus: Boolean): Boolean =
    hasFocus && result.addresses.isEmpty() && result.cities.isEmpty() && !result.namedTownMissed &&
        q.trim().firstOrNull()?.isAsciiDigit() != true

/** What the farther-away step downloads by itself on an unmetered network, both rings together. */
internal const val FARTHER_BYTES = 8_000_000L

/**
 * The farther-away step: the place files of rings 2 and 3 of tiles around the map, ring 2
 * first, ring 3 only when ring 2 found nothing, on one budget ([FARTHER_BYTES]) by itself, or on [asked] (a tap on a
 * metered network) with no part over [METERED_AREA_BYTES]. The area's tile is first marked as used, as a search of it
 * marks it, so that the rings close older files first. The rows ranked as the area's are. The web's searchFarther and
 * iOS's alike.
 */
suspend fun GeocodingRepository.fartherSearch(
    q: String,
    limit: Int,
    focusLat: Double,
    focusLng: Double,
    asked: Boolean,
): List<GeocodingResult> {
    val rings = catching { fartherRings(focusLat, focusLng) }.getOrDefault(emptyList())
    if (rings.all { it.isEmpty() }) return emptyList()
    catching { if (asked) ensureTileForCoordsLoadedWithin(focusLat, focusLng, METERED_AREA_BYTES) else ensureTileForCoordsLoaded(focusLat, focusLng) }
    var left = FARTHER_BYTES
    for (ring in rings) {
        if (ring.isEmpty() || (!asked && left <= 0)) continue
        val (loaded, spent) = catching {
            ensurePlaceTilesLoadedWithin(ring, partCap = if (asked) METERED_AREA_BYTES else null, total = if (asked) null else left)
        }.getOrDefault(emptyList<String>() to 0L)
        left -= spent
        if (loaded.isEmpty()) continue
        val rows = catching { searchIn(q, TOWN_ROWS, focusLat, focusLng, loaded.toSet()) }.getOrDefault(emptyList())
            .filter { inCells(it.lat, it.lng, loaded.toSet()) }
        if (rows.isNotEmpty()) return rankPlaces(rows, focusLat, focusLng, deviceCountry(), q).take(limit)
    }
    return emptyList()
}

private const val GEOHASH_BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

/** Encode (lat,lng) to a precision-4 geohash, the on-device tile granularity,
 * for testing whether a result falls inside a scope's tile set (its cells). */
internal fun geohash4(lat: Double, lng: Double): String = geohash(lat, lng, 4)

/**
 * Whether (lat, lng) lies in one of [cells], tile ids at whatever precision the manifest holds them: 4,
 * a split cell's child at 5 (Cupertino's "9q9hr"), a collapsed parent at 3. A point is in a cell when
 * its own geohash begins with the cell's id; an equality test against `geohash4(...)` never matches a
 * precision-5 id, and would throw away rows in a split cell even when that cell is loaded.
 */
internal fun inCells(lat: Double, lng: Double, cells: Set<String>): Boolean {
    val longest = cells.maxOfOrNull { it.length } ?: return false
    val hash = geohash(lat, lng, longest)
    return cells.any { it.isNotEmpty() && hash.startsWith(it) }
}

/** The centre of geohash cell [hash], as (lat, lng). */
internal fun geohashCentre(hash: String): Pair<Double, Double> {
    var latMin = -90.0
    var latMax = 90.0
    var lngMin = -180.0
    var lngMax = 180.0
    var even = true
    for (c in hash) {
        val value = GEOHASH_BASE32.indexOf(c)
        require(value >= 0) { "not a geohash: $hash" }
        for (bit in 4 downTo 0) {
            val on = (value shr bit) and 1 == 1
            if (even) {
                val mid = (lngMin + lngMax) / 2
                if (on) lngMin = mid else lngMax = mid
            } else {
                val mid = (latMin + latMax) / 2
                if (on) latMin = mid else latMax = mid
            }
            even = !even
        }
    }
    return (latMin + latMax) / 2 to (lngMin + lngMax) / 2
}

/**
 * The eight cells around [hash], at its own precision: its centre moved by one cell's height and width in
 * each direction, across the antimeridian, and clamped at the poles (where fewer than eight are distinct).
 */
internal fun geohashNeighbours(hash: String): List<String> {
    val (lat, lng) = geohashCentre(hash)
    val bits = hash.length * 5
    val latCell = 180.0 / (1L shl (bits / 2))
    val lngCell = 360.0 / (1L shl ((bits + 1) / 2))
    val out = LinkedHashSet<String>()
    for (dLat in -1..1) {
        for (dLng in -1..1) {
            if (dLat == 0 && dLng == 0) continue
            val nLat = (lat + dLat * latCell).coerceIn(-90.0, 90.0)
            var nLng = lng + dLng * lngCell
            if (nLng >= 180.0) nLng -= 360.0
            if (nLng < -180.0) nLng += 360.0
            out += geohash(nLat, nLng, hash.length)
        }
    }
    out -= hash
    return out.toList()
}

/** Encode (lat,lng) to a geohash of [precision] characters. */
internal fun geohash(lat: Double, lng: Double, precision: Int): String {
    var latMin = -90.0
    var latMax = 90.0
    var lngMin = -180.0
    var lngMax = 180.0
    val sb = StringBuilder(precision)
    var even = true
    var bit = 0
    var ch = 0
    while (sb.length < precision) {
        if (even) {
            val mid = (lngMin + lngMax) / 2
            if (lng >= mid) { ch = ch or (1 shl (4 - bit)); lngMin = mid } else { lngMax = mid }
        } else {
            val mid = (latMin + latMax) / 2
            if (lat >= mid) { ch = ch or (1 shl (4 - bit)); latMin = mid } else { latMax = mid }
        }
        even = !even
        if (bit < 4) {
            bit++
        } else {
            sb.append(GEOHASH_BASE32[ch])
            bit = 0
            ch = 0
        }
    }
    return sb.toString()
}

/**
 * A town's own cell, loaded, by the id the manifest holds it under, or null. The cities
 * index's tile_ids leave out a split cell: Cupertino's are "9q95,9q9m", with no child of 9q9h,
 * where the town is; San Francisco's have no child of 9q8y. So the cell is resolved from the
 * town's point as the manifest's own lookup does (a split cell's child, a collapsed parent),
 * else its stored [tileId].
 */
internal suspend fun GeocodingRepository.loadTownCell(lat: Double, lng: Double, tileId: String): String? =
    loadManifestTileAt(lat, lng)
        ?: tileId.takeIf { it.isNotBlank() && catching { ensureTileLoadedById(it) }.getOrDefault(false) }

/**
 * The eight cells around a town's own [cell], loaded, at its own precision and each resolved from its
 * centre through the manifest as the cell was: San Francisco's 9q8yy has 1 Market Street beside it in
 * 9q8zn, Cupertino's 9q9hr has 21810 Stevens Creek Blvd in 9q9hq. [NEIGHBOUR_LOADS] at a time, as the
 * SDK loads a town's tiles, and started only within [windowMs], as iOS starts them within its step's
 * budget: each can be tens of MB, and the SDK has no byte budget for them. One that has started runs to
 * its end. Nearest the town's point ([lat], [lng]) first, so a slow network spends its window on the
 * likeliest cells. The ids that loaded, nearest first.
 */
internal suspend fun GeocodingRepository.loadTownNeighbours(
    cell: String,
    lat: Double,
    lng: Double,
    windowMs: Long = NEIGHBOUR_WINDOW_MS,
): Set<String> {
    val nearestFirst = geohashNeighbours(cell).sortedBy { neighbour ->
        val (cellLat, cellLng) = geohashCentre(neighbour)
        haversineKm(lat, lng, cellLat, cellLng)
    }
    val loaded = arrayOfNulls<String>(nearestFirst.size)
    coroutineScope {
        val window = launch { delay(windowMs) }
        val free = Semaphore(NEIGHBOUR_LOADS)
        // One loop starts them, each once a place is free, so they start nearest first.
        for ((i, neighbour) in nearestFirst.withIndex()) {
            free.acquire()
            if (!window.isActive) {
                free.release()
                break
            }
            launch {
                try {
                    val (cellLat, cellLng) = geohashCentre(neighbour)
                    loaded[i] = loadManifestTileAt(cellLat, cellLng)
                } finally {
                    free.release()
                }
            }
        }
        window.cancel()
    }
    return loaded.filterNotNull().toCollection(linkedSetOf())
}

/**
 * The manifest's tile at (lat, lng), loaded: tried at the base precision (4), then a split cell's
 * child (5), then a collapsed parent (3), the order the SDK's lookup uses. A precision the
 * manifest doesn't hold is a soft miss in ensureTileLoadedById, with nothing downloaded.
 */
private suspend fun GeocodingRepository.loadManifestTileAt(lat: Double, lng: Double): String? {
    for (precision in listOf(4, 5, 3)) {
        val id = geohash(lat, lng, precision)
        if (catching { ensureTileLoadedById(id) }.getOrDefault(false)) return id
    }
    return null
}

/**
 * Probe the focused map area for a POI matching [q]. Loads the single
 * precision-4 tile under the focus point (callers gate this to unmetered
 * networks; one such tile can be tens of MB) and searches it, dropping any
 * trailing comma hint first. Returns:
 *   - `null`: the tile couldn't be loaded (already resident, or a network
 *               failure) so there's nothing new to search; and
 *   - a list: the proximity-ranked local hits, possibly empty.
 * The null-vs-empty distinction lets callers tell "didn't look" from "looked,
 * found nothing" (only the latter earns a scope-aware empty state).
 *
 * [area] clamps the hits the same way the direct path is clamped. A
 * precision-4 tile is ~39×19.5 km, so without it this "current area" probe
 * would return something 30 km off the side of the screen.
 */
private suspend fun GeocodingRepository.probeFocusAreaForPoi(
    q: String,
    focusLat: Double,
    focusLng: Double,
    limit: Int,
    area: SearchArea?,
    onProgress: ((SmartSearchScope?) -> Unit)?,
    maxBytes: Long? = null,
): List<GeocodingResult>? {
    onProgress?.invoke(nearbyAreaScope())
    val loaded = catching {
        if (maxBytes == null) ensureTileForCoordsLoaded(focusLat, focusLng) else ensureTileForCoordsLoadedWithin(focusLat, focusLng, maxBytes)
    }.getOrDefault(false)
    onProgress?.invoke(null)
    if (!loaded) return null
    val local = q.substringBefore(",").trim().ifBlank { q }
    val near = catching { search(local, limit * 3, focusLat, focusLng) }.getOrDefault(emptyList())
    val onScreen = if (area == null) near else near.filter { area.contains(it.lat, it.lng) }
    return rankPlaces(onScreen, focusLat, focusLng, deviceCountry(), local).take(limit)
}

/**
 * The cells the worldwide name index names for [q] (at most [NAMED_CELLS]), loaded and searched: for a query that names
 * no town and finds nothing on the map. On a metered network a part loads only within [METERED_AREA_BYTES], as the area
 * on the map does. A postcode alone ([looksLikePostcode]) is its area, the middle of its addresses, when they hold it.
 */
private suspend fun GeocodingRepository.searchNamedCells(
    q: String,
    limit: Int,
    focusLat: Double?,
    focusLng: Double?,
    allowMeteredTileLoad: Boolean,
): List<GeocodingResult> {
    val cells = catching { nameIndexCells(q, focusLat, focusLng, NAMED_CELLS) }.getOrDefault(emptyList())
    if (cells.isEmpty()) return emptyList()
    val cap = meteredLimit(allowMeteredTileLoad)
    catching { if (cap == null) ensureTilesLoadedByIds(cells) else ensureTilesLoadedByIdsWithin(cells, cap) }
    if (looksLikePostcode(q)) {
        catching { postcodeArea(q, cells) }.getOrNull()?.let { return listOf(it) }
    }
    val rows = catching { searchIn(q, TOWN_ROWS, focusLat, focusLng, cells.toSet()) }.getOrDefault(emptyList())
    // Ranked as a town's rows are ([rankScopedResults]: postcode, how well known, the SDK's confidence, how much of a name
    // the words cover, then the nearest the map, or the first cell without one).
    val (lat, lng) = if (focusLat != null && focusLng != null) focusLat to focusLng else geohashCentre(cells.first())
    return rankScopedResults(rows, q, lat, lng).take(limit)
}

/**
 * Whether [q] could be a postcode alone ("94133", "SW1A 2AA", "1010 AB"): one or two words, 3 to 10 letters and digits
 * (a dash aside), a digit among them. [GeocodingRepository.postcodeArea] then places it, or finds no such postcode.
 */
internal fun looksLikePostcode(q: String): Boolean {
    val parts = words(q.trim())
    val joined = parts.joinToString("").replace("-", "")
    return parts.size in 1..2 && joined.length in 3..10 &&
        joined.all { it.isAsciiDigit() || it in 'a'..'z' || it in 'A'..'Z' } && joined.any { it.isAsciiDigit() }
}

/**
 * The readings that make the words around a town an address in it: after a comma, a road type or a house number, and
 * the last of three or more parts. A miss in such a town keeps the name index out ([smartSearch]); one read from where a
 * word stands (plain, leading, guess) does not. The web's ADDRESS_IN_TOWN and iOS's addressInTown.
 */
internal val ADDRESS_IN_TOWN = setOf(HintKind.MARKED, HintKind.NUMBERED, HintKind.LAST)

/** How many of the cells the name index names a search loads, as the shared name-index rule says. */
internal const val NAMED_CELLS = 3

/**
 * The device's region, for [rankPlaces]' home-country bonus.
 *
 * Read here rather than passed in so every ranking site in this file uses the
 * same signal.
 */
private fun deviceCountry(): String? = java.util.Locale.getDefault().country

// Ranking goes through rankPlaces at every site, so every row gets the same
// policy. Sorting purely by distance would undo its match-quality
// tiering: a nearer row whose name answers nothing ("Mark's Hot Dogs" at 80
// km) would climb back over the row the user actually searched for ("Pink's
// Hot Dogs" at 420 km).

/**
 * How large a part of the area on the map (its area file, its places file) a search on a metered network downloads.
 * There the files come as compact cells: in fourteen dense cities an area cell is at most 0.66 MB and a places cell
 * mostly under 2 MB, against 1.1 to 2.5 MB for an area file. A few unsplit cells are larger (Mexico City's 6.07 MB,
 * Istanbul's 5.24 MB) and wait for Wi-Fi, as every cell did before.
 */
internal const val METERED_AREA_BYTES = 2_000_000L

/** No limit where tiles may be downloaded, else [METERED_AREA_BYTES]. */
private fun meteredLimit(allowMeteredTileLoad: Boolean): Long? = if (allowMeteredTileLoad) null else METERED_AREA_BYTES

/** Radius around the map center treated as "the current area". A precision-4
 *  geocoding tile is ~39×19.5 km, so this comfortably covers the tile/city the
 *  user is looking at while still excluding hits from a different
 *  cached region. */
private const val IN_AREA_RADIUS_KM = 40.0

/**
 * Rows asked of search() for a town's cells, after a comma or for the whole city. search() is global
 * over every loaded tile and cuts by confidence before the town's filter, so with more of the town's
 * cells searched, a chain's stores elsewhere could fill a short list.
 */
private const val TOWN_ROWS = 100

/**
 * How long a miss in a town's own cell may spend widening to the eight around it (loadTownNeighbours):
 * iOS's window for the same eight, within its step's 20 s budget. Each can be tens of MB, on cellular as
 * often as not, and only the widening on a miss spends it.
 */
private const val NEIGHBOUR_WINDOW_MS = 10_000L

/** Neighbour cells loaded at once by [loadTownNeighbours]: the SDK's LOAD_WORKERS. */
private const val NEIGHBOUR_LOADS = 4

/** The "In this area" scope, used by the current-city fallback and by the
 *  direct path for hits inside the map viewport. Deliberately "this" and not
 *  "your": the map is wherever the user panned it, which is often nowhere
 *  near them. */
private fun nearbyAreaScope() =
    SmartSearchScope(name = "this area", admin1 = "", countryCode = "", nearby = true)

/** "In your area" when the nearest (already proximity-ranked) hit sits within
 *  the current tile/city of the focus point; null otherwise (no focus, or the
 *  nearest hit is a far cross-region cached result → generic "Cached areas"). */
private fun currentAreaScope(
    rows: List<uniffi.pingolin_mobile.GeocodingResult>,
    lat: Double?,
    lng: Double?,
): SmartSearchScope? {
    if (lat == null || lng == null) return null
    val nearest = rows.firstOrNull() ?: return null
    return if (haversineKm(nearest.lat, nearest.lng, lat, lng) <= IN_AREA_RADIUS_KM) {
        nearbyAreaScope()
    } else {
        null
    }
}

private val POSTCODE_REGEX = Regex("""^\d{3,}(?:-\d+)?$""")

/**
 * A town's rows in the order other geocoders give: how well they match (a postcode typed and carried, then the SDK's
 * confidence: an address that starts with the house number typed, a row on the street the words name, a place before
 * an address), how well known the place is ([known]: the landmark lists' popularity), then nearness to the town's
 * point. With nearness alone after the postcode, "sacramento capitol" would put the Capitol Plaza Building before
 * the California State Capitol. A well-known place the rows lack is added as a row of its own.
 */
internal fun rankScopedResults(
    rows: List<uniffi.pingolin_mobile.GeocodingResult>,
    query: String,
    scopeLat: Double,
    scopeLng: Double,
    known: List<uniffi.pingolin_mobile.CityResult> = emptyList(),
    town: String = "",
    // The words that name the place, when the query also names a town ("micke grove" of "micke grove lodi").
    name: String = query,
): List<uniffi.pingolin_mobile.GeocodingResult> {
    val queryPostcode = extractPostcode(query)
    fun isPlace(row: uniffi.pingolin_mobile.GeocodingResult, place: uniffi.pingolin_mobile.CityResult) =
        haversineKm(row.lat, row.lng, place.lat, place.lng) <= SAME_PLACE_KM &&
            sameName(row.name ?: row.text.substringBefore(','), place.name)
    val counted = known.filter { countsAsKnown(it, query, town) }
    val all = rows + counted.filter { place -> rows.none { isPlace(it, place) } }.map { it.asPlaceRow() }
    val popularity = all.map { row -> counted.filter { isPlace(row, it) }.maxOfOrNull { it.population } ?: -1L }
    val coverage = all.map { row -> nameCoverage(row.name ?: row.text.substringBefore(','), query, name) }
    // A place whose name starts with the words, before addresses on a road named after it; not a station or a stop named
    // after the place, which is not it.
    val leads = placesLead(name)
    val starts = all.map { row -> leads && startsWithWords(row, name) && known.none { isPlace(row, it) && isStop(it) } }
    val ranked = all.indices.sortedWith(
        compareByDescending<Int> { i -> queryPostcode != null && all[i].postcode == queryPostcode }
            .thenByDescending { i -> popularity[i] }
            .thenByDescending { i -> starts[i] }
            .thenByDescending { i -> all[i].confidence }
            .thenByDescending { i -> coverage[i] }
            .thenBy { i -> haversineKm(all[i].lat, all[i].lng, scopeLat, scopeLng) },
    )
    // One row a well-known place: the Champs-Élysées - Clemenceau station came three times, once an entrance.
    val shown = mutableSetOf<Long>()
    val kept = ranked.filter { i -> known.filter { isPlace(all[i], it) }.maxByOrNull { it.population }?.let { shown.add(it.geonameId) } ?: true }
        .map { all[it] }
    return oneRowPerRoad(kept, name)
}

/** A well-known place that is a station or a stop: named after a place, it is not that place. */
private fun isStop(place: uniffi.pingolin_mobile.CityResult): Boolean =
    place.category.split(',').any { it == "transport:station" || it == "transport:bus" }

/**
 * Whether the words of [query] are what a place is called rather than an address: no house number typed (no word that
 * starts with a digit) and not a road ("main street", "10th st"). Then a place whose name starts with them
 * ([startsWithWords]) comes before addresses on a road named after it in [rankScopedResults]: "micke grove" is Micke
 * Grove Park, not 11063 Micke Grove Road. The web's placesLead and iOS's alike.
 */
internal fun placesLead(query: String): Boolean {
    val words = plainWords(query).split(' ').filter { it.isNotEmpty() }
    return words.isNotEmpty() && words.none { it[0].isAsciiDigit() } && words.last() !in ROAD_TYPES
}

/**
 * [row] is a place whose name starts with the words of [query]: "Micke Grove Park" for "micke grove", not "Mickey's
 * Grove". Each word whole but the last, which may still be being typed ("micke grov").
 */
internal fun startsWithWords(row: uniffi.pingolin_mobile.GeocodingResult, query: String): Boolean {
    if (row.resultType != "poi") return false
    val typed = plainWords(query).split(' ').filter { it.isNotEmpty() }
    val name = plainWords(row.name ?: row.text.substringBefore(',')).split(' ').filter { it.isNotEmpty() }
    if (typed.isEmpty() || typed.size > name.size) return false
    return typed.indices.all { i -> typed[i] == name[i] || (i == typed.lastIndex && typed[i].length >= 3 && name[i].startsWith(typed[i])) }
}

/**
 * [rows] with one house number a road, the first ranked, when no house number is typed: eight house numbers on North
 * Micke Grove Road are one row. Places, addresses without a number, and the rows of a query with a number stay as they
 * are. The web's and iOS's alike.
 */
internal fun oneRowPerRoad(rows: List<uniffi.pingolin_mobile.GeocodingResult>, query: String): List<uniffi.pingolin_mobile.GeocodingResult> {
    val words = plainWords(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty() || words.any { it[0].isAsciiDigit() }) return rows
    val seen = mutableSetOf<String>()
    return rows.filter { row ->
        val line = plainWords(row.text.substringBefore(',')).split(' ').filter { it.isNotEmpty() }
        if (row.resultType != "address" || line.firstOrNull()?.firstOrNull()?.isAsciiDigit() != true) return@filter true
        seen.add(line.dropWhile { it[0].isAsciiDigit() }.joinToString(" ") + "|" + plainWords(row.city.orEmpty()))
    }
}

/**
 * Whether [place] counts as well known in a town's ranking ([rankScopedResults]). A station is named after a place,
 * and is not it (its list's category, `transport:station` or `transport:bus`): it counts only when the query names it
 * outright, the town's name aside ("gare du nord paris" is Paris Gare du Nord). "champs elysees paris" put the
 * Champs-Élysées - Clemenceau station, named after the avenue, before the avenue, where Photon answers the avenue,
 * Nominatim the Champs-Élysées and Pelias puts the station third. An airport counts as any place.
 */
internal fun countsAsKnown(place: uniffi.pingolin_mobile.CityResult, query: String, town: String): Boolean {
    if (!isStop(place)) return true
    val typed = plainWords(query).split(' ').toSet()
    val townWords = plainWords(town).split(' ').toSet()
    return plainWords(place.name).split(' ').filter { it.isNotEmpty() && it !in townWords }.all { it in typed }
}

/**
 * How much of [name] the query's words cover: each of its words one of them is, or begins ("costc" begins "costco").
 * Among rows that match as well, at one place, the one named as typed first: "costc sacramento" put Costco Tire
 * Service Center and Costco Pharmacy before Costco, all at 1600 Expo Parkway. A street type or a number in the name
 * counts for nothing: "F St + 10th St", a crossing, came before "921 10th Street" for "10th st sacramento".
 */
internal fun nameCoverage(name: String, query: String, typing: String = query): Double {
    val words = plainWords(name).split(' ').filter { it.isNotEmpty() && it !in STREET_SUFFIXES && !it.all(Char::isDigit) }
    if (words.isEmpty()) return 0.0
    val typed = plainWords(query).split(' ').filter { it.isNotEmpty() }
    // A word typed whole covers that word only: "micke" does not cover "Mickey's". The one that may still be being typed,
    // the last of [typing] (the words without the town: "costc" of "costc sacramento"), covers a word it starts.
    val partial = plainWords(typing).split(' ').lastOrNull { it.isNotEmpty() }
    return words.count { w -> typed.any { t -> t == w || (t == partial && t.length >= 3 && w.startsWith(t)) } }.toDouble() / words.size
}

/** How far apart a row and a well-known place may be and be one place. */
private const val SAME_PLACE_KM = 0.3

/** Two names of one place: one holds the other's words, accents and punctuation aside ("State Capitol"). */
private fun sameName(a: String, b: String): Boolean {
    val x = plainWords(a)
    val y = plainWords(b)
    return x.isNotEmpty() && y.isNotEmpty() && (" $x ".contains(" $y ") || " $y ".contains(" $x "))
}

/** [name] holds every word of [words], each as a word or the start of one. */
internal fun namesEveryWord(name: String, words: String): Boolean {
    val wanted = plainWords(words).split(' ').filter { it.isNotEmpty() }
    val have = plainWords(name).split(' ')
    return wanted.isNotEmpty() && wanted.all { w -> have.any { it.startsWith(w) } }
}

/** [place] lies in the town's [cells], or within its reach when they are not known. */
private fun inTownCells(place: uniffi.pingolin_mobile.CityResult, town: uniffi.pingolin_mobile.CityResult, cells: Set<String>?) =
    if (cells.isNullOrEmpty()) haversineKm(place.lat, place.lng, town.lat, town.lng) <= 15.0 else inCells(place.lat, place.lng, cells)

/** Lowercase words without accents or punctuation: "Champs-Élysées" is "champs elysees". */
private fun plainWords(text: String): String =
    java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

/**
 * [query] names a postcode as the SDK reads one (mobile-sdk tile_search.rs `words`): five digits after the first word,
 * which the rows the SDK returns must carry.
 */
internal fun namesPostcode(query: String): Boolean =
    query.split(Regex("[\\s,;/]+"))
        .map { it.filterNot { c -> c in "'’.#()\":*^" }.trim('-') }
        .filter { it.isNotEmpty() }
        .drop(1)
        .any { it.length == 5 && it.all { c -> c in '0'..'9' } }

private fun extractPostcode(query: String): String? {
    for (tok in query.split(Regex("[\\s,]+"))) {
        if (POSTCODE_REGEX.matches(tok)) return tok
    }
    return null
}

// haversineKm lives in CityRanking.kt, shared with the city ranker.
