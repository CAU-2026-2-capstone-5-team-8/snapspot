/**
 * Saved places as a link small enough for one QR code, so two phones can hand places over without a server.
 * Only what the receiver needs to find and be alerted at the place goes in: no photo, no note, no gift card and
 * nothing about when the sender was there. A course adds its times (core/CourseTimes.kt). Everything read back is
 * checked, because anyone can make a QR code.
 *
 * The link opens a page of the team's `course` repository, so a camera without SnapSpot shows the places too. They are
 * after the '#', which browsers do not send to a server. The page reads the same format: change both together.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/** Places one code holds at most; the page reads as many (its `MAX`). How many really fit depends on their names: [placesThatFit]. */
const val MAX_SHARE = 20

/**
 * Squares a side a share code may have. A photo is read at 1024px wide, and a code across half of it still gets 4 pixels
 * a square. Seongsu places fit about seventeen to a code (ShareCodeTest).
 */
const val QR_MAX_SIDE = 120

/** The code for [link] when it can still be read from a photo; null when it is larger, or too long for any code. */
fun shareQr(link: String): QrMatrix? = qrMatrix(link)?.takeIf { it.size <= QR_MAX_SIDE }

/** How many of [places], from the first, one code holds: at most [MAX_SHARE], and small enough to photograph. [link] makes the link for some of them. */
fun placesThatFit(places: List<Place>, link: (List<Place>) -> String): Int {
    var n = minOf(places.size, MAX_SHARE)
    while (n > 0 && shareQr(link(places.take(n))) == null) n--
    return n
}

/** Version 1 is a bare deflate stream; 2 adds a checksum, so a changed link is refused instead of read garbled. */
private const val VERSION = 2
private const val PAGE = "https://cau-2026-2-capstone-5-team-8.github.io/course/"

/** The page's "SnapSpot에서 열기", and the codes made before there was a page. */
private const val IMPORT = "snapspot://import"
private val PAGE_LINK = Regex(Regex.escape(PAGE) + """#(\d{1,4})\.([A-Za-z0-9_-]+)""")
private val IMPORT_LINK = Regex(Regex.escape(IMPORT) + """\?v=(\d{1,4})&d=([A-Za-z0-9_-]+)""")

/** Coordinates as whole numbers of 1e-5 degrees: about a meter. */
private const val COORD = 100_000.0

private const val NAME_MAX = 60
private const val ADDRESS_MAX = 100
private const val CATEGORY_MAX = 30

/** A code unpacks to far less; a crafted one that would unpack to more is refused. */
private const val MAX_BYTES = 16 * 1024

/** One place as received. Nothing is saved until the user confirms it. */
data class SharedPlace(
    val name: String,
    val address: String,
    val category: String,
    val latitude: Double,
    val longitude: Double,
    val radius: Int,
    val endDate: String?,
    val kakaoId: String?,
)

/** What a SnapSpot link holds. */
sealed interface ShareRead {
    /** [course]: the places are in visiting order. [times]: when the sender's course reaches each of them, if the code says. */
    data class Places(val places: List<SharedPlace>, val course: Boolean, val times: CourseTimes? = null) : ShareRead

    /** Made by a newer app. */
    data object TooNew : ShareRead

    /** A SnapSpot link, but cut off, changed or empty. */
    data object Broken : ShareRead
}

private val BREAKS = Regex("""[\t\r\n]+""")

private fun clean(s: String, max: Int) = s.replace(BREAKS, " ").trim().take(max)

/**
 * The link for these places, in this order; at most [MAX_SHARE]. [course]: the order is the visiting order, reached at
 * [times] (one per place) when they are known.
 */
fun shareLink(places: List<Place>, course: Boolean, times: CourseTimes? = null): String {
    val taken = places.take(MAX_SHARE)
    val timed = times?.takeIf { course && it.stops.size == taken.size }
    val head = listOfNotNull(
        if (course) "c" else "p",
        timed?.let { (it.startMinute / 60 * 100 + it.startMinute % 60).toString().padStart(4, '0') }, timed?.walkMinutes?.toString(),
    ).joinToString("\t")
    val lines = taken.mapIndexed { i, p ->
        val time = timed?.stops?.get(i)
        (listOf(
            clean(p.name, NAME_MAX), clean(p.address, ADDRESS_MAX), clean(p.category, CATEGORY_MAX),
            (p.latitude * COORD).roundToInt(), (p.longitude * COORD).roundToInt(), p.radius,
            p.endDate.orEmpty(), p.kakaoId.orEmpty(),
        ) + listOfNotNull(time?.after, time?.stay, time?.let(::mealCode))).joinToString("\t")
    }
    val body = (listOf(head) + lines).joinToString("\n")
    return "$PAGE#$VERSION.${Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(body.toByteArray()))}"
}

/** "l" lunch, "d" dinner; a capital when the order was changed for it. */
private val MEAL_CODES = mapOf("l" to "점심", "d" to "저녁")

private fun mealCode(t: StopTime): String {
    val code = MEAL_CODES.entries.firstOrNull { it.value == t.meal }?.key ?: return ""
    return if (t.moved) code.uppercase() else code
}

/** Reads a SnapSpot link; null when [text] is not one (any other QR code or barcode). */
fun readShare(text: String): ShareRead? {
    val link = when {
        text.startsWith(PAGE) -> PAGE_LINK
        text.startsWith(IMPORT) -> IMPORT_LINK
        else -> return null
    }
    val m = link.matchEntire(text.trim()) ?: return ShareRead.Broken
    val version = m.groupValues[1].toInt()
    if (version > VERSION) return ShareRead.TooNew
    val body = runCatching { inflate(Base64.getUrlDecoder().decode(m.groupValues[2]), checked = version > 1) }.getOrNull() ?: return ShareRead.Broken
    val lines = body.split("\n")
    val head = lines[0].split("\t")
    val read = lines.drop(1).take(MAX_SHARE).mapNotNull { line -> readPlace(line)?.let { it to readTime(line) } }.distinctBy { it.first }
    if (head[0] !in setOf("c", "p") || read.isEmpty()) return ShareRead.Broken
    val course = head[0] == "c"
    return ShareRead.Places(read.map { it.first }, course, if (course) courseTimesOf(head, read.map { it.second }) else null)
}

/**
 * Null unless the course's start and every place's time are there and possible: half a timetable says nothing. Each
 * place is reached after the one before it is left, and the last is left within a day, as [courseTimes] makes them.
 */
private fun courseTimesOf(head: List<String>, times: List<StopTime?>): CourseTimes? {
    val start = START.matchEntire(head.getOrElse(1) { "" })?.groupValues ?: return null
    val stops = times.filterNotNull()
    if (stops.size != times.size) return null
    if (stops.any { it.after + it.stay > COURSE_MAX_MIN }) return null
    if (stops.zipWithNext().any { (a, b) -> b.after < a.after + a.stay }) return null
    return CourseTimes(start[1].toInt() * 60 + start[2].toInt(), number(head.getOrNull(2), 1..COURSE_MAX_MIN), stops)
}

private fun readTime(line: String): StopTime? {
    val f = line.split("\t")
    val code = f.getOrElse(10) { "" }
    val meal = MEAL_CODES[code.lowercase()]
    return StopTime(
        after = number(f.getOrNull(8), 0..COURSE_MAX_MIN) ?: return null,
        stay = number(f.getOrNull(9), 0..STAY_MAX_MIN) ?: return null,
        meal = meal, moved = meal != null && code[0].isUpperCase(),
    )
}

private val START = Regex("""([01]\d|2[0-3])([0-5]\d)""")
private const val STAY_MAX_MIN = 600

private fun number(s: String?, range: IntRange): Int? = s?.takeIf { NUMBER.matches(it) }?.toInt()?.takeIf { it in range }

private val NUMBER = Regex("""\d{1,4}""")

/** A line that does not describe a place (no name, coordinates off the map) is dropped. */
private fun readPlace(line: String): SharedPlace? {
    val f = line.split("\t")
    if (f.size < 8) return null
    val name = clean(f[0], NAME_MAX).ifEmpty { return null }
    val lat = (f[3].toIntOrNull() ?: return null) / COORD
    val lng = (f[4].toIntOrNull() ?: return null) / COORD
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
    return SharedPlace(
        name = name,
        address = clean(f[1], ADDRESS_MAX),
        category = clean(f[2], CATEGORY_MAX).ifEmpty { "기타" },
        latitude = lat,
        longitude = lng,
        radius = f[5].toIntOrNull()?.takeIf { it in SHARE_RADIUS } ?: 200,
        endDate = f[6].takeIf { isDate(it) },
        kakaoId = f[7].takeIf { KAKAO_ID.matches(it) },
    )
}

private val SHARE_RADIUS = 100..500
private val KAKAO_ID = Regex("""\d{1,15}""")

/** The place to save. Its map page is worked out from the Kakao id: a code never carries an address to open. */
fun SharedPlace.toPlace(id: String, now: Long): Place = Place(
    id = id, name = name, address = address, category = category, note = "", endDate = endDate,
    latitude = latitude, longitude = longitude, radius = radius, imageUri = null,
    kakaoId = kakaoId, placeUrl = kakaoId?.let { "http://place.map.kakao.com/$it" }, createdAt = now,
)

/** The saved place this one would duplicate, if any (the same check saving makes). */
fun SharedPlace.savedIn(places: List<Place>): Place? = findDuplicatePlace(places, name, kakaoId, Coords(latitude, longitude))

private fun deflate(bytes: ByteArray): ByteArray {
    val d = Deflater(Deflater.BEST_COMPRESSION)
    try {
        d.setInput(bytes)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        return out.toByteArray()
    } finally {
        d.end()
    }
}

/** Null when the bytes are not exactly one whole stream or unpack to more than [MAX_BYTES]; a wrong checksum throws. */
private fun inflate(bytes: ByteArray, checked: Boolean): String? {
    val i = Inflater(!checked)
    try {
        i.setInput(bytes)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!i.finished()) {
            val n = i.inflate(buf)
            if (n == 0 && !i.finished()) return null
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) return null
        }
        if (i.remaining > 0) return null
        return out.toString(Charsets.UTF_8.name())
    } finally {
        i.end()
    }
}
