"""PSP Switch (V1 Step 5) — personal scoring + questions + decision locally. Port 8081. No MVP touch."""
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from pathlib import Path
import json, random, time, urllib.request

app = FastAPI(title="PSP Switch")
app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])

BASE = Path(__file__).resolve().parents[1]
TRENDPACKS = BASE / "trendPacks"
SWITCH_URL = "http://127.0.0.1:8082"  # NPCI Switch (background only, never in Pay path)
trendPack_cache = {"version": None, "pack": None}

class PayFeatures(BaseModel):
    amount: float
    newBeneficiary: int = 1
    timeOfDay: int = 0
    deviceChange: int = 0
    locationChange: int = 0
    pastAvgAmount: float = 800
    pastFrequency: int = 5

class MatchIn(BaseModel):
    genericAnswers: list[str] = []
    amount: float = 5000
    timeWord: str = "tonight"
    payeeType: str = "stranger"

class FactorMark(BaseModel):
    factor: str = ""
    yes: bool = False
    riskyYes: bool = True
    weight: float = 0

class DecideIn(BaseModel):
    genericAnswers: list[str] = []
    narrowedAnswers: list[str] = []
    factorMarks: list[FactorMark] = []
    risk: float = 1.0
    familyId: str = ""

class PayRow(BaseModel):
    amount: float = 0
    newBeneficiary: int = 0
    timeOfDay: int = 0
    decision: str = ""

class PatternIn(BaseModel):
    pays: list[PayRow] = []

def _ver_num(name: str) -> int:
    try:
        return int(str(name).replace("trendPack-v", "").replace(".json", "").lstrip("v") or 0)
    except Exception:
        return 0

def load_local_pack():
    files = sorted(TRENDPACKS.glob("trendPack-v*.json"), key=lambda p: _ver_num(p.name), reverse=True)
    if not files:
        return "v0", {"families": [], "thresholds": {"askQuestionsAbove": 0.6, "blockAbove": 0.85, "warnAbove": 0.6}}
    p = files[0]
    d = json.loads(p.read_text(encoding="utf-8"))
    return p.name.replace("trendPack-", "").replace(".json", ""), d

def pack():
    if trendPack_cache["pack"] is None:
        ver, p = load_local_pack()
        trendPack_cache["version"], trendPack_cache["pack"] = ver, p
    return trendPack_cache["version"], trendPack_cache["pack"]

def local_risk(f: PayFeatures) -> float:
    r = 0.1
    if f.amount > 3 * max(f.pastAvgAmount, 1): r += 0.45
    elif f.amount > 1.5 * max(f.pastAvgAmount, 1): r += 0.2
    r += 0.15 * f.newBeneficiary + 0.08 * f.deviceChange + 0.08 * f.locationChange
    if f.timeOfDay >= 2: r += 0.1
    return round(min(1.0, r), 2)


MODELS = BASE / "psp-switch" / "models"
_lr = {"model": None, "weights": None}


def base_weights():
    j = MODELS / "risk-v1.json"
    return json.loads(j.read_text(encoding="utf-8")) if j.exists() else None


def lr_weights():
    if _lr["weights"] is None:
        pers = MODELS / "risk-personal.json"
        if pers.exists():
            _lr["weights"] = json.loads(pers.read_text(encoding="utf-8"))
        else:
            _lr["weights"] = base_weights()
    return _lr["weights"]


def lr_score(f: PayFeatures):
    """Pushed LR brain: sigmoid(w.x+b) with v1 weights. Returns (risk, version) or (None, reason)."""
    w = lr_weights()
    if w is None:
        return None, "no-weights"
    try:
        import math
        x = [f.amount, f.newBeneficiary, f.timeOfDay, f.deviceChange, f.locationChange, f.pastAvgAmount, f.pastFrequency]
        z = sum(c * v for c, v in zip(w["coef"], x)) + w["intercept"]
        return round(1 / (1 + math.exp(-z)), 2), w.get("version", "risk-v1")
    except Exception as e:
        return None, str(e)


@app.get("/model/current")
def model_current():
    w = lr_weights()
    if w is None:
        return {"version": "none", "features": [], "note": "risk-v1.json missing"}
    return {"version": w.get("version", "risk-v1"), "features": w.get("features", []),
            "coef": w.get("coef", []), "intercept": w.get("intercept", 0),
            "pastAvgAmount": w.get("pastAvgAmount"),
            "pastFrequency": w.get("pastFrequency"),
            "note": "Apps pull this in background, score sigmoid(w.x+b) locally"}


@app.get("/model/delta")
def model_delta(since: str = ""):
    w = lr_weights() or {}
    ver = w.get("version", "risk-v1")
    if since == ver:
        return {"version": ver, "changed": False}
    return {"version": ver, "changed": True, "features": w.get("features", []),
            "coef": w.get("coef", []), "intercept": w.get("intercept", 0)}

def fill(text: str, amount, timeWord, payeeType):
    return text.replace("{amount}", str(amount)).replace("{timeWord}", timeWord).replace("{payeeType}", payeeType)

# Same purpose each time. A new payment picks a different line. Risky answer is always Yes.
FACTOR_LINES = {
    "amount": [
        "This amount is much higher than you usually pay. Did someone push you to send it?",
        "Are you sending this much because someone told you to do it now?",
        "Is this amount bigger than your normal payments because someone is rushing you?",
    ],
    "new_payee": [
        "Are you paying someone you have not paid before?",
        "This looks like a new beneficiary. Is that right?",
        "Is this the first time you are paying this person?",
    ],
    "night": [
        "Is someone asking you to pay at this late hour?",
        "Did someone tell you this payment cannot wait until daytime?",
        "Are you paying now because someone is rushing you tonight?",
    ],
    "device": [
        "Are you paying from a phone you do not usually use?",
        "Did you switch to a new device for this payment?",
        "Is this payment being made from a new phone?",
    ],
    "location": [
        "Are you paying from a place you do not usually use?",
        "Is this payment happening away from your normal location?",
        "Have you changed location for this payment?",
    ],
    "unusual": [
        "This payment looks unusual for you. Did someone ask you to make it?",
        "Something about this payment does not match your habit. Is someone pushing you to pay?",
        "Does this payment feel out of the ordinary because someone told you to send it?",
    ],
}
FACTOR_META = {
    "amount": ("About this amount", 0.40),
    "new_payee": ("New payee", 0.30),
    "night": ("Time of this payment", 0.20),
    "device": ("New device", 0.25),
    "location": ("New place", 0.25),
    "unusual": ("Unusual payment", 0.40),
}

_qrot = {"pack": None, "seen": {}}

def _family_lines(fam):
    variants = fam.get("variants") if isinstance(fam.get("variants"), list) else []
    lines = [x for x in variants if isinstance(x, str) and x]
    if lines:
        return lines
    out = []
    for t in fam.get("templates") or []:
        if isinstance(t, str) and t:
            out.append(t)
        elif isinstance(t, dict) and t.get("text"):
            out.append(t["text"])
    return out

def factor_questions(f: PayFeatures):
    """One line per family, highest prevalence first. Next call uses the next wording."""
    ver, p = pack()
    tw = "tonight" if f.timeOfDay >= 2 else "today"
    pt = "stranger" if f.newBeneficiary == 1 else "known person"
    fams = [x for x in p.get("families", []) if isinstance(x, dict)]
    fams.sort(key=lambda x: int(x.get("prevalence") or 0), reverse=True)
    out = []
    for fam in fams:
        lines = _family_lines(fam)
        if not lines:
            continue
        fid = fam.get("familyId") or ""
        if _qrot.get("pack") != ver:
            _qrot["pack"] = ver
            _qrot["seen"] = {}
        seen = list((_qrot.get("seen") or {}).get(fid) or [])
        unused = [i for i in range(len(lines)) if i not in seen]
        if not unused:
            seen = []
            idx = 0
        else:
            idx = unused[0]
        seen.append(idx)
        _qrot["seen"][fid] = seen
        text = lines[idx].replace("{amount}", str(int(f.amount))).replace("{timeWord}", tw).replace("{payeeType}", pt)
        out.append({"factor": fid, "label": fam.get("name") or fid, "text": text, "riskyYes": True, "weight": 1.0, "prevalence": fam.get("prevalence") or 0})
    return out

@app.post("/psp/evaluate")
def evaluate(f: PayFeatures):
    ver, p = pack()
    th = p.get("thresholds", {})
    ask = th.get("askQuestionsAbove", 0.6)
    lr, mv = lr_score(f)
    if lr is not None:
        r, src = lr, "lr-" + mv
    else:
        r, src = local_risk(f), "rule-fallback"
    if r <= ask:
        return {"risk": r, "decision": "ALLOW", "trendPackVersion": ver, "modelVersion": src, "stage1": [], "factors": []}
    factors = factor_questions(f)
    stage1 = [q["text"] for q in factors]
    return {"risk": r, "decision": "CHALLENGE", "trendPackVersion": ver, "modelVersion": src, "stage1": stage1, "factors": factors}

@app.post("/psp/match")
def match(m: MatchIn):
    ver, p = pack()
    yes_only = " ".join(a for a in m.genericAnswers if str(a).strip().lower().startswith("yes")).lower()
    best, bs = None, 0
    for fam in p.get("families", []):
        kws = fam.get("keywords", []) if isinstance(fam.get("keywords"), list) else []
        h = sum(1 for k in kws if isinstance(k, str) and len(k) >= 3 and k.lower() in yes_only)
        if h > bs: bs, best = h, fam
    if best is None: return {"familyId": "", "familyName": "", "narrowed": [], "trendPackVersion": ver}
    t = best.get("templates", [{}])[0]
    txt = t.get("text", "") if isinstance(t, dict) else str(t)
    return {"familyId": best.get("familyId", ""), "familyName": best.get("name", ""),
            "narrowed": [fill(txt, m.amount, m.timeWord, m.payeeType)], "trendPackVersion": ver}

@app.post("/psp/decide")
def decide(d: DecideIn):
    ver, p = pack()
    th = p.get("thresholds", {})
    block, warn = th.get("blockAbove", 0.85), th.get("warnAbove", 0.6)
    def yes(a): return str(a).strip().lower().startswith("yes")
    def no(a): return str(a).strip().lower().startswith("no")
    if d.factorMarks:
        g = 0.0
        for m in d.factorMarks:
            if m.yes and m.riskyYes and m.factor:
                ver, p = pack()
                fam = next((x for x in p.get("families", []) if x.get("familyId") == m.factor), None)
                name = (fam or {}).get("name") or m.factor
                return {"decision": "BLOCK", "confidence": 0.95, "trendPackVersion": ver, "reason": "Fraud detected — %s" % name, "familyId": m.factor}
            risky = m.yes if m.riskyYes else (not m.yes)
            if risky:
                g += m.weight
    else:
        g = sum(0.4 for a in d.genericAnswers if yes(a) and "urgent" in a.lower()) + sum(0.4 for a in d.genericAnswers if yes(a) and "secret" in a.lower()) + sum(0.3 for a in d.genericAnswers if yes(a) and "bank" in a.lower()) + sum(0.3 for a in d.genericAnswers if no(a) and "personally know" in a.lower())
    n = sum(0.5 for a in d.narrowedAnswers if yes(a) and ("pin" in a.lower() or "otp" in a.lower())) + sum(0.4 for a in d.narrowedAnswers if yes(a) and ("website" in a.lower() or "unknown" in a.lower()))
    g, n = min(1.0, g), min(1.0, n)
    conf = round(min(1.0, d.risk * 0.4 + g * 0.2 + n * 0.3 + 0.1), 2)
    last = (d.narrowedAnswers[-1] if d.narrowedAnswers else "")
    fam = next((f for f in p.get("families", []) if f.get("familyId") == d.familyId), None)
    kws = fam.get("keywords", []) if fam else []
    hit = yes(last) and any(isinstance(k, str) and k.lower().split(" ")[0] in last.lower() and len(k) >= 4 for k in kws)
    if hit: return {"decision": "BLOCK", "confidence": conf, "trendPackVersion": ver, "reason": f"Fraud detected — {fam.get('name','')}" if fam else "Fraud detected"}
    if conf > block: return {"decision": "BLOCK", "confidence": conf, "trendPackVersion": ver, "reason": "High fraud likelihood — STOP"}
    if conf > warn: return {"decision": "WARN", "confidence": conf, "trendPackVersion": ver, "reason": "Looks odd. Verify payee before Pay."}
    return {"decision": "ALLOW", "confidence": conf, "trendPackVersion": ver, "reason": "No strong scam signs."}

@app.get("/psp/pack")
def get_pack():
    ver, p = pack()
    return {"version": ver, "families": len(p.get("families", [])), "thresholds": p.get("thresholds", {})}


@app.get("/psp/trendPack")
def get_trendpack():
    """Full trendPack for Apps to cache locally and decide offline in Pay path."""
    ver, p = pack()
    return {"version": ver, "thresholds": p.get("thresholds", {}), "families": p.get("families", [])}

@app.post("/psp/sync")
def sync():
    # Background only: pull delta from NPCI Switch, save as newest pack file
    try:
        cur, _ = pack()
        with urllib.request.urlopen(f"{SWITCH_URL}/packs/delta?since={cur}", timeout=8) as r:
            delta = json.loads(r.read().decode())
    except Exception as e:
        return {"synced": False, "error": str(e), "version": pack()[0]}
    if not delta.get("changed"):
        return {"synced": True, "changed": False, "version": cur}
    # save delta as new trendPack file (merge: replace families with newest list for demo)
    new_ver = delta.get("version", "v2")
    full = {"trendPackVersion": new_ver, "thresholds": delta.get("thresholds", {}), "families": []}
    for f in delta.get("newFamilies", []):
        if isinstance(f, dict) and "familyId" in f:
            full["families"].append(f)
        else:  # trendPack-v1 shape uses templates list of dicts — keep as-is
            full["families"].append(f)
    (TRENDPACKS / f"trendPack-{new_ver}.json").write_text(json.dumps(full, indent=2), encoding="utf-8")
    trendPack_cache["version"], trendPack_cache["pack"] = None, None
    pack()
    return {"synced": True, "changed": True, "version": new_ver, "families": len(full["families"])}

@app.post("/psp/outcome")
def outcome(o: dict):
    # Manual rule: queue at PSP, never auto-forward to NPCI. Operator forwards via /psp/forward.
    qdir = BASE / "psp-switch" / "reports"
    qdir.mkdir(parents=True, exist_ok=True)
    qf = qdir / "queued.json"
    rows = json.loads(qf.read_text(encoding="utf-8")) if qf.exists() else []
    import datetime as _dt
    rows.append({**o, "at": _dt.datetime.now().isoformat(timespec="seconds")})
    qf.write_text(json.dumps(rows, indent=2), encoding="utf-8")
    return {"queued": True, "queueCount": len(rows)}

@app.post("/psp/forward")
def forward():
    # Manual operator action: forward all queued fraud updates to NPCI inbox.
    qf = BASE / "psp-switch" / "reports" / "queued.json"
    rows = json.loads(qf.read_text(encoding="utf-8")) if qf.exists() else []
    if not rows:
        return {"forwarded": 0, "queueCount": 0}
    sent = 0
    for o in rows:
        try:
            data = json.dumps(o).encode()
            req = urllib.request.Request(f"{SWITCH_URL}/reports/outcome", data=data, headers={"Content-Type": "application/json"}, method="POST")
            with urllib.request.urlopen(req, timeout=8) as r:
                json.loads(r.read().decode())
            sent += 1
        except Exception:
            break
    left = rows[sent:]
    qf.write_text(json.dumps(left, indent=2), encoding="utf-8")
    return {"forwarded": sent, "queueCount": len(left)}

@app.get("/psp/queue")
def queue():
    qf = BASE / "psp-switch" / "reports" / "queued.json"
    rows = json.loads(qf.read_text(encoding="utf-8")) if qf.exists() else []
    return {"queueCount": len(rows), "rows": rows[-20:]}


def _pattern_file():
    d = BASE / "psp-switch" / "reports"
    d.mkdir(parents=True, exist_ok=True)
    return d / "pattern.json"


@app.post("/psp/pattern")
def save_pattern(body: PatternIn):
    # PSP pull: operator asked App for pays. Store habit only. Never auto.
    rows = [(p.model_dump() if hasattr(p, "model_dump") else p.dict()) for p in (body.pays or [])]
    if not rows:
        return {"ok": False, "error": "no pays yet", "count": 0}
    allows = [p for p in rows if str(p.get("decision") or "").upper() == "ALLOW"]
    use = allows or rows
    avg = round(sum(float(p.get("amount") or 0) for p in use) / len(use), 2)
    data = {
        "pays": rows[-20:],
        "pastAvgAmount": avg,
        "pastFrequency": len(use),
        "count": len(rows),
        "allowCount": len(allows),
    }
    _pattern_file().write_text(json.dumps(data, indent=2), encoding="utf-8")
    return {"ok": True, **data}


@app.get("/psp/pattern")
def get_pattern():
    f = _pattern_file()
    if not f.exists():
        return {"ok": False, "count": 0, "pays": []}
    return {"ok": True, **json.loads(f.read_text(encoding="utf-8"))}


@app.post("/psp/pattern/update")
def update_model_from_pattern():
    # Manual: rebuild personal weights from stored habit. Base risk-v1 stays.
    f = _pattern_file()
    if not f.exists():
        return {"ok": False, "error": "pull customer pattern first"}
    pat = json.loads(f.read_text(encoding="utf-8"))
    rows = pat.get("pays") or []
    if not rows:
        return {"ok": False, "error": "no pays in stored pattern"}
    allows = [p for p in rows if str(p.get("decision") or "").upper() == "ALLOW"]
    use = allows or rows
    base = base_weights()
    if base is None:
        return {"ok": False, "error": "risk-v1.json missing"}
    old_avg = 800.0
    new_avg = round(sum(float(p.get("amount") or 0) for p in use) / len(use), 2)
    coef = list(base.get("coef") or [])
    if coef and new_avg > old_avg:
        scale = max(0.35, min(1.0, old_avg / new_avg))
        coef[0] = coef[0] * scale
    intercept = float(base.get("intercept") or 0)
    if use and (len(allows) / max(len(rows), 1)) >= 0.5:
        intercept -= 0.15
    personal = {
        "version": "risk-v1-personal",
        "baseVersion": base.get("version", "risk-v1"),
        "features": base.get("features", []),
        "coef": coef,
        "intercept": intercept,
        "pastAvgAmount": new_avg,
        "pastFrequency": len(use),
        "note": "personal habit from %d ALLOW pays" % len(use),
    }
    (MODELS / "risk-personal.json").write_text(json.dumps(personal, indent=2), encoding="utf-8")
    _lr["weights"] = personal
    return {"ok": True, "version": personal["version"], "pastAvgAmount": new_avg,
            "pastFrequency": personal["pastFrequency"], "pays": len(use)}


class RewriteIn(BaseModel):
    familyId: str = ""
    familyName: str = ""
    template: str = ""
    amount: float = 5000
    timeWord: str = "tonight"
    payeeType: str = "stranger"
    lang: str = "en"


@app.post("/psp/rewrite")
def rewrite(q: RewriteIn):
    """SLM at PSP App side: personalizes trendPack template with user context. 8s server cap; UI aborts at ~2s with template fallback."""
    import urllib.request
    base = q.template or "Did someone pressure you to pay Rs {amount} {timeWord}?"
    filled = base.replace("{amount}", str(int(q.amount))).replace("{timeWord}", q.timeWord).replace("{payeeType}", q.payeeType)
    prompt = (
        "Rewrite this UPI safety question personally in one line, max 15 words, %s language. "
        "Keep Rs %s and '%s' context. Never ask for OTP or PIN. No explanation, only the question. "
        "Family: %s. Template: %s" % (q.lang, int(q.amount), q.timeWord, q.familyName or q.familyId, filled)
    )
    body = json.dumps({"model": "phi3", "prompt": prompt, "stream": False}).encode()
    try:
        req = urllib.request.Request("http://127.0.0.1:11434/api/generate", data=body,
                                     headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=8) as r:
            resp = json.loads(r.read().decode())
        text = str(resp.get("response", "")).strip().split("\n")[0][:160] or filled
        return {"question": text, "source": "slm-psp", "fallback": filled}
    except Exception:
        return {"question": filled, "source": "template", "fallback": filled}
