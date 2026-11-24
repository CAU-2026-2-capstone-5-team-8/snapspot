/** Saving screenshots shared from another app without opening SnapSpot, without Android. */
package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.findDuplicateCoupon
import com.capstone.snapspot.core.findDuplicatePlace
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Extracted
import com.capstone.snapspot.core.model.Place

/** Fills a draft with what reading its screenshot found. */
fun Draft.filledFrom(ex: Extracted, barcode: String?): Draft = copy(
    name = ex.name, address = ex.address, category = ex.category, note = ex.note,
    endDate = ex.endDate.orEmpty(), isPlace = ex.isPlace, kind = ex.kind, brand = ex.brand, benefit = ex.benefit,
    barcode = barcode.takeIf { ex.kind == "coupon" },
)

/** What a shared screenshot becomes once read in the background. */
sealed interface Quick {
    data class SaveCoupon(val coupon: Coupon) : Quick
    data class SavePlace(val place: Place) : Quick
    /** Already saved; `label` names the saved one. */
    data class Duplicate(val label: String) : Quick
    /** Needs the user: unread, no brand, or no confident map match. */
    data object Review : Quick
}

/**
 * Saves only what needs no choice: a coupon with a brand, or a place Kakao matched with confidence.
 * Anything else waits for the user in the add screen.
 */
fun quickDecision(d: Draft, id: String, now: Long, places: List<Place>, coupons: List<Coupon>): Quick {
    // Received places are always confirmed: the user picks which ones to take.
    if (d.readError != null || d.shared != null) return Quick.Review
    if (d.kind == "coupon") {
        val coupon = buildCoupon(d, id, now) ?: return Quick.Review
        findDuplicateCoupon(coupons, coupon.brand, coupon.benefit, coupon.expiresAt, coupon.barcode)
            ?.let { return Quick.Duplicate("${it.brand} ${it.benefit}") }
        return Quick.SaveCoupon(coupon)
    }
    if (!d.isPlace || d.matched == null) return Quick.Review
    val place = buildPlace(d, id, now) ?: return Quick.Review
    findDuplicatePlace(places, place.name, place.kakaoId, Coords(place.latitude, place.longitude))
        ?.let { return Quick.Duplicate(it.name) }
    return Quick.SavePlace(place)
}

/** The notification after a background save. `link` opens the one saved item, or the map for several. */
data class QuickNotice(val title: String, val body: String, val link: String)

fun quickNotice(results: List<Quick>): QuickNotice? {
    val coupons = results.filterIsInstance<Quick.SaveCoupon>().map { it.coupon }
    val places = results.filterIsInstance<Quick.SavePlace>().map { it.place }
    val dups = results.filterIsInstance<Quick.Duplicate>()
    val names = coupons.map { "${it.brand} ${it.benefit}" } + places.map { it.name }
    val skipped = "이미 저장된 ${dups.size}개는 건너뛰었어요".takeIf { dups.isNotEmpty() }
    if (names.isEmpty()) {
        if (dups.isEmpty()) return null
        return QuickNotice("이미 저장돼 있어요", dups.joinToString(" · ") { it.label }, "snapspot://map")
    }
    val parts = listOfNotNull(
        "기프티콘 ${coupons.size}장".takeIf { coupons.isNotEmpty() },
        "장소 ${places.size}곳".takeIf { places.isNotEmpty() },
    )
    val link = when {
        names.size > 1 -> "snapspot://map"
        coupons.isNotEmpty() -> "snapspot://coupon/${coupons[0].id}"
        else -> "snapspot://place/${places[0].id}"
    }
    val body = listOfNotNull(names.joinToString(" · "), skipped).joinToString("\n")
    return QuickNotice(parts.joinToString(", ") + "을 저장했어요", body, link)
}

/** Title and body for the pictures that wait for the user. [received]: all of them are QR codes of shared places. */
fun reviewNotice(count: Int, received: Boolean): Pair<String, String> =
    if (received) "공유받은 장소가 있어요" to "눌러서 저장할 곳을 골라 주세요."
    else "확인이 필요한 사진이 ${count}장 있어요" to "장소나 브랜드를 정하지 못했어요. 눌러서 확인해 주세요."

/** A copied image older than this is probably not meant for SnapSpot, so the paste pill stays hidden. */
const val CLIP_FRESH_MS = 30 * 60 * 1000L

/** Whether the home screen offers "복사한 이미지 넣기" for a clip copied at `copiedAt`. */
fun pasteableClip(isImage: Boolean, copiedAt: Long, now: Long): Boolean =
    isImage && now - copiedAt in 0..CLIP_FRESH_MS
