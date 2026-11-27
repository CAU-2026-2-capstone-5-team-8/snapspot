import json, os, re, sys, glob
from difflib import SequenceMatcher
sys.path.insert(0, os.path.dirname(__file__))
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app", "build", "read-bench")
from read_bench import items  # noqa: E402  (labels only; images are already encoded but cheap)

def norm(s):
    return re.sub(r"[\s()\[\]·,._\-]", "", (s or "")).lower()

def brand_ok(got, want):
    g, w = norm(got), norm(want)
    return bool(g) and (g == w or g in w or w in g)

def benefit_ok(got, want):
    g, w = norm(got), norm(want)
    words = lambda s: sorted(re.sub(r"[()\[\]·,]", " ", (s or "").lower()).split())
    # same words in another order ("10,000원 모바일 금액권") count as right
    return bool(g) and (g == w or SequenceMatcher(None, g, w).ratio() >= 0.8 or w in g or words(got) == words(want))

def name_ok(got, want):
    g, w = norm(got), norm(want)
    return bool(g) and (w in g or g in w)

order = ["app-1", "app-2", "app-3", "gemini-3.8-flash", "gemini-3.1-pro-preview", "gpt-5.4-mini", "gpt-6.2-sol"]
rows, misses = [], {}
for tag in order:
    p = os.path.join(OUT, f"{tag}.json")
    if not os.path.exists(p):
        continue
    r = json.load(open(p, encoding="utf-8"))
    c = {"kind": 0, "brand": 0, "benefit": 0, "date": 0, "all": 0, "place": 0, "fail": 0}
    secs = []
    for it in items:
        v = r[it["id"]]
        if not v["ok"]:
            c["fail"] += 1; misses.setdefault(tag, []).append(f'{it["id"]}: 요청 실패'); continue
        o = v["out"]; secs.append(v["s"])
        if it["kind"] == "coupon":
            k = o.get("kind") == "coupon"; b = brand_ok(o.get("brand"), it["brand"])
            be = benefit_ok(o.get("benefit"), it["benefit"]); d = (o.get("endDate") or "") == it["endDate"]
            c["kind"] += k; c["brand"] += b; c["benefit"] += be; c["date"] += d; c["all"] += k and b and be and d
            if not (k and b and be and d):
                misses.setdefault(tag, []).append(f'{it["id"]} ({it["layout"]}): kind={o.get("kind")} brand={o.get("brand")!r} benefit={o.get("benefit")!r} end={o.get("endDate")!r} / 정답 {it["brand"]} · {it["benefit"]} · {it["endDate"]}')
        else:
            ok = o.get("kind") == "place" and name_ok(o.get("name"), it["name"])
            c["place"] += ok
            if not ok:
                misses.setdefault(tag, []).append(f'{it["id"]}: kind={o.get("kind")} name={o.get("name")!r} / 정답 {it["name"]}')
    secs.sort()
    rows.append((tag, c, secs[len(secs) // 2] if secs else None))

print("| 모델 | 종류 | 브랜드 | 상품 | 유효기간 | 4개 다 맞음 | 장소 2장 | 실패 | 중앙값 초 |")
print("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
for tag, c, med in rows:
    print(f'| {tag} | {c["kind"]}/20 | {c["brand"]}/20 | {c["benefit"]}/20 | {c["date"]}/20 | **{c["all"]}/20** | {c["place"]}/2 | {c["fail"]} | {med} |')
print()
for tag, ms in misses.items():
    print("##", tag)
    for m in ms:
        print("-", m)
