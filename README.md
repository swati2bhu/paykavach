# PayKavach V1 — PSP + Central Switch (separate from MVP)

MVP lives in `D:\paykavach_AI_handsOn` (ports 8080/8000). Do not touch it.
V1 lives here (ports PSP 8081, Switch 8082, Python 8001).

## Folders
- `psp-app/` — UPI app side. Owns user profiles + transactions_local + personal scoring + Yes/No screens. No live Switch call in Pay path.
- `central-switch/` — NPCI side. Owns fraud_trends + packs + base model + admin publish. 3 APIs only.
- `trendPacks/` — versioned brain packs (shared contract). Example: `trendPack-format.json` v1 sample.

## Run order (later)
1. Switch 8082 → 2. Python 8001 → 3. PSP 8081 → open PSP pay + Switch log side by side.

## Next step
Say `yes step 2 pack v1` and we copy 2 sample families into `packs/pack-v1.json`, no logic yet.
