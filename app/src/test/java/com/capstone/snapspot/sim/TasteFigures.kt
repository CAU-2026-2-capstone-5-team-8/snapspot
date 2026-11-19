/**
 * Figures for the README taste section (SVG files in docs/recommend/taste), in the same light/dark SVG style as
 * SvgChart. The numbers come from docs/recommend/taste-live.md (2026-11-08/09 runs, cited per figure) and the
 * kind table app/src/main/resources/taste-kinds.tsv (read here, so that figure follows the table).
 *
 *   ./gradlew :app:testDebugUnitTest -PtasteFigures
 */
package com.capstone.snapspot.sim

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale

private const val FW = 640

private fun fx(v: Double) = String.format(Locale.US, "%.1f", v)
private fun xesc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** Light and dark from prefers-color-scheme; accent blue and orange from SvgChart's CATEGORICAL palette. */
private fun svgOpen(h: Int, title: String) = buildString {
    append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $FW $h" width="$FW" height="$h" role="img" aria-label="${xesc(title)}">""")
    append(
        """<style>
.bg{fill:#fcfcfb}.t1{fill:#0b0b0b}.t2{fill:#52514e}.grid{stroke:#e4e3df}.axis{stroke:#9b9a95}
.a{fill:#2a78d6}.as{stroke:#2a78d6}.b{fill:#eb6834}.bs{stroke:#eb6834}.c{fill:#b9b8b2}.cs{stroke:#b9b8b2}.zone{fill:#2a78d6;fill-opacity:.08}.ring{stroke:#fcfcfb}
@media (prefers-color-scheme: dark){.bg{fill:#1a1a19}.t1{fill:#f0efec}.t2{fill:#c3c2b7}.grid{stroke:#383835}.axis{stroke:#6f6e69}
.a{fill:#3987e5}.as{stroke:#3987e5}.b{fill:#d95926}.bs{stroke:#d95926}.c{fill:#5d5c57}.cs{stroke:#5d5c57}.zone{fill:#3987e5;fill-opacity:.14}.ring{stroke:#1a1a19}}
text{font-family:Pretendard,'Apple SD Gothic Neo','Malgun Gothic','Noto Sans KR',sans-serif}
</style>""",
    )
    append("""<rect class="bg" width="$FW" height="$h" rx="8"/>""")
}

/** Horizontal bars, 0 to 100%. `strong` rows use the accent; the rest are grey comparisons. */
private fun barChart(title: String, subtitle: String, rows: List<Triple<String, Double, Boolean>>, note: String): String {
    val left = 190.0
    val right = 70.0
    val top = 70.0
    val rowH = 40.0
    val h = (top + rows.size * rowH + 50).toInt()
    val plotW = FW - left - right
    fun px(p: Double) = left + plotW * p / 100
    return buildString {
        append(svgOpen(h, title))
        append("""<text class="t1" x="24" y="28" font-size="15" font-weight="600">${xesc(title)}</text>""")
        append("""<text class="t2" x="24" y="48" font-size="12">${xesc(subtitle)}</text>""")
        for (g in listOf(0, 25, 50, 75, 100)) {
            append("""<line class="grid" x1="${fx(px(g.toDouble()))}" x2="${fx(px(g.toDouble()))}" y1="${fx(top - 6)}" y2="${fx(top + rows.size * rowH)}" stroke-width="1"/>""")
            append("""<text class="t2" x="${fx(px(g.toDouble()))}" y="${fx(top + rows.size * rowH + 16)}" font-size="11" text-anchor="middle">$g%</text>""")
        }
        rows.forEachIndexed { i, (label, pct, strong) ->
            val y = top + i * rowH
            append("""<text class="${if (strong) "t1" else "t2"}" x="${fx(left - 12)}" y="${fx(y + 20)}" font-size="13" text-anchor="end"${if (strong) " font-weight=\"600\"" else ""}>${xesc(label)}</text>""")
            append("""<rect class="${if (strong) "a" else "c"}" x="${fx(left)}" y="${fx(y + 7)}" width="${fx(plotW * pct / 100)}" height="20" rx="3"><title>${xesc(label)}: ${fx(pct)}%</title></rect>""")
            append("""<text class="t1" x="${fx(px(pct) + 8)}" y="${fx(y + 21)}" font-size="13" font-weight="600">${String.format(Locale.US, "%.0f%%", pct)}</text>""")
        }
        append("""<text class="t2" x="24" y="${h - 12}" font-size="11">${xesc(note)}</text>""")
        append("</svg>")
    }
}

/** Before → after per row (a dumbbell): grey dot before, accent dot after, joined by a line. */
private fun beforeAfter(title: String, subtitle: String, rows: List<Triple<String, Double, Double>>, note: String): String {
    val left = 250.0
    val right = 40.0
    val top = 78.0
    val rowH = 52.0
    val h = (top + rows.size * rowH + 52).toInt()
    val plotW = FW - left - right
    fun px(p: Double) = left + plotW * p / 100
    return buildString {
        append(svgOpen(h, title))
        append("""<text class="t1" x="24" y="28" font-size="15" font-weight="600">${xesc(title)}</text>""")
        append("""<text class="t2" x="24" y="48" font-size="12">${xesc(subtitle)}</text>""")
        // Legend
        append("""<circle class="c" cx="${fx(left)}" cy="64" r="5"/><text class="t2" x="${fx(left + 10)}" y="68" font-size="12">개선 전</text>""")
        append("""<circle class="a" cx="${fx(left + 80)}" cy="64" r="5"/><text class="t2" x="${fx(left + 90)}" y="68" font-size="12">개선 후</text>""")
        for (g in listOf(0, 25, 50, 75, 100)) {
            append("""<line class="grid" x1="${fx(px(g.toDouble()))}" x2="${fx(px(g.toDouble()))}" y1="${fx(top)}" y2="${fx(top + rows.size * rowH)}" stroke-width="1"/>""")
            append("""<text class="t2" x="${fx(px(g.toDouble()))}" y="${fx(top + rows.size * rowH + 16)}" font-size="11" text-anchor="middle">$g%</text>""")
        }
        rows.forEachIndexed { i, (label, before, after) ->
            val y = top + i * rowH + 26
            append("""<text class="t1" x="${fx(left - 14)}" y="${fx(y + 4)}" font-size="13" text-anchor="end">${xesc(label)}</text>""")
            append("""<line class="as" x1="${fx(px(before))}" x2="${fx(px(after))}" y1="${fx(y)}" y2="${fx(y)}" stroke-width="3" stroke-linecap="round"/>""")
            append("""<circle class="c ring" cx="${fx(px(before))}" cy="${fx(y)}" r="6" stroke-width="2"><title>${xesc(label)} 전: ${fx(before)}%</title></circle>""")
            append("""<circle class="a ring" cx="${fx(px(after))}" cy="${fx(y)}" r="7" stroke-width="2"><title>${xesc(label)} 후: ${fx(after)}%</title></circle>""")
            val bx = px(before)
            val ax = px(after)
            // Before label on its outer side, after label on its outer side.
            append("""<text class="t2" x="${fx(bx)}" y="${fx(y + 20)}" font-size="11" text-anchor="middle">${String.format(Locale.US, "%.0f%%", before)}</text>""")
            append("""<text class="t1" x="${fx(ax)}" y="${fx(y - 12)}" font-size="12" font-weight="600" text-anchor="middle">${String.format(Locale.US, "%.0f%%", after)}</text>""")
        }
        append("""<text class="t2" x="24" y="${h - 12}" font-size="11">${xesc(note)}</text>""")
        append("</svg>")
    }
}

/** A step box in the flow figure. `kind`: "step", "store" (data the phone reads or keeps), "out", "stop". */
private class Box(val x: Double, val y: Double, val w: Double, val label: String, val kind: String = "step", val sub: String? = null)

/** The suggestion flow in three rows (tastes → candidates and scores → picking three), matching core/TasteNearby.kt. */
private fun flowFigure(): String {
    val w = 860
    val h = 520
    val bh = 50.0
    val rows = listOf(78.0, 238.0, 398.0)
    val bw = 180.0
    val gap = 24.0
    fun col(i: Int) = 30.0 + i * (bw + gap)
    val boxes = listOf(
        Box(col(0), rows[0], bw, "저장한 장소"),
        Box(col(1), rows[0], bw, "프랜차이즈 지점 빼기"),
        Box(col(2), rows[0], bw, "남은 곳이 3곳 이상?", "step"),
        Box(col(3), rows[0], bw, "취향 나누기", sub = "카카오 분류 2번째 칸"),
        Box(col(0), rows[1], bw, "근처 1km 후보", sub = "카카오 4개 분류 + 키워드"),
        Box(col(1), rows[1], bw, "점수", sub = "분류 단계 + 단어 벡터"),
        Box(col(2), rows[1], bw, "맞는 곳만 남기기", sub = "0.5 표준편차 이상, 같은 취향"),
        Box(col(3), rows[1], bw, "순서 조정", sub = "작은 공원 ×0.5, 별로예요"),
        Box(col(0), rows[2], bw, "3곳 나누기", sub = "3 / 2+1 / 1+1+1"),
        Box(col(1), rows[2], bw, "느슨한 짝은 1곳까지", sub = "메뉴 다른 식당, 공연장"),
        Box(col(2), rows[2], bw, "추천 3곳", "out"),
    )
    val stores = listOf(
        Box(col(1), rows[0] + bh + 14, bw, "분류 유사도 표 47KB", "store", "PC에서 한 번 계산"),
        Box(col(3), rows[2], bw, "별로예요 기록", "store", "폰에만, 30일"),
    )
    val stop = Box(col(2) + 20, rows[0] + 74, bw - 40, "추천 안 함", "stop")
    return buildString {
        append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="취향 추천 흐름">""")
        append(
            """<style>
.bg{fill:#fcfcfb}.t1{fill:#0b0b0b}.t2{fill:#52514e}.box{fill:#ffffff;stroke:#c9c8c2}.store{fill:#e8f1fc;stroke:#2a78d6}.out{fill:#e3f5ec;stroke:#1baf7a}.stop{fill:#f1f0ed;stroke:#c9c8c2}
.ln{stroke:#9b9a95;fill:none}.ah{fill:#9b9a95}.row{fill:#52514e}
@media (prefers-color-scheme: dark){.bg{fill:#1a1a19}.t1{fill:#f0efec}.t2{fill:#c3c2b7}.box{fill:#242422;stroke:#4a4945}.store{fill:#16273d;stroke:#3987e5}.out{fill:#12302a;stroke:#199e70}.stop{fill:#2a2a28;stroke:#4a4945}
.ln{stroke:#6f6e69}.ah{fill:#6f6e69}.row{fill:#c3c2b7}}
text{font-family:Pretendard,'Apple SD Gothic Neo','Malgun Gothic','Noto Sans KR',sans-serif}
</style>""",
        )
        append("""<defs><marker id="arr" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path class="ah" d="M0,0 L8,4 L0,8 z"/></marker></defs>""")
        append("""<rect class="bg" width="$w" height="$h" rx="8"/>""")
        append("""<text class="t1" x="30" y="30" font-size="15" font-weight="600">취향 추천이 3곳을 고르는 순서</text>""")
        append("""<text class="t2" x="30" y="49" font-size="12">모두 폰에서 계산해요. AI 호출 0번 (core/TasteNearby.kt, core/TasteGroups.kt, core/TasteKinds.kt)</text>""")
        val rowNames = listOf("1. 취향 정리", "2. 후보와 점수", "3. 3곳 고르기")
        rows.forEachIndexed { i, y -> append("""<text class="row" x="30" y="${fx(y - 10)}" font-size="11" font-weight="600">${rowNames[i]}</text>""") }
        fun boxSvg(b: Box) {
            val cls = when (b.kind) { "store" -> "store"; "out" -> "out"; "stop" -> "stop"; else -> "box" }
            val dash = if (b.kind == "store") """ stroke-dasharray="4 3"""" else ""
            append("""<rect class="$cls" x="${fx(b.x)}" y="${fx(b.y)}" width="${fx(b.w)}" height="${fx(if (b.kind == "stop") 34.0 else bh)}" rx="8" stroke-width="1.2"$dash/>""")
            val cx = b.x + b.w / 2
            if (b.sub == null) {
                append("""<text class="t1" x="${fx(cx)}" y="${fx(b.y + (if (b.kind == "stop") 22.0 else 30.0))}" font-size="13" font-weight="600" text-anchor="middle">${xesc(b.label)}</text>""")
            } else {
                append("""<text class="t1" x="${fx(cx)}" y="${fx(b.y + 22)}" font-size="13" font-weight="600" text-anchor="middle">${xesc(b.label)}</text>""")
                append("""<text class="t2" x="${fx(cx)}" y="${fx(b.y + 39)}" font-size="11" text-anchor="middle">${xesc(b.sub)}</text>""")
            }
        }
        fun line(x1: Double, y1: Double, x2: Double, y2: Double, dashed: Boolean = false, label: String? = null) {
            val dash = if (dashed) """ stroke-dasharray="4 3"""" else ""
            append("""<path class="ln" d="M${fx(x1)},${fx(y1)} L${fx(x2)},${fx(y2)}" stroke-width="1.4"$dash marker-end="url(#arr)"/>""")
            label?.let { append("""<text class="t2" x="${fx((x1 + x2) / 2 + 6)}" y="${fx((y1 + y2) / 2 + 4)}" font-size="11">${xesc(it)}</text>""") }
        }
        fun path(d: String, dashed: Boolean = false) {
            val dash = if (dashed) """ stroke-dasharray="4 3"""" else ""
            append("""<path class="ln" d="$d" stroke-width="1.4"$dash marker-end="url(#arr)"/>""")
        }
        (boxes + stores).forEach(::boxSvg)
        boxSvg(stop)
        // Along each row.
        for (r in rows) {
            val inRow = boxes.filter { it.y == r }
            inRow.zipWithNext().forEach { (a, b) -> line(a.x + a.w, r + bh / 2, b.x - 2, r + bh / 2) }
        }
        // "예" over the arrow out of the question, "아니요" down to the stop.
        append("""<text class="t2" x="${fx(col(3) - 18)}" y="${fx(rows[0] + bh / 2 - 9)}" font-size="11" text-anchor="middle">예</text>""")
        line(col(2) + bw / 2, rows[0] + bh, col(2) + bw / 2, stop.y - 2, label = "아니요")
        // Row to row: from the last box down and back to the first column.
        for (i in 0 until 2) {
            val last = boxes.filter { it.y == rows[i] }.last()
            val first = boxes.filter { it.y == rows[i + 1] }.first()
            val midY = rows[i + 1] - 34
            if (i == 0) {
                path("M${fx(last.x + last.w / 2)},${fx(rows[i] + bh)} L${fx(last.x + last.w / 2)},${fx(midY + 8)} L${fx(first.x + first.w / 2)},${fx(midY + 8)} L${fx(first.x + first.w / 2)},${fx(first.y - 2)}")
            } else {
                path("M${fx(last.x + last.w / 2)},${fx(rows[i] + bh)} L${fx(last.x + last.w / 2)},${fx(midY + 8)} L${fx(first.x + first.w / 2)},${fx(midY + 8)} L${fx(first.x + first.w / 2)},${fx(first.y - 2)}")
            }
        }
        // Stores: the table feeds the score, the dislikes feed the ordering; a "별로예요" tap writes them.
        val table = stores[0]
        line(table.x + table.w / 2, table.y + bh, table.x + table.w / 2, rows[1] - 2, dashed = true)
        append("""<text class="t2" x="${fx(table.x + table.w / 2 + 8)}" y="${fx(table.y + bh + 14)}" font-size="11">읽기만</text>""")
        val dis = stores[1]
        val outBox = boxes.last()
        line(outBox.x + outBox.w, rows[2] + bh / 2, dis.x - 2, rows[2] + bh / 2, dashed = true)
        append("""<text class="t2" x="${fx((outBox.x + outBox.w + dis.x) / 2)}" y="${fx(rows[2] - 6)}" font-size="11" text-anchor="middle">별로예요</text>""")
        path("M${fx(dis.x + dis.w - 30)},${fx(dis.y)} L${fx(dis.x + dis.w - 30)},${fx(rows[1] + bh + 2)}", dashed = true)
        append("""<text class="t2" x="30" y="${h - 14}" font-size="11">점선 상자는 앱이 가진 데이터예요. 별로예요를 누르면 카카오에 다시 묻지 않고, 받아 둔 후보로 점수부터 다시 골라요.</text>""")
        append("</svg>")
    }
}

/**
 * Word vectors as arrows: for one saved kind (곰탕, 미술관) drawn along the x axis, every sibling
 * kind at its real angle θ = arccos(cosine). Only the angle to the saved kind is true; the real
 * vectors have 3072 numbers, so angles between two other kinds are not. Below: the formula, the
 * credit scale and one worked example.
 */
private fun vectorFigure(panels: List<Pair<String, List<Pair<String, Double>>>>): String {
    val w = 860
    val h = 700
    val r = 250.0
    val panelW = 400.0
    return buildString {
        append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h" width="$w" height="$h" role="img" aria-label="단어 벡터와 코사인 유사도">""")
        append(
            """<style>
.bg{fill:#fcfcfb}.t1{fill:#0b0b0b}.t2{fill:#52514e}.axis{stroke:#9b9a95}.grid{stroke:#e4e3df}
.va{stroke:#2a78d6}.vb{stroke:#eb6834}.vc{stroke:#a3a29c}.vs{stroke:#0b0b0b}
.ha{fill:#2a78d6}.hb{fill:#eb6834}.hc{fill:#a3a29c}.hs{fill:#0b0b0b}
.za{fill:#2a78d6;fill-opacity:.10}.zb{fill:#eb6834;fill-opacity:.08}.box{fill:#f3f2ef;stroke:#e4e3df}
@media (prefers-color-scheme: dark){.bg{fill:#1a1a19}.t1{fill:#f0efec}.t2{fill:#c3c2b7}.axis{stroke:#6f6e69}.grid{stroke:#383835}
.va{stroke:#3987e5}.vb{stroke:#d95926}.vc{stroke:#6f6e69}.vs{stroke:#f0efec}
.ha{fill:#3987e5}.hb{fill:#d95926}.hc{fill:#6f6e69}.hs{fill:#f0efec}
.za{fill:#3987e5;fill-opacity:.16}.zb{fill:#d95926;fill-opacity:.14}.box{fill:#242422;stroke:#383835}}
text{font-family:Pretendard,'Apple SD Gothic Neo','Malgun Gothic','Noto Sans KR',sans-serif}
.m{font-family:'Cambria Math','Times New Roman',serif;font-style:italic}
</style>""",
        )
        append("""<rect class="bg" width="$w" height="$h" rx="8"/>""")
        append("""<text class="t1" x="30" y="30" font-size="15" font-weight="600">단어 벡터: 분류 이름의 방향이 비슷할수록 가까운 메뉴</text>""")
        append("""<text class="t2" x="30" y="49" font-size="12">분류 이름을 Gemini 임베딩(숫자 3072개짜리 벡터)으로 바꾸고, 저장한 곳의 분류와 이루는 각도 θ를 봐요</text>""")
        var lgx = 30.0
        for ((cls, name) in listOf("ha" to "같은 메뉴로 봄 (cos ≥ 0.8, θ ≤ 37°)", "hb" to "부분 점수", "hc" to "점수 없음 (cos ≤ 0.65, θ ≥ 49°)")) {
            append("""<rect class="$cls" x="${fx(lgx)}" y="66" width="12" height="12" rx="2"/>""")
            append("""<text class="t2" x="${fx(lgx + 18)}" y="76" font-size="12">${xesc(name)}</text>""")
            lgx += 34 + name.sumOf { if (it.code < 128) 6.6 else 12.0 }
        }
        val zoneA = Math.toDegrees(Math.acos(0.80))
        val zoneB = Math.toDegrees(Math.acos(0.65))
        panels.forEachIndexed { pi, (saved, kinds) ->
            val ox = 40.0 + pi * (panelW + 20)
            val oy = 420.0
            fun pt(deg: Double, rad: Double) = Pair(ox + rad * Math.cos(Math.toRadians(deg)), oy - rad * Math.sin(Math.toRadians(deg)))
            fun wedge(a0: Double, a1: Double, cls: String) {
                val (x0, y0) = pt(a0, r)
                val (x1, y1) = pt(a1, r)
                append("""<path class="$cls" d="M${fx(ox)},${fx(oy)} L${fx(x0)},${fx(y0)} A${fx(r)},${fx(r)} 0 0 0 ${fx(x1)},${fx(y1)} Z"/>""")
            }
            wedge(0.0, zoneA, "za")
            wedge(zoneA, zoneB, "zb")
            append("""<line class="axis" x1="${fx(ox)}" y1="${fx(oy)}" x2="${fx(ox + r + 20)}" y2="${fx(oy)}" stroke-width="1"/>""")
            append("""<line class="axis" x1="${fx(ox)}" y1="${fx(oy)}" x2="${fx(ox)}" y2="${fx(oy - r - 20)}" stroke-width="1"/>""")
            fun arrow(deg: Double, cls: String, head: String, width: Double) {
                val (x, y) = pt(deg, r)
                val (bx, by) = pt(deg, r - 12)
                val nx = Math.sin(Math.toRadians(deg)) * 4.5
                val ny = Math.cos(Math.toRadians(deg)) * 4.5
                append("""<line class="$cls" x1="${fx(ox)}" y1="${fx(oy)}" x2="${fx(bx)}" y2="${fx(by)}" stroke-width="$width" stroke-linecap="round"/>""")
                append("""<path class="$head" d="M${fx(x)},${fx(y)} L${fx(bx + nx)},${fx(by + ny)} L${fx(bx - nx)},${fx(by - ny)} Z"/>""")
            }
            // The saved kind along the x axis.
            arrow(0.0, "vs", "hs", 2.6)
            append("""<text class="t1" x="${fx(ox + r)}" y="${fx(oy + 22)}" font-size="13" font-weight="700" text-anchor="end">${xesc(saved)} (저장한 곳)</text>""")
            val sorted = kinds.sortedByDescending { it.second }
            sorted.forEachIndexed { i, (kind, cos) ->
                val deg = Math.toDegrees(Math.acos(cos))
                val credit = ((cos - 0.65) / (0.95 - 0.65)).coerceIn(0.0, 1.0)
                val (cls, head) = when {
                    credit >= 0.5 -> "va" to "ha"
                    credit > 0 -> "vb" to "hb"
                    else -> "vc" to "hc"
                }
                arrow(deg, cls, head, 1.8)
                // Labels in a column right of the fan, widest angle on top, each tied to its tip by a thin line.
                val lx = ox + r + 22
                val ly = oy - r - 10 + (sorted.size - 1 - i) * 40.0
                val (tx, ty) = pt(deg, r + 3)
                append("""<path class="grid" d="M${fx(tx)},${fx(ty)} L${fx(lx - 6)},${fx(ly - 4)}" fill="none" stroke-width="1"/>""")
                append("""<text class="t1" x="${fx(lx)}" y="${fx(ly)}" font-size="12" font-weight="600">${xesc(kind.replace(",", "·"))}</text>""")
                append("""<text class="t2" x="${fx(lx)}" y="${fx(ly + 14)}" font-size="11">cos ${String.format(Locale.US, "%.2f", cos)} · θ ${String.format(Locale.US, "%.0f", deg)}°</text>""")
            }
            // A protractor: degree ticks every 5°, labels every 10°, and the two zone borders.
            val pr = 150.0
            val (pex, pey) = pt(90.0, pr)
            append("""<path class="axis" d="M${fx(ox + pr)},${fx(oy)} A${fx(pr)},${fx(pr)} 0 0 0 ${fx(pex)},${fx(pey)}" fill="none" stroke-width="1"/>""")
            for (d in 0..90 step 5) {
                val len = if (d % 10 == 0) 9.0 else 5.0
                val (x1, y1) = pt(d.toDouble(), pr)
                val (x2, y2) = pt(d.toDouble(), pr - len)
                append("""<line class="axis" x1="${fx(x1)}" y1="${fx(y1)}" x2="${fx(x2)}" y2="${fx(y2)}" stroke-width="1"/>""")
                if (d % 10 == 0 && d in 10..80) {
                    val (lx, ly) = pt(d.toDouble(), pr - 22)
                    append("""<text class="t2" x="${fx(lx)}" y="${fx(ly + 4)}" font-size="10" text-anchor="middle">$d°</text>""")
                }
            }
            for ((deg, cls) in listOf(zoneA to "ha", zoneB to "hc")) {
                val (x1, y1) = pt(deg, pr - 9)
                val (x2, y2) = pt(deg, pr + 9)
                append("""<line class="${if (cls == "ha") "va" else "vc"}" x1="${fx(x1)}" y1="${fx(y1)}" x2="${fx(x2)}" y2="${fx(y2)}" stroke-width="2.5"/>""")
            }
            // θ for the closest one, as an arc near the origin.
            val (k0, c0) = sorted.first()
            val d0 = Math.toDegrees(Math.acos(c0))
            val (ax, ay) = pt(d0, 60.0)
            append("""<path class="axis" d="M${fx(ox + 60)},${fx(oy)} A60,60 0 0 0 ${fx(ax)},${fx(ay)}" fill="none" stroke-width="1.2"/>""")
            val (tx, ty) = pt(d0 / 2, 72.0)
            append("""<text class="t1 m" x="${fx(tx)}" y="${fx(ty + 4)}" font-size="14">θ</text>""")
        }
        // Formula box.
        val by = 470.0
        append("""<rect class="box" x="30" y="${fx(by)}" width="${w - 60}" height="170" rx="8"/>""")
        append("""<text class="t1 m" x="54" y="${fx(by + 40)}" font-size="22">cos θ = </text>""")
        append("""<text class="t1 m" x="160" y="${fx(by + 28)}" font-size="18">A · B</text>""")
        append("""<line class="vs" x1="146" x2="236" y1="${fx(by + 35)}" y2="${fx(by + 35)}" stroke-width="1.2"/>""")
        append("""<text class="t1 m" x="148" y="${fx(by + 55)}" font-size="18">‖A‖ ‖B‖</text>""")
        append("""<text class="t2" x="260" y="${fx(by + 30)}" font-size="12">A, B: 두 분류 이름의 벡터. 같은 방향이면 1, 직각이면 0.</text>""")
        append("""<text class="t2" x="260" y="${fx(by + 48)}" font-size="12">코사인은 PC에서 한 번 계산해 표(47KB)로 넣고, 폰은 표만 읽어요.</text>""")
        append("""<text class="t1" x="54" y="${fx(by + 92)}" font-size="13" font-weight="600">부분 점수 = (cos θ − 0.65) ÷ (0.95 − 0.65), 0~1로 자름</text>""")
        append("""<text class="t2" x="54" y="${fx(by + 112)}" font-size="12">분류 점수 = (같은 단계 수 + 부분 점수) ÷ 전체 단계 수. 0.8 이상(파랑)은 메뉴가 달라도 같은 메뉴로 봐요.</text>""")
        append("""<text class="t1" x="54" y="${fx(by + 140)}" font-size="12">예) 곰탕 → 국밥: (0.83 − 0.65) ÷ 0.30 = 0.60 → (2 + 0.60) ÷ 3 = 0.87</text>""")
        append("""<text class="t1" x="74" y="${fx(by + 158)}" font-size="12">곰탕 → 고깃집: (0.65 − 0.65) ÷ 0.30 = 0 → (2 + 0) ÷ 3 = 0.67      (단계만 세면 둘 다 0.67)</text>""")
        append("""<text class="t2" x="30" y="${h - 16}" font-size="11">저장한 분류(검은 화살표)와의 각도는 실제 코사인 그대로예요. 실제 벡터는 3072차원이라, 다른 분류끼리의 각도는 이 평면 그림과 달라요.</text>""")
        append("</svg>")
    }
}

class TasteFigures {
    @Test
    fun draw() {
        assumeTrue(System.getProperty("taste.figures.run") == "true", "-PtasteFigures 로 실행해요.")
        val out = File(System.getProperty("taste.figures.out")).also { it.mkdirs() }

        // docs/recommend/taste-live.md, 2026-11-09 run: 분류 규칙 행 (앱 96%, 임베딩 91%, 가까운 순 14%, 무작위 30%).
        File(out, "baseline.svg").writeText(
            barChart(
                "같은 후보에서 3곳을 고르면, 취향에 맞는 비율",
                "13개 동네 × 가상 사용자 11명 = 143번 추천, 카카오 실제 데이터 (분류 규칙 판정)",
                listOf(
                    Triple("앱 (분류 + 임베딩 표)", 96.0, true),
                    Triple("실행 중 임베딩 (이전 방식)", 91.0, false),
                    Triple("무작위 3곳", 30.0, false),
                    Triple("가까운 순 3곳", 14.0, false),
                ),
                "앱은 추천 한 번에 AI 호출 0번, 점수 계산 1ms. 실행 중 임베딩은 1번, 약 2초. 자료: docs/recommend/taste-live.md",
            ),
        )

        // Before → after, each from docs/recommend/taste-live.md runs on 2026-11-08/09 and the human answer sheet.
        File(out, "before-after.svg").writeText(
            beforeAfter(
                "개선 전후 (같은 143번 추천으로 비교)",
                "취향 나누기, 프랜차이즈 제외, 단어 벡터, 공원·전시 규칙을 차례로 넣은 결과",
                listOf(
                    Triple("취향이 여럿 → 취향마다 1곳 이상", 100.0 * 2 / 26, 100.0),
                    Triple("국밥 취향 → 국밥·곰탕·설렁탕 추천", 100.0 * 1 / 39, 100.0 * 35 / 39),
                    Triple("사람 정답표에서 괜찮아요", 100.0 * 148 / 166, 100.0 * 137 / 145),
                ),
                "2/26 → 26/26번, 1/39 → 35/39곳 (전엔 냉면만), 148/166 → 137/145곳. 자료: docs/recommend/taste-live.md, docs/recommend/taste-human.tsv",
            ),
        )

        // The kind table itself.
        val table = File(System.getProperty("taste.kinds.table")).readLines().filter { !it.startsWith("#") && it.isNotBlank() }
            .map { it.split('\t') }
        fun around(parent: String, kind: String, others: List<String>) = others.mapNotNull { o ->
            table.firstOrNull { it[0] == parent && ((it[1] == kind && it[2] == o) || (it[2] == kind && it[1] == o)) }?.let { o to it[3].toDouble() }
        }
        File(out, "flow.svg").writeText(flowFigure())
        File(out, "vectors.svg").writeText(
            vectorFigure(
                listOf(
                    "곰탕" to around("음식점 > 한식", "곰탕", listOf("설렁탕", "국밥", "해장국", "감자탕", "냉면", "육류,고기")),
                    "미술관" to around("문화,예술 > 문화시설", "미술관", listOf("박물관", "전시관", "과학관", "문화원", "공연장,연극극장")),
                ),
            ),
        )
        println("그림 4장: ${out.absolutePath}")
    }
}
