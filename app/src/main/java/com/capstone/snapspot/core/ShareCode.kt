/**
 * Saved places as a link small enough for one QR code, so two phones can hand places over without a server.
 * Only what the receiver needs to find and be alerted at the place goes in: no photo, no note, no gift card and
 * nothing about when the sender was there. Everything read back is checked, because anyone can make a QR code.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/** Places in one code. More makes the squares too small to photograph reliably (ShareCodeTest measures it). */
const val MAX_SHARE = 10

private const val VERSION = 1
private const val PREFIX = "snapspot://import?v="
private val LINK = Regex("""snapspot://import\?v=(\d{1,4})&d=([A-Za-z0-9_-]+)""")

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
    /** [course]: the places are in visiting order. */
    data class Places(val places: List<SharedPlace>, val course: Boolean) : ShareRead

    /** Made by a newer app. */
    data object TooNew : ShareRead

    /** A SnapSpot link, but cut off, changed or empty. */
    data object Broken : ShareRead
}

private val BREAKS = Regex("""[\t\r\n]+""")

private fun clean(s: String, max: Int) = s.replace(BREAKS, " ").trim().take(max)

/** The link for these places, in this order; at most [MAX_SHARE]. [course]: the order is the visiting order. */
fun shareLink(places: List<Place>, course: Boolean): String {
    val lines = places.take(MAX_SHARE).map { p ->
        listOf(
            clean(p.name, NAME_MAX), clean(p.address, ADDRESS_MAX), clean(p.category, CATEGORY_MAX),
            (p.latitude * COORD).roundToInt(), (p.longitude * COORD).roundToInt(), p.radius,
            p.endDate.orEmpty(), p.kakaoId.orEmpty(),
        ).joinToString("\t")
    }
    val body = (listOf(if (course) "c" else "p") + lines).joinToString("\n")
    return "$PREFIX$VERSION&d=${Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(body.toByteArray()))}"
}

/** Reads a SnapSpot link; null when [text] is not one (any other QR code or barcode). */
fun readShare(text: String): ShareRead? {
    if (!text.startsWith(PREFIX)) return null
    val m = LINK.matchEntire(text.trim()) ?: return ShareRead.Broken
    if (m.groupValues[1].toInt() > VERSION) return ShareRead.TooNew
    val body = runCatching { inflate(Base64.getUrlDecoder().decode(m.groupValues[2])) }.getOrNull() ?: return ShareRead.Broken
    val lines = body.split("\n")
    val places = lines.drop(1).take(MAX_SHARE).mapNotNull(::readPlace).distinct()
    if (lines[0] !in setOf("c", "p") || places.isEmpty()) return ShareRead.Broken
    return ShareRead.Places(places, course = lines[0] == "c")
}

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
    val d = Deflater(Deflater.BEST_COMPRESSION, true)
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

/** Null when the bytes are not a whole deflate stream or unpack to more than [MAX_BYTES]. */
private fun inflate(bytes: ByteArray): String? {
    val i = Inflater(true)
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
        return out.toString(Charsets.UTF_8.name())
    } finally {
        i.end()
    }
}
