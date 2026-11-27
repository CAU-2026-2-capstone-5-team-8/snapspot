"""Side-by-side table of the offline TasteLive reports that live.sh saved.

usage: python summary.py <out dir>/live
"""
import re, sys
from pathlib import Path

SOUP = ("곰탕", "설렁탕", "국밥", "해장국")  # what someone who saved 하동관·이문설농탕·농민백암순대 would also go to


def row(text, label):
    m = re.search(rf"^\| {re.escape(label)}[^|]*\| ([^|]+)\|", text, re.M)
    return m.group(1).strip() if m else "-"


def kinds(text, user):
    m = re.search(rf"^- {re.escape(user)}: (.*)$", text, re.M)
    # Kind names have commas too ("육류,고기 2, 사철탕,영양탕 1"): an entry ends at its count, not at a comma.
    return dict((k, int(n)) for k, n in re.findall(r"(.+?) (\d+)(?:, |$)", m.group(1))) if m else {}


def main():
    d = Path(sys.argv[1])
    order = ["gemini", "none"] + sorted(p.stem for p in d.glob("*.md") if p.stem not in ("gemini", "none"))
    print("| 표 | 분류 규칙 적중 | 사람 정답표 괜찮아요 / 애매·아니에요 / 표에 없음 | 추천 없음 | 취향마다 하나 이상 | 국밥·노포 사용자 39곳 |")
    print("|---|---:|---:|---:|---:|---|")
    for name in order:
        f = d / f"{name}.md"
        if not f.exists():
            continue
        t = f.read_text(encoding="utf-8")
        k = kinds(t, "국밥·노포 한식")
        soup = sum(n for kind, n in k.items() if kind in SOUP)
        shown = ", ".join(f"{kind} {n}" for kind, n in k.items())
        print(f"| {name} | {row(t, '취향 적중률')} | {row(t, '사람 판정 정답표')} | {row(t, '추천이 하나도')} | "
              f"{row(t, '취향이 여럿인')} | 국물 {soup} ({shown}) |")


if __name__ == "__main__":
    main()
