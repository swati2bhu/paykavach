"""NPCI Central Switch (V1 Step 5) — packs + inbox. Port 8082. No MVP touch."""
from fastapi import FastAPI, Query
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from pathlib import Path
import json, datetime

app = FastAPI(title="NPCI Switch")
app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])

BASE = Path(__file__).resolve().parents[1]
TRENDPACKS = BASE / "trendPacks"
REPORTS = BASE / "central-switch" / "reports"
REPORTS.mkdir(parents=True, exist_ok=True)

class Outcome(BaseModel):
    pspId: str = "psp-demo-01"
    familyId: str = ""
    risk: float = 0
    confidence: float = 0
    decision: str = ""
    trendPackVersion: str = ""

class Proposal(BaseModel):
    pspId: str = "psp-demo-01"
    story: str = ""
    keywords: str = ""

class NewFamily(BaseModel):
    familyId: str
    name: str
    keywords: list[str] = []
    templates: list[str] = []
    reasonEn: str = ""

def load_pack(name: str):
    p = TRENDPACKS / name
    return json.loads(p.read_text(encoding="utf-8"))

def _ver_num(name: str) -> int:
    try:
        return int(str(name).replace("trendPack-v", "").replace(".json", "").lstrip("v") or 0)
    except Exception:
        return 0

def newest_pack():
    files = sorted(TRENDPACKS.glob("trendPack-v*.json"), key=lambda p: _ver_num(p.name), reverse=True)
    if not files:
        return "v0", {"families": [], "thresholds": {}}
    p = files[0]
    ver = p.name.replace("trendPack-", "").replace(".json", "")
    return ver, load_pack(p.name)

@app.get("/packs/current")
def current():
    ver, pack = newest_pack()
    return {"version": ver, "pack": pack}

@app.get("/packs/delta")
def delta(since: str = Query("v0")):
    # Simple: if caller behind newest, return full newest families as delta
    ver, pack = newest_pack()
    if since == ver:
        return {"version": ver, "newFamilies": [], "changed": False}
    return {"version": ver, "newFamilies": pack.get("families", []), "thresholds": pack.get("thresholds", {}), "changed": True}

@app.post("/reports/outcome")
def outcome(o: Outcome):
    f = REPORTS / "outcomes.json"
    rows = json.loads(f.read_text(encoding="utf-8")) if f.exists() else []
    rows.append({**o.model_dump(), "at": datetime.datetime.now().isoformat(timespec="seconds")})
    f.write_text(json.dumps(rows, indent=2), encoding="utf-8")
    return {"accepted": True, "count": len(rows)}

@app.get("/reports/list")
def report_list():
    f = REPORTS / "outcomes.json"
    rows = json.loads(f.read_text(encoding="utf-8")) if f.exists() else []
    return {"count": len(rows), "rows": rows[-50:]}

@app.post("/trends/propose")
def propose(p: Proposal):
    f = REPORTS / "proposals.json"
    rows = json.loads(f.read_text(encoding="utf-8")) if f.exists() else []
    rows.append({**p.model_dump(), "at": datetime.datetime.now().isoformat(timespec="seconds"), "status": "pending"})
    f.write_text(json.dumps(rows, indent=2), encoding="utf-8")
    return {"accepted": True, "pending": len(rows)}

@app.post("/packs/publish")
def publish(f: NewFamily):
    ver, pack = newest_pack()
    pack["families"].append({
        "familyId": f.familyId, "name": f.name, "keywords": f.keywords,
        "intents": ["check_new"],
        "templates": [{"templateId": "t_new", "intent": "check_new", "text": t} for t in f.templates],
        "reasonText": {"en": f.reasonEn or ("Matches " + f.name + "."), "hi": f.name},
    })
    nxt = "v" + str(_ver_num(ver) + 1)
    pack["trendPackVersion"] = nxt
    (TRENDPACKS / f"trendPack-{nxt}.json").write_text(json.dumps(pack, indent=2), encoding="utf-8")
    return {"version": nxt, "families": len(pack["families"])}


class GenerateIn(BaseModel):
    name: str
    story: str = ""
    keywords: str = ""
    count: int = 3


@app.post("/packs/generate")
def generate_templates(g: GenerateIn):
    """LLM at NPCI: big model drafts trendPack templates for review. Admin publishes via /packs/publish."""
    import urllib.request
    prompt = (
        "You are NPCI fraud content designer. Write ONLY a JSON array of %d short UPI safety questions. "
        "No markdown. No explanation. Each max 15 words. Must include {amount} slot in at least one. "
        "Never ask for OTP or PIN. Fraud: %s. Story: %s. Keywords: %s. "
        'Example: ["Did someone pressure you to pay Rs {amount} tonight?"]'
    ) % (max(1, min(g.count, 5)), g.name, g.story, g.keywords)
    body = json.dumps({"model": "phi3", "prompt": prompt, "stream": False}).encode()
    try:
        req = urllib.request.Request("http://127.0.0.1:11434/api/generate", data=body,
                                     headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=90) as r:
            resp = json.loads(r.read().decode())
        raw = str(resp.get("response", ""))
        s, e = raw.find("["), raw.rfind("]") + 1
        arr = json.loads(raw[s:e]) if s >= 0 and e > s else []
        return {"drafts": arr, "model": "phi3@NPCI", "note": "Review then POST /packs/publish"}
    except Exception as e:
        return {"drafts": [], "error": str(e), "note": "Ollama down? Start ollama serve."}
