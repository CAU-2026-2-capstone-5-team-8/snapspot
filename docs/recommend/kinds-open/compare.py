"""Compare the open-model kind tables (embed.py) with the app's Gemini table.

usage: python compare.py <taste-kinds.tsv> <out dir> [kinds-cosine.tsv]

Prints, as Markdown:
  - agreement with Gemini (Spearman rank correlation, over all 877 pairs and per parent),
  - common-sense order checks (CHECKS below),
  - the nearest kinds of a few kinds per model.
Writes tables the app can read with -PtasteKindsDir (live.sh):
  <out>/rank/<model>/taste-kinds.tsv    the model's order with Gemini's values (same share of pairs past 0.65/0.80/0.95)
  <out>/anchor/<model>/taste-kinds.tsv  linear: the model's 곰탕~육류,고기 -> Gemini's 0.65, its closest pair -> Gemini's closest
  <out>/none/taste-kinds.tsv            no pairs at all (the app before the kind table)
With a third argument, also writes every model's raw cosine next to Gemini's in one file.
"""
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np
from scipy.stats import spearmanr

H, BAR, THEME, WEST, SNACK, JP = "음식점 > 한식", "음식점 > 술집", "음식점 > 카페 > 테마카페", "음식점 > 양식", "음식점 > 간식", "음식점 > 일식"
CULT, SEA, MEAT = "문화,예술 > 문화시설", "음식점 > 한식 > 해물,생선", "음식점 > 한식 > 육류,고기"
SPOT, HERIT = "여행 > 관광,명소", "여행 > 관광,명소 > 문화유적"

# (parent, saved, closer, farther): someone who saved `saved` would rather be shown `closer` than `farther`.
# Written by hand (2026-11-23, Claude) before any model's numbers were looked at; not yet checked by the team.
CHECKS = [
    (H, "곰탕", "설렁탕", "국밥"), (H, "곰탕", "설렁탕", "육류,고기"), (H, "곰탕", "국밥", "육류,고기"), (H, "곰탕", "국밥", "한정식"),
    (H, "곰탕", "해장국", "쌈밥"), (H, "곰탕", "설렁탕", "냉면"), (H, "설렁탕", "곰탕", "국수"), (H, "국밥", "순대", "한정식"),
    (H, "국밥", "해장국", "쌈밥"), (H, "국밥", "곰탕", "주먹밥"), (H, "냉면", "국수", "감자탕"), (H, "냉면", "국수", "해장국"),
    (H, "국수", "수제비", "육류,고기"), (H, "국수", "냉면", "찌개,전골"), (H, "해장국", "감자탕", "한정식"), (H, "해장국", "국밥", "죽"),
    (H, "한정식", "쌈밥", "순대"), (H, "감자탕", "해장국", "냉면"), (H, "감자탕", "찌개,전골", "주먹밥"), (H, "찌개,전골", "감자탕", "냉면"),
    (H, "두부전문점", "찌개,전골", "육류,고기"),
    (BAR, "칵테일바", "와인바", "실내포장마차"), (BAR, "칵테일바", "와인바", "호프,요리주점"), (BAR, "칵테일바", "와인바", "오뎅바"),
    (BAR, "와인바", "칵테일바", "실내포장마차"), (BAR, "실내포장마차", "오뎅바", "와인바"), (BAR, "실내포장마차", "호프,요리주점", "칵테일바"),
    (BAR, "일본식주점", "오뎅바", "와인바"), (BAR, "호프,요리주점", "실내포장마차", "와인바"),
    (THEME, "디저트카페", "떡카페", "사주카페"), (THEME, "디저트카페", "떡카페", "애견카페"), (THEME, "고양이카페", "애견카페", "북카페"),
    (THEME, "고양이카페", "애견카페", "사주카페"), (THEME, "북카페", "갤러리카페", "애견카페"), (THEME, "갤러리카페", "북카페", "고양이카페"),
    ("음식점 > 카페", "커피전문점", "다방", "생과일전문점"),
    (WEST, "이탈리안", "피자", "멕시칸,브라질"), (WEST, "이탈리안", "프랑스음식", "햄버거"), (WEST, "이탈리안", "스페인음식", "햄버거"),
    (WEST, "프랑스음식", "이탈리안", "햄버거"), (WEST, "햄버거", "피자", "프랑스음식"),
    (SNACK, "도넛", "제과,베이커리", "닭강정"), (SNACK, "제과,베이커리", "도넛", "닭강정"), (SNACK, "제과,베이커리", "토스트", "닭강정"),
    (SNACK, "아이스크림", "초콜릿", "닭강정"), (SNACK, "떡,한과", "제과,베이커리", "닭강정"),
    (JP, "초밥,롤", "참치회", "돈까스,우동"), (JP, "초밥,롤", "일식집", "일본식라면"), (JP, "일본식라면", "돈까스,우동", "참치회"),
    (CULT, "미술관", "전시관", "과학관"), (CULT, "미술관", "박물관", "공연장,연극극장"), (CULT, "미술관", "전시관", "아쿠아리움"),
    (CULT, "미술관", "박물관", "문화원"), (CULT, "박물관", "기념관", "공연장,연극극장"), (CULT, "박물관", "미술관", "아쿠아리움"),
    (CULT, "기념관", "박물관", "아쿠아리움"),
    (SEA, "회", "조개", "추어"), (SEA, "회", "게,대게", "추어"), (SEA, "조개", "굴,전복", "장어"),
    (MEAT, "삼겹살", "갈비", "족발,보쌈"), (MEAT, "삼겹살", "갈비", "닭요리"), (MEAT, "갈비", "불고기,두루치기", "족발,보쌈"), (MEAT, "갈비", "삼겹살", "오리"),
    (SPOT, "산", "산봉우리", "해수욕장,해변"), (SPOT, "산", "계곡", "광장"), (SPOT, "산", "숲", "테마거리"), (SPOT, "수목원,식물원", "숲", "테마파크"),
    (SPOT, "수목원,식물원", "자연휴양림", "광장"), (SPOT, "호수", "저수지", "산봉우리"), (SPOT, "호수", "연못", "테마거리"), (SPOT, "동물원", "테마파크", "고개"),
    (HERIT, "향교,서당", "사당,제단", "봉수대"),
]

NEIGHBORS = [(H, "곰탕"), (H, "국밥"), (H, "냉면"), (CULT, "미술관"), (BAR, "칵테일바"), (THEME, "디저트카페")]
GEMINI = "gemini-embedding-2 (앱)"


def load(path):
    t = {}
    for line in open(path, encoding="utf-8"):
        if line.startswith("#") or not line.strip():
            continue
        p, a, b, c = line.rstrip("\n").split("\t")
        t[(p, *sorted((a, b)))] = float(c)
    return t


def cos(t, p, a, b):
    return t[(p, *sorted((a, b)))]


def write(path, header, keys, values):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(f"# {header}. parent\tkind\tkind\tcosine\n")
        for k, x in zip(keys, values):
            f.write(f"{k[0]}\t{k[1]}\t{k[2]}\t{x:.3f}\n")


def main():
    gem_path, out = sys.argv[1], Path(sys.argv[2])
    tables = {GEMINI: load(gem_path)}
    for f in sorted((out / "raw").glob("*.tsv")):
        tables[f.stem.replace("__", "/")] = load(f)
    g = tables[GEMINI]
    keys = sorted(g)
    gem = np.array([g[k] for k in keys])
    by_parent = defaultdict(list)
    for i, k in enumerate(keys):
        by_parent[k[0]].append(i)
    big = [ix for ix in by_parent.values() if len(ix) >= 10]
    for (p, a, c, f) in CHECKS:
        for x in (c, f):
            assert (p, *sorted((a, x))) in g, (p, a, x)

    print(f"| 표 | Gemini와 순위 상관 (877쌍) | 부모별 평균 ({len(big)}묶음) | 상식 판정 {len(CHECKS)}개 | 코사인 범위 |")
    print("|---|---:|---:|---:|---|")
    fails = {}
    vals = {}
    for name, t in tables.items():
        v = np.array([t[k] for k in keys])
        vals[name] = v
        rho = spearmanr(gem, v).statistic
        per = np.mean([spearmanr(gem[ix], v[ix]).statistic for ix in big])
        ok = 0.0
        fails[name] = []
        for (p, a, c, f) in CHECKS:
            x, y = cos(t, p, a, c), cos(t, p, a, f)
            ok += 1 if x > y else 0.5 if x == y else 0
            if x <= y:
                fails[name].append(f"{a}: {c} {x:.2f} ≤ {f} {y:.2f}")
        print(f"| {name} | {rho:.2f} | {per:.2f} | {ok:.0f} ({100 * ok / len(CHECKS):.0f}%) | {v.min():.2f}~{v.max():.2f} |")
        if name == GEMINI:
            continue
        slug = name.replace("/", "__")
        mapped = np.empty_like(v)
        mapped[np.argsort(v, kind="stable")] = np.sort(gem)
        write(out / "rank" / slug / "taste-kinds.tsv", f"{name}, its order with gemini-embedding-2 values", keys, mapped)
        lo, hi = cos(t, H, "곰탕", "육류,고기"), v.max()
        g_lo, g_hi = cos(g, H, "곰탕", "육류,고기"), gem.max()
        write(out / "anchor" / slug / "taste-kinds.tsv", f"{name}, linear: 곰탕~육류,고기 {lo:.3f}->{g_lo:.3f}, closest {hi:.3f}->{g_hi:.3f}",
              keys, g_lo + (v - lo) * (g_hi - g_lo) / (hi - lo))
    write(out / "none" / "taste-kinds.tsv", "no pairs: the app before the kind table", [], [])

    print("\n### 가장 가까운 분류 3개\n")
    for p, a in NEIGHBORS:
        print(f"\n**{a}** ({p})\n")
        print("| 표 | 1 | 2 | 3 |\n|---|---|---|---|")
        for name, t in tables.items():
            nb = sorted(((x, k[1] if k[2] == a else k[2]) for k, x in t.items() if k[0] == p and a in k[1:]), reverse=True)[:3]
            print(f"| {name} | " + " | ".join(f"{b} {x:.2f}" for x, b in nb) + " |")

    print("\n### 상식 판정에서 틀린 것\n")
    for name, fl in fails.items():
        print(f"- {name} ({len(fl)}개): " + "; ".join(fl))

    if len(sys.argv) > 3:
        names = list(tables)
        with open(sys.argv[3], "w", encoding="utf-8") as f:
            f.write("# Cosine of Kakao kind names under the same parent, per embedding model (docs/recommend/kinds-open/compare.py).\n")
            f.write("parent\tkind\tkind\t" + "\t".join(n.split(" ")[0] for n in names) + "\n")
            for i, k in enumerate(keys):
                f.write("\t".join(k) + "\t" + "\t".join(f"{vals[n][i]:.3f}" for n in names) + "\n")


if __name__ == "__main__":
    main()
