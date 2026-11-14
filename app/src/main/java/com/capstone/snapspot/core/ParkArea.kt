/**
 * Park sizes for taste suggestions. Kakao files a playground and 서울숲 both as "도시근린공원", so a
 * walker who saved big parks got corner rest spots. The national city park table (공공데이터포털
 * 전국도시공원정보표준데이터, bundled as `city-parks.tsv`) has each park's area and kind; a Kakao park
 * that matches a row there is small or not by that row.
 *
 * The table has the parks the city and county offices manage. Seoul's own big parks (서울숲,
 * 보라매공원) and the Han river parks are not in it, so a park with no row is not taken as small;
 * the name words and Kakao's plain "공원" kind decide then.
 */
package com.capstone.snapspot.core

/** One row of the park table: its area in square meters and its kind ("근린공원", "어린이공원", …). */
data class CityPark(val name: String, val at: Coords, val area: Double, val kind: String)

/** Kinds that are small by law: playgrounds and pocket parks. */
private val SMALL_PARK_KINDS = setOf("어린이공원", "소공원")

/** Below this area a park is small, whatever its kind: Seoul's median park is about 1,500㎡, 서울숲 is 480,000㎡. */
const val SMALL_PARK_AREA = 3_000.0

/** A Kakao park and a table row with alike names match within this distance; their pins differ a little. */
private const val NAMED_MATCH_M = 250.0

/** With unlike names, only a row this close counts (the same park under another name). */
private const val NEAR_MATCH_M = 40.0

object ParkTable {
    private const val CELL = 0.01 // about 1 km

    /** Rows by grid cell, read once from the bundled table. */
    private val cells: Map<Pair<Int, Int>, List<CityPark>> by lazy {
        val text = ParkTable::class.java.getResourceAsStream("/city-parks.tsv")?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
        text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 5) return@mapNotNull null
            val lat = f[1].toDoubleOrNull() ?: return@mapNotNull null
            val lng = f[2].toDoubleOrNull() ?: return@mapNotNull null
            CityPark(f[0], Coords(lat, lng), f[3].toDoubleOrNull() ?: return@mapNotNull null, f[4])
        }.groupBy { cell(it.at) }
    }

    private fun cell(c: Coords) = Pair(Math.floor(c.latitude / CELL).toInt(), Math.floor(c.longitude / CELL).toInt())

    /** How many rows the table has (0 when the resource is missing). */
    val size: Int get() = cells.values.sumOf { it.size }

    /**
     * The table row for a park named [name] at [at]: the nearest row with an alike name within
     * [NAMED_MATCH_M], else any row within [NEAR_MATCH_M]. Null when the table does not have it.
     */
    fun match(name: String, at: Coords): CityPark? {
        val (r, c) = cell(at)
        val near = (r - 1..r + 1).flatMap { i -> (c - 1..c + 1).flatMap { j -> cells[i to j].orEmpty() } }
            .map { it to distanceMeters(at, it.at) }
        val key = parkKey(name)
        return near.filter { (p, d) -> d <= NAMED_MATCH_M && alike(key, parkKey(p.name)) }.minByOrNull { it.second }?.first
            ?: near.filter { it.second <= NEAR_MATCH_M }.minByOrNull { it.second }?.first
    }
}

/** A park name without spaces, brackets or the "공원" ending: "평화의 공원(난지)" → "평화의". */
internal fun parkKey(name: String): String =
    name.replace(Regex("\\(.*?\\)|\\s"), "").removeSuffix("공원").removeSuffix("근린").ifEmpty { name }

/** Words that make a different, smaller park out of a name: "오봉산어린이공원" is not "오봉산공원". */
private val SUB_PARK_WORDS = listOf("어린이", "소공원", "쌈지", "놀이터", "쉼터", "마당")

/**
 * The same park by name: equal keys, or one key inside the other when the extra part is not a word
 * for a smaller park and the shorter key is not too short to tell ("성수" is not "성수동구두테마").
 */
private fun alike(a: String, b: String): Boolean {
    if (a == b) return a.length >= 2
    val (short, long) = if (a.length <= b.length) a to b else b to a
    if (short.length < 3 || short !in long) return false
    val extra = long.replace(short, "")
    return SUB_PARK_WORDS.none { it in extra } && extra.length <= short.length
}

/** Whether a table row is small: a playground or pocket park, or under [SMALL_PARK_AREA]. */
fun CityPark.isSmall(): Boolean = kind in SMALL_PARK_KINDS || area < SMALL_PARK_AREA

/** Under this area a park is a corner, not a walk: not suggested at all. */
const val TINY_PARK_AREA = 1_500.0

/** A table row for a playground, pocket park or a park under [TINY_PARK_AREA]. */
fun CityPark.isTiny(): Boolean = kind in SMALL_PARK_KINDS || area < TINY_PARK_AREA

/** A park that has no table row but whose Kakao kind is the plain "공원", not "도시근린공원": often a rest spot. */
const val PLAIN_PARK = 0.8

/**
 * The share of its score a park suggestion keeps (1 for anything else). 0 drops it: a playground or
 * a corner plaza is never a walk, even when nothing else is near (the slot goes to another taste).
 * A park in the table is judged by its row, whatever its name says (어린이대공원 is big): tiny
 * ([isTiny]) is dropped, small ([isSmall]) keeps [SMALL_PARK]. Without a row the name words drop it
 * ([smallPark]), and Kakao's plain "공원" kind takes a little off.
 */
fun parkWeight(d: KakaoDoc, table: (String, Coords) -> CityPark? = ParkTable::match): Double {
    if ("공원" !in d.category_name) return 1.0
    val at = Coords(d.y.toDoubleOrNull() ?: return 1.0, d.x.toDoubleOrNull() ?: return 1.0)
    val row = table(d.place_name, at)
    if (row != null) return when { row.isTiny() -> 0.0; row.isSmall() -> SMALL_PARK; else -> 1.0 }
    if (smallPark(d)) return 0.0
    return if (categoryLevels(d.category_name).lastOrNull() == "공원") PLAIN_PARK else 1.0
}
