# PayKavach V1 — Technical Specification for PSPs

**Audience:** Bank / PSP engineering  
**Status:** V1 lab specification (matches running demo on ports 8081 / 8082)  
**Rule:** The UPI app never calls NPCI during Pay. Scoring is on-device after the app has pulled weights and a fraudPack.

---

## 1. What you are buying

PayKavach is a **standard on-device kit** plus a **PSP module**.

| Piece | Who runs it | Role |
| --- | --- | --- |
| PayKavach SDK (AAR) | Inside GPay / PhonePe / BHIM / bank UPI app | Score Pay, ask questions, decide ALLOW / WARN / BLOCK |
| PSP Switch | Bank data centre | Store personal habit, update LR weights, cache fraudPack, queue fraud reports |
| NPCI Switch | NPCI (lab stand-in today) | Publish official fraudPack, receive anonymous outcomes |

Every UPI app integrating the SDK uses the **same** calls: `evaluate`, `answer`, `decide`, `pullModel`, `pullPack`, `reportFraud`.

The UPI app still owns PIN, UPI collect, and money movement. PayKavach only answers: does this Pay look like this user’s habit, and does it match a known scam family?

---

## 2. Pay path vs background

```
User taps Pay
    → SDK.evaluate(7 features)     [on phone, no network]
    → if ALLOW: continue UPI
    → if CHALLENGE: 4 generic Qs + 1 pack follow-up
    → SDK.decide()                 [on phone, no network]
    → App maps ALLOW / WARN / BLOCK to pay / hold / stop

Later (Wi-Fi, app open, or operator)
    → SDK.pullPack()    GET PSP /psp/trendPack
    → SDK.pullModel()   GET PSP /model/current
    → SDK.reportFraud() POST PSP /psp/outcome   (only if fraud / daily batch)

PSP (not in Pay)
    → POST NPCI /packs/delta?since=vN     pull official pack
    → POST NPCI /reports/outcome          forward queued reports
```

**Hard rule:** `evaluate` and `decide` must not call PSP or NPCI. If pack/weights are missing, the SDK uses a local rule fallback (amount vs 3× habit).

---

## 3. Where data is stored (codebase map)

Nothing sits in Postgres in V1. Each layer has its own JSON files.

### 3.1 NPCI (official book)

Folder: `D:\paykavach_V1\trendPacks\`

| File | What it is |
| --- | --- |
| `trendPack-v1.json` | First published pack (4 families) |
| `trendPack-v2.json` | After **Publish new family** (e.g. Job offer) |
| `trendPack-vN.json` | Each publish writes the next version |

Inbox: `D:\paykavach_V1\central-switch\reports\outcomes.json`  
Anonymous rows: `pspId`, `familyId`, `risk`, `confidence`, `decision`, `trendPackVersion`, `at`.  
Proposals: `D:\paykavach_V1\central-switch\reports\proposals.json`

Code that reads/writes this: `central-switch/app.py` (`newest_pack`, `/packs/publish`, `/reports/outcome`).

### 3.2 PSP (bank cache + personal model)

Folder: `D:\paykavach_V1\psp-switch\`

| File | What it is |
| --- | --- |
| `models\risk-v1.json` | **Base** LR: 7 `coef` + `intercept`. Trained offline. Do not overwrite on every Pay. |
| `models\risk-personal.json` | **Updated weights** after **Update model from pattern**. Version `risk-v1-personal` + `pastAvgAmount`. |
| `reports\pattern.json` | Last pulled customer pays + ALLOW-only average |
| `reports\queued.json` | Fraud reports waiting for **Push stored fraud to NPCI** |

PSP also **copies** the newest `trendPack-vN.json` into `D:\paykavach_V1\trendPacks\` when it syncs from NPCI (same shared folder in the lab). In production the PSP stores its own cache copy.

Code: `psp-switch/app.py` (`lr_weights`, `/model/current`, `/psp/pattern/update`, `/psp/sync`, `/psp/outcome`).

**Which weights are live?** If `risk-personal.json` exists, PSP serves that. Else it serves `risk-v1.json`.

### 3.3 App / SDK (phone)

**Demo page (`psp-app/static/app.html`)** uses browser `localStorage`:

| Key | What it is |
| --- | --- |
| `pk_model` | Last pulled LR JSON (weights + past avg) |
| `pk_pack` | Last pulled fraudPack |
| `pk_habit` | Locked past avg / freq (does not change on Proceed) |
| `pk_pays` | Last 20 finished pays (for the next PSP pattern pull) |

**Android AAR** writes the same four objects as files:

```
<app filesDir>/paykavach/model.json
<app filesDir>/paykavach/pack.json
<app filesDir>/paykavach/habit.json
<app filesDir>/paykavach/pays.json
```

Code: `paykavach-sdk/sdk/src/main/java/com/paykavach/sdk/Store.java`

### 3.4 What is never stored

Name, mobile, account, VPA, SMS, chat. Pay features are amount + 6 flags only.

---

## 4. On-device scoring (SDK / App)

Features, in order:

1. `amount`  
2. `newBeneficiary` (1/0)  
3. `timeOfDay` (0 day, 2 night)  
4. `deviceChange` (1/0)  
5. `locationChange` (1/0)  
6. `pastAvgAmount`  
7. `pastFrequency`  

**LR:** `risk = sigmoid(intercept + Σ coef[i] * x[i])`

**Habit guard:** if `amount > 3 × pastAvgAmount`, risk is at least `0.75` (ask questions even if LR says 0).

**Thresholds** (from pack, defaults shown):

| Name | Default | Meaning |
| --- | --- | --- |
| `askQuestionsAbove` | 0.6 | Above this → 4 generic questions |
| `warnAbove` | 0.6 | After answers, confidence above this → WARN |
| `blockAbove` | 0.85 | After answers, confidence above this → BLOCK |

Generic questions are fixed. The 5th question comes from the matched fraud family (`templates[0]`). Match uses **Yes** answers only. WARN / BLOCK pays do not update habit average.

---

## 5. APIs the PSP must host

Base URL example: `https://psp.bank.example`  
All JSON. CORS not required for the Android SDK (server-to-app HTTPS).

### 5.1 Must implement (SDK calls these)

#### `GET /model/current`

Returns the weights the phone will score with.

```json
{
  "version": "risk-v1-personal",
  "features": ["amount","newBeneficiary","timeOfDay","deviceChange","locationChange","pastAvgAmount","pastFrequency"],
  "coef": [0.01, 0.0001, -0.0002, 0.00008, 0.00007, -0.07, -0.0004],
  "intercept": -0.15,
  "pastAvgAmount": 18777.78,
  "pastFrequency": 18
}
```

`pastAvgAmount` **must** be present after a personal update. If omitted, the app box will stay on an old average.

#### `GET /model/delta?since={version}`

Optional bandwidth saver. If `since` equals current version: `{ "version", "changed": false }`. Else return the same body as `/model/current` plus `"changed": true`.

#### `GET /psp/trendPack`

Full pack the phone caches.

```json
{
  "version": "v2",
  "thresholds": { "askQuestionsAbove": 0.6, "blockAbove": 0.85, "warnAbove": 0.6 },
  "families": [
    {
      "familyId": "job_offer_scam",
      "name": "Job offer scam",
      "keywords": ["urgent", "job offer", "joining fee"],
      "templates": [{ "templateId": "t_new", "text": "Did someone ask a joining fee of Rs {amount} for a job?" }]
    }
  ]
}
```

Slots in templates: `{amount}`, `{timeWord}`, `{payeeType}`.

#### `POST /psp/outcome`

App reports one anonymous line. **Do not block Pay** on this. Persist locally, forward to NPCI later.

Request:

```json
{
  "pspId": "psp-demo-01",
  "familyId": "job_offer_scam",
  "risk": 0.75,
  "confidence": 0.48,
  "decision": "WARN",
  "trendPackVersion": "v2"
}
```

Response: `{ "queued": true, "queueCount": 1 }`

#### `POST /psp/pattern`

PSP pulls (or app pushes) the phone’s recent pays so the bank can rebuild habit.

Request:

```json
{
  "pays": [
    { "amount": 5000, "newBeneficiary": 1, "timeOfDay": 2, "decision": "ALLOW" }
  ]
}
```

Response: `{ "ok": true, "count": 3, "allowCount": 3, "pastAvgAmount": 7666.67, "pastFrequency": 3 }`

Average **ALLOW only**. Ignore WARN / BLOCK.

### 5.2 Must implement (PSP operations, not called by SDK on Pay)

#### `POST /psp/pattern/update`

Rebuild `risk-personal.json` from stored ALLOW pattern. Start from **base** `risk-v1.json` (do not stack deltas). If new avg > 800, shrink `coef[0]` (amount). Return `{ "ok", "version": "risk-v1-personal", "pastAvgAmount", "pastFrequency" }`.

#### `POST /psp/sync`

Pull NPCI `GET {NPCI}/packs/delta?since={localVersion}`. If `changed`, save `trendPack-{version}.json` and refresh cache.

#### `GET /psp/pack`

Health/version only: `{ "version", "families": <count>, "thresholds" }`.

#### `POST /psp/forward`

Send all `queued.json` rows to NPCI `POST /reports/outcome`. Clear sent rows.

#### Optional lab-only

`POST /psp/evaluate`, `/psp/match`, `/psp/decide`, `/psp/rewrite` — server-side twins of the SDK. **Production Pay must not depend on these.** They exist so a lab can compare on-device vs server.

---

## 6. NPCI APIs the PSP must call (client)

PSP implements the **client**. UPI apps do not.

| Method | Path | When |
| --- | --- | --- |
| GET | `/packs/current` | Inspect official pack |
| GET | `/packs/delta?since=v1` | Background sync |
| POST | `/reports/outcome` | After operator forward |
| POST | `/packs/publish` | NPCI admin only (not PSP) |
| POST | `/packs/generate` | NPCI LLM drafts (admin) |
| POST | `/trends/propose` | Optional PSP suggestion |
| GET | `/reports/list` | NPCI inbox view |

Publish body:

```json
{
  "familyId": "job_offer_scam",
  "name": "Job offer scam",
  "keywords": ["urgent", "job offer", "joining fee"],
  "templates": ["Did someone ask a joining fee of Rs {amount} for a job?"],
  "reasonEn": "Matches Job offer scam."
}
```

---

## 7. SDK API the UPI app must call

Library: `com.paykavach.sdk.PayKavach` (AAR).

| Call | Network | When |
| --- | --- | --- |
| `init(context, pspBaseUrl, pspId)` | No | App start |
| `evaluate(PayFeatures)` | **No** | User taps Pay |
| `answer(yes)` | **No** | Each Yes/No |
| `decide()` | **No** | After follow-up |
| `pullModel()` | PSP GET `/model/current` | Background |
| `pullPack()` | PSP GET `/psp/trendPack` | Background |
| `reportFraud()` | PSP POST `/psp/outcome` | Fraud / daily batch only |
| `pullPatternToPsp()` | PSP POST `/psp/pattern` | When bank asks for habit |

`PayFeatures` fields match section 4.  
`EvaluateResult.decision`: `ALLOW` or `CHALLENGE`.  
`DecideResult.decision`: `ALLOW`, `WARN`, or `BLOCK`.

Integration snippet: `paykavach-sdk/README.md`.

---

## 8. What the PSP must develop besides these APIs

1. **Auth** — TLS + app attestation or bank session. Lab has none.  
2. **Per-customer store** — `pattern.json` is one demo user. Production: one habit + personal weights per `customerId` (hashed).  
3. **Scheduler** — replace UI buttons with a daily job: sync pack from NPCI, update personal models, push to devices that check `/model/delta`.  
4. **Forward policy** — queue outcomes; flush to NPCI on a timer or fraud-only.  
5. **No PII in outcomes** — do not add VPA, mobile, or name to `/psp/outcome`.  
6. **Host mapping** — GPay / PhonePe still finish UPI through your existing switch. PayKavach only returns a decision enum.

---

## 9. Lab ports (this repo)

| Process | Folder | Port |
| --- | --- | --- |
| PSP Switch | `psp-switch/app.py` | 8081 |
| NPCI Switch | `central-switch/app.py` | 8082 |
| Demo UI | `psp-app/static/app.html` | open as file |
| Android kit | `paykavach-sdk/` | build AAR |

Start:

```
cd D:\paykavach_V1\psp-switch
python -m uvicorn app:app --host 127.0.0.1 --port 8081

cd D:\paykavach_V1\central-switch
python -m uvicorn app:app --host 127.0.0.1 --port 8082
```

---

## 10. Acceptance checks for a PSP integrator

1. Pay with SDK while PSP and NPCI are **stopped** still returns ALLOW or CHALLENGE from last cached files.  
2. `evaluate` generates **zero** HTTP calls (confirm in proxy).  
3. After `pullModel`, device `pastAvgAmount` matches `/model/current`.  
4. After NPCI publish + PSP sync + `pullPack`, a Yes on urgency can surface a new family follow-up.  
5. WARN / BLOCK pays do not change ALLOW average.  
6. `reportFraud` only queues at PSP; NPCI inbox grows only after forward.

---

*Document version: V1.0 — aligned with PayKavach lab as of 20 Oct 2026.*
