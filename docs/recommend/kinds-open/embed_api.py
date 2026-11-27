"""Make the kind table again with embedding models behind an OpenAI-style API (the school BAZE gateway).

Same pairs and text as embed.py / sim/TasteKinds.kt (the kind name, "," as a space), so only the model
differs. Writes <out dir>/raw/<model>.tsv like embed.py, so compare.py and live.sh read it as is.

usage: python embed_api.py <taste-kinds.tsv> <out dir> <model id>...
Needs BAZE_API_KEY (environment, or the Windows user variable).
"""
import json, os, sys, time, urllib.request
from pathlib import Path

import numpy as np

URL = "https://api.baze.co/v1/gateway/embeddings"


def key():
    if os.environ.get("BAZE_API_KEY"):
        return os.environ["BAZE_API_KEY"]
    import winreg  # Windows: a user variable set after this shell started
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, "Environment") as k:
        return winreg.QueryValueEx(k, "BAZE_API_KEY")[0]


def load(path):
    rows = []
    for line in open(path, encoding="utf-8"):
        if line.startswith("#") or not line.strip():
            continue
        p, a, b, c = line.rstrip("\n").split("\t")
        rows.append((p, a, b, float(c)))
    return rows


def embed(model, texts, k):
    out = []
    for i in range(0, len(texts), 64):
        body = json.dumps({"model": model, "input": texts[i:i + 64]}, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(URL, data=body, headers={"Authorization": "Bearer " + k, "Content-Type": "application/json; charset=utf-8"})
        for attempt in range(4):
            try:
                with urllib.request.urlopen(req, timeout=120) as r:
                    d = json.load(r)["data"]
                break
            except Exception as e:
                if attempt == 3:
                    raise
                print(model, "retry:", e, file=sys.stderr)
                time.sleep(5 * (attempt + 1))
        out += [x["embedding"] for x in sorted(d, key=lambda x: x["index"])]
    v = np.array(out, dtype=np.float64)
    return v / np.linalg.norm(v, axis=1, keepdims=True)


def main():
    table, out, models = sys.argv[1], Path(sys.argv[2]) / "raw", sys.argv[3:]
    out.mkdir(parents=True, exist_ok=True)
    rows, k = load(table), key()
    kinds = sorted({x for _, a, b, _ in rows for x in (a, b)})
    for mid in models:
        t0 = time.time()
        v = embed(mid, [x.replace(",", " ") for x in kinds], k)
        vec = dict(zip(kinds, v))
        with open(out / f"{mid}.tsv", "w", encoding="utf-8") as f:
            f.write(f"# {mid} (API), cosine of kind names. parent\tkind\tkind\tcosine\n")
            for p, a, b, _ in rows:
                f.write(f"{p}\t{a}\t{b}\t{float(np.dot(vec[a], vec[b])):.3f}\n")
        print(f"| {mid} | API | {v.shape[1]} | {time.time() - t0:.1f}s |", flush=True)


if __name__ == "__main__":
    main()
