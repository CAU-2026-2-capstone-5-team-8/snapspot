/**
 * How alike two Kakao kinds under the same parent are, from a table made once on a PC
 * (taste-kinds.tsv, sim/TasteKinds.kt): Gemini embeddings of the kind names, compared by cosine.
 * Kakao files 곰탕, 국밥 and a barbecue place all as "음식점 > 한식 > …", so by levels alone they
 * are equally far from a saved 곰탕 place; the table puts 국밥 close and barbecue far. The phone
 * only reads the table, with no AI call.
 */
package com.capstone.snapspot.core

/** Kind similarity table, loaded once from the app's resources. Empty when the file is missing. */
object KindTable {
    private class Data(val pairs: Map<String, Double>, val kinds: Set<String>)

    private val data: Data by lazy {
        val pairs = HashMap<String, Double>()
        val kinds = HashSet<String>()
        KindTable::class.java.getResourceAsStream("/taste-kinds.tsv")?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#") || line.isBlank()) continue
                val c = line.split('\t')
                if (c.size < 4) continue
                val cos = c[3].toDoubleOrNull() ?: continue
                pairs[key(c[0], c[1], c[2])] = cos
                kinds += c[1]
                kinds += c[2]
            }
        }
        Data(pairs, kinds)
    }

    private fun key(parent: String, a: String, b: String) = if (a <= b) "$parent\u0000$a\u0000$b" else "$parent\u0000$b\u0000$a"

    /** Cosine of two kinds under [parent] ("음식점 > 한식"), or null when the table does not have the pair. */
    fun cosine(parent: String, a: String, b: String): Double? = data.pairs[key(parent, a, b)]

    /** Every kind in the table: generic kinds of place (곰탕, 칵테일바), never a brand. */
    val kinds: Set<String> get() = data.kinds
}

/** Cosine at or below this is no credit (곰탕 ~ 육류,고기 is 0.65). */
const val KIND_COS_LOW = 0.65

/** Cosine at or above this is full credit. Above any real pair (곰탕 ~ 설렁탕 0.90, 미술관 ~ 박물관 0.91), so the same kind always beats an alike one. */
const val KIND_COS_HIGH = 0.95

/**
 * Credit, 0 to 1, for two sibling kinds (the same path but the last level): 국밥 for a saved 곰탕
 * place is about 0.6, 해장국 0.45, 감자탕 0.35, barbecue 0. Zero when the table does not know them.
 */
fun kindCredit(parent: String, a: String, b: String): Double {
    if (a == b) return 1.0
    val cos = KindTable.cosine(parent, a, b) ?: return 0.0
    return ((cos - KIND_COS_LOW) / (KIND_COS_HIGH - KIND_COS_LOW)).coerceIn(0.0, 1.0)
}

/**
 * How close [candidate]'s kind is to [saved]'s, 0 to 1: 1 for the same path, [kindCredit] for siblings
 * (same parent of at least two levels, different last level), else 0.
 */
fun siblingCredit(saved: String, candidate: String): Double {
    if (saved == candidate) return 1.0
    val a = categoryLevels(saved)
    val b = categoryLevels(candidate)
    if (a.size != b.size || a.size < 3 || a.dropLast(1) != b.dropLast(1)) return 0.0
    return kindCredit(a.dropLast(1).joinToString(" > "), a.last(), b.last())
}
