"""Make the kind table (app/src/main/resources/taste-kinds.tsv) again with open embedding models.

Same 877 pairs and the same text as sim/TasteKinds.kt (the kind name, "," as a space), so only the
model differs. With CONTEXT=1 each kind is written after its parent's last level ("한식 곰탕").

usage: python embed.py <taste-kinds.tsv> <out dir> <model id>...
Writes <out dir>/raw/<model>.tsv in the table's format and prints one row per model.
Models come from Hugging Face (downloaded once into ~/.cache/huggingface).
"""
import os, sys, time
from pathlib import Path

import numpy as np
from sentence_transformers import SentenceTransformer

PREFIX = {"intfloat/": "query: "}  # e5 models are trained with a prefix


def load(path):
    rows = []
    for line in open(path, encoding="utf-8"):
        if line.startswith("#") or not line.strip():
            continue
        p, a, b, c = line.rstrip("\n").split("\t")
        rows.append((p, a, b, float(c)))
    return rows


def main():
    table, out, models = sys.argv[1], Path(sys.argv[2]) / "raw", sys.argv[3:]
    out.mkdir(parents=True, exist_ok=True)
    rows = load(table)
    ctx = os.environ.get("CONTEXT") == "1"
    keys = sorted({(p if ctx else "", k) for p, a, b, _ in rows for k in (a, b)})
    for mid in models:
        m = SentenceTransformer(mid, device="cpu")
        pre = next((v for k, v in PREFIX.items() if mid.startswith(k)), "")

        def text(p, k):
            k = k.replace(",", " ")
            return pre + (f"{p.split(' > ')[-1].replace(',', ' ')} {k}" if p else k)

        t0 = time.time()
        v = m.encode([text(p, k) for p, k in keys], normalize_embeddings=True, batch_size=64)
        took = time.time() - t0
        vec = dict(zip(keys, v))
        name = mid.replace("/", "__") + ("+ctx" if ctx else "")
        with open(out / f"{name}.tsv", "w", encoding="utf-8") as f:
            f.write(f"# {mid}{' with parent context' if ctx else ''}, cosine of kind names. parent\tkind\tkind\tcosine\n")
            for p, a, b, _ in rows:
                q = p if ctx else ""
                f.write(f"{p}\t{a}\t{b}\t{float(np.dot(vec[(q, a)], vec[(q, b)])):.3f}\n")
        params = sum(x.numel() for x in m.parameters())
        print(f"| {name} | {params / 1e6:.0f}M | {v.shape[1]} | {took:.1f}s |", flush=True)


if __name__ == "__main__":
    main()
