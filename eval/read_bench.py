"""Screenshot reading bench over the BAZE gateway: the app's prompt, images shrunk to 1024px wide like the app."""
import base64, io, json, os, re, sys, time, csv, concurrent.futures as cf, urllib.request
from PIL import Image

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(REPO, "app", "build", "read-bench")  # raw answers, not committed
os.makedirs(OUT, exist_ok=True)

def key():
    if os.environ.get("BAZE_API_KEY"):
        return os.environ["BAZE_API_KEY"]
    import winreg  # Windows: a user variable set after this shell started
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, "Environment") as k:
        return winreg.QueryValueEx(k, "BAZE_API_KEY")[0]
KEY = key()

src = open(os.path.join(REPO, r"app\src\main\java\com\capstone\snapspot\net\GeminiClient.kt"), encoding="utf-8").read()
PROMPT = re.search(r'private const val PROMPT = """(.*?)"""', src, re.S).group(1)
PROMPT += "\n출력 JSON 키: kind, brand, benefit, isPlace, name, address, category, note, endDate"

items = []
g = os.path.join(REPO, r"docs\samples\gifticons")
for row in csv.DictReader(open(os.path.join(g, "answers.tsv"), encoding="utf-8"), delimiter="\t"):
    items.append({"file": os.path.join(g, row["file"]), "id": row["file"], "kind": "coupon", "brand": row["brand"],
                  "benefit": row["benefit"], "endDate": row["expiresAt"], "layout": row["layout"]})
for e in json.load(open(os.path.join(REPO, r"eval\labels.json"), encoding="utf-8")):
    items.append({"file": os.path.join(REPO, "eval", e["image"]), "id": e["image"], "kind": "place", "name": e["name"]})

def data_url(path):
    im = Image.open(path).convert("RGB")
    if im.width > 1024:
        im = im.resize((1024, round(im.height * 1024 / im.width)), Image.LANCZOS)
    b = io.BytesIO(); im.save(b, "JPEG", quality=90)
    return "data:image/jpeg;base64," + base64.b64encode(b.getvalue()).decode()

URLS = {it["id"]: data_url(it["file"]) for it in items}

def ask(model, it):
    body = {"model": model, "temperature": 0, "response_format": {"type": "json_object"},
            "messages": [{"role": "user", "content": [{"type": "text", "text": PROMPT},
                                                       {"type": "image_url", "image_url": {"url": URLS[it["id"]]}}]}]}
    req = urllib.request.Request("https://api.baze.co/v1/gateway/chat/completions", data=json.dumps(body).encode(),
                                 headers={"Authorization": "Bearer " + KEY, "Content-Type": "application/json"})
    for attempt in range(3):
        try:
            t = time.time()
            with urllib.request.urlopen(req, timeout=120) as r:
                d = json.load(r)
            txt = d["choices"][0]["message"]["content"]
            m = re.search(r"\{.*\}", txt, re.S)
            return {"ok": True, "out": json.loads(m.group(0)) if m else {}, "raw": txt, "s": round(time.time() - t, 1),
                    "usage": d.get("usage")}
        except Exception as e:
            err = str(e)
            time.sleep(3 * (attempt + 1))
    return {"ok": False, "err": err}

def run(model, tag):
    path = os.path.join(OUT, f"{tag}.json")
    if os.path.exists(path):
        return json.load(open(path, encoding="utf-8"))
    with cf.ThreadPoolExecutor(4) as ex:
        res = dict(zip([it["id"] for it in items], ex.map(lambda it: ask(model, it), items)))
    json.dump(res, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    return res

if __name__ == "__main__":
    for spec in sys.argv[1:]:
        model, _, tag = spec.partition("=")
        r = run(model, tag or model)
        print(spec, "ok", sum(v["ok"] for v in r.values()), "/", len(r))
