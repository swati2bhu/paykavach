package com.paykavach.sdk;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** On-device score, match, decide. Port of app.html localEvaluate / localMatch / localDecide. */
final class Engine {
    /** One safety check. Wording is chosen per payment; the risky Yes/No stays fixed. */
    static final class Asked {
        final String factor;
        final String label;
        final String text;
        final boolean riskyYes;
        final double weight;
        final int variantIndex;

        Asked(String factor, String label, String text, boolean riskyYes, double weight, int variantIndex) {
            this.factor = factor;
            this.label = label;
            this.text = text;
            this.riskyYes = riskyYes;
            this.weight = weight;
            this.variantIndex = variantIndex;
        }
    }

    static final class Mark {
        final String factor;
        final boolean yes;
        final boolean riskyYes;
        final double weight;

        Mark(String factor, boolean yes, boolean riskyYes, double weight) {
            this.factor = factor;
            this.yes = yes;
            this.riskyYes = riskyYes;
            this.weight = weight;
        }
    }

    static EvaluateResult evaluate(PayFeatures f, JSONObject model, JSONObject pack, JSONObject rotation) {
        Double lr = lrScore(f, model);
        double risk;
        String mv = "rule";
        if (lr != null) {
            risk = lr;
            mv = model != null ? model.optString("version", "risk-v1") : "risk-v1";
        } else {
            risk = 0.1;
            double avg = Math.max(f.pastAvgAmount, 1);
            if (f.amount > 3 * avg) risk += 0.45;
            else if (f.amount > 1.5 * avg) risk += 0.2;
            risk += 0.15 * f.newBeneficiary + 0.08 * f.deviceChange + 0.08 * f.locationChange;
            if (f.timeOfDay >= 2) risk += 0.1;
        }
        double avg = Math.max(f.pastAvgAmount, 1);
        if (f.amount > 3 * avg) risk = Math.max(risk, 0.75);
        risk = Math.round(Math.min(1.0, risk) * 100.0) / 100.0;
        double ask = 0.6;
        if (pack != null) {
            JSONObject th = pack.optJSONObject("thresholds");
            if (th != null) ask = th.optDouble("askQuestionsAbove", 0.6);
        }
        String packV = pack != null ? pack.optString("version", pack.optString("trendPackVersion", "?")) : "?";
        if (risk <= ask) {
            return new EvaluateResult(risk, "ALLOW", new ArrayList<String>(), mv, packV);
        }
        JSONObject nextRot = new JSONObject();
        List<Asked> asked = packQuestions(f, pack, rotation, nextRot);
        List<String> q = new ArrayList<String>();
        for (Asked a : asked) q.add(a.text);
        return new EvaluateResult(risk, "CHALLENGE", q, mv, packV, asked, nextRot);
    }

    /**
     * One question per fraud family, highest prevalence first.
     * Wording is the next unused variant of the same meaning. A later No drops that family.
     */
    static List<Asked> packQuestions(PayFeatures f, JSONObject pack, JSONObject rotation, JSONObject nextRot) {
        List<Asked> qs = new ArrayList<Asked>();
        JSONArray fams = pack != null ? pack.optJSONArray("families") : null;
        List<JSONObject> ordered = new ArrayList<JSONObject>();
        if (fams != null) {
            for (int i = 0; i < fams.length(); i++) {
                JSONObject fam = fams.optJSONObject(i);
                if (fam != null) ordered.add(fam);
            }
        }
        ordered.sort((a, b) -> Integer.compare(b.optInt("prevalence", 0), a.optInt("prevalence", 0)));
        String tw = f.timeOfDay >= 2 ? "tonight" : "today";
        String pt = f.newBeneficiary == 1 ? "stranger" : "known person";
        String packV = pack != null ? pack.optString("version", pack.optString("trendPackVersion", "")) : "";
        JSONObject seenIn = seenForPack(rotation, packV);
        JSONObject seenOut = new JSONObject();
        for (JSONObject fam : ordered) {
            List<String> lines = variantLines(fam);
            if (lines.isEmpty()) continue;
            String id = fam.optString("familyId", "");
            int idx = nextUnused(seenIn, id, lines.size(), seenOut);
            String text = fill(lines.get(idx), (int) f.amount, tw, pt);
            qs.add(new Asked(id, fam.optString("name", id), text, true, 1.0, idx));
        }
        try {
            if (nextRot != null) {
                nextRot.put("pack", packV);
                nextRot.put("seen", seenOut);
            }
        } catch (Exception ignored) { }
        if (qs.isEmpty()) {
            qs.add(new Asked("", "Safety check", "Did someone you do not know ask you to make this payment?", true, 1.0, 0));
        }
        return qs;
    }

    private static List<String> variantLines(JSONObject fam) {
        List<String> lines = new ArrayList<String>();
        JSONArray vars = fam.optJSONArray("variants");
        if (vars != null) {
            for (int i = 0; i < vars.length(); i++) {
                String s = vars.optString(i, "");
                if (!s.isEmpty()) lines.add(s);
            }
        }
        if (!lines.isEmpty()) return lines;
        JSONArray ts = fam.optJSONArray("templates");
        if (ts != null) {
            for (int i = 0; i < ts.length(); i++) {
                Object t = ts.opt(i);
                if (t instanceof String && !((String) t).isEmpty()) lines.add((String) t);
                else if (t instanceof JSONObject) {
                    String s = ((JSONObject) t).optString("text", "");
                    if (!s.isEmpty()) lines.add(s);
                }
            }
        }
        return lines;
    }

    private static String fill(String text, int amount, String timeWord, String payeeType) {
        return text.replace("{amount}", String.valueOf(amount)).replace("{timeWord}", timeWord).replace("{payeeType}", payeeType);
    }

    /** Seen indexes apply only to the pack version that produced them. */
    private static JSONObject seenForPack(JSONObject rotation, String packV) {
        if (rotation == null || !packV.equals(rotation.optString("pack", ""))) return null;
        return rotation.optJSONObject("seen");
    }

    /** Lowest variant index this user has not been shown. When all are used, start again at 0. */
    private static int nextUnused(JSONObject seenIn, String id, int n, JSONObject seenOut) {
        JSONArray seen = seenIn == null ? null : seenIn.optJSONArray(id);
        int pick = -1;
        for (int i = 0; i < n; i++) {
            if (!containsIndex(seen, i)) { pick = i; break; }
        }
        JSONArray next = new JSONArray();
        if (pick < 0) {
            pick = 0;
        } else if (seen != null) {
            for (int i = 0; i < seen.length(); i++) next.put(seen.optInt(i));
        }
        next.put(pick);
        try { seenOut.put(id, next); } catch (Exception ignored) { }
        return pick;
    }

    private static boolean containsIndex(JSONArray seen, int idx) {
        if (seen == null) return false;
        for (int i = 0; i < seen.length(); i++) {
            if (seen.optInt(i, -1) == idx) return true;
        }
        return false;
    }

    static JSONObject match(List<String> genericYesNo, PayFeatures f, JSONObject pack) {
        StringBuilder yesOnly = new StringBuilder();
        for (String a : genericYesNo) {
            if (saidYes(a)) yesOnly.append(' ').append(a.toLowerCase(Locale.US));
        }
        String all = yesOnly.toString();
        JSONObject best = null;
        int bs = 0;
        JSONArray fams = pack != null ? pack.optJSONArray("families") : null;
        if (fams != null) {
            for (int i = 0; i < fams.length(); i++) {
                JSONObject fam = fams.optJSONObject(i);
                if (fam == null) continue;
                JSONArray kws = fam.optJSONArray("keywords");
                int h = 0;
                if (kws != null) {
                    for (int k = 0; k < kws.length(); k++) {
                        String kw = kws.optString(k, "");
                        if (kw.length() >= 3 && all.contains(kw.toLowerCase(Locale.US))) h++;
                    }
                }
                if (h > bs) { bs = h; best = fam; }
            }
        }
        String tw = f.timeOfDay >= 2 ? "tonight" : "today";
        String pt = f.newBeneficiary == 1 ? "stranger" : "known person";
        String txt = "Did someone ask for your UPI PIN, OTP, or QR scan for this Rs {amount} payment?";
        if (best != null) {
            JSONArray ts = best.optJSONArray("templates");
            if (ts != null && ts.length() > 0) {
                Object t0 = ts.opt(0);
                if (t0 instanceof String) txt = (String) t0;
                else if (t0 instanceof JSONObject) txt = ((JSONObject) t0).optString("text", txt);
            }
        }
        txt = txt.replace("{amount}", String.valueOf((int) f.amount)).replace("{timeWord}", tw).replace("{payeeType}", pt);
        JSONObject out = new JSONObject();
        try {
            out.put("familyId", best != null ? best.optString("familyId") : "");
            out.put("familyName", best != null ? best.optString("name") : "");
            out.put("question", txt);
        } catch (Exception ignored) { }
        return out;
    }

    static DecideResult decide(double risk, List<Mark> marks, List<String> nA, String familyId, JSONObject pack) {
        double block = 0.85, warn = 0.6;
        if (pack != null && pack.optJSONObject("thresholds") != null) {
            JSONObject th = pack.optJSONObject("thresholds");
            block = th.optDouble("blockAbove", 0.85);
            warn = th.optDouble("warnAbove", 0.6);
        }
        double g = 0, n = 0;
        if (marks != null) {
            for (Mark m : marks) {
                if (m.yes && m.riskyYes && m.factor != null && !m.factor.isEmpty()) {
                    JSONObject hitFam = findFamily(pack, m.factor);
                    String name = hitFam != null ? hitFam.optString("name", m.factor) : m.factor;
                    String packV = pack != null ? pack.optString("version", pack.optString("trendPackVersion", "?")) : "?";
                    return new DecideResult("BLOCK", risk, 0.95, "Fraud detected — " + name, packV, m.factor);
                }
            }
        }
        for (String a : nA) {
            String low = a.toLowerCase(Locale.US);
            if (saidYes(a) && (low.contains("pin") || low.contains("otp"))) n += 0.5;
            if (saidYes(a) && (low.contains("website") || low.contains("unknown"))) n += 0.4;
        }
        g = Math.min(1, g);
        n = Math.min(1, n);
        double conf = Math.round(Math.min(1.0, risk * 0.4 + g * 0.2 + n * 0.3 + 0.1) * 100.0) / 100.0;
        String last = nA.isEmpty() ? "" : nA.get(nA.size() - 1);
        String packV = pack != null ? pack.optString("version", pack.optString("trendPackVersion", "?")) : "?";
        JSONObject fam = findFamily(pack, familyId);
        boolean hit = saidYes(last) && fam != null && keywordHit(fam, last);
        if (hit) return new DecideResult("BLOCK", risk, conf, "Fraud detected — " + fam.optString("name"), packV, familyId);
        if (conf > block) return new DecideResult("BLOCK", risk, conf, "High fraud likelihood — STOP", packV, familyId);
        if (conf > warn) return new DecideResult("WARN", risk, conf, "Looks odd. Verify payee before Pay.", packV, familyId);
        if (marks != null && !marks.isEmpty()) {
            return new DecideResult("WARN", risk, conf, "No fraud trend confirmed. Verify the payee before Pay.", packV, "");
        }
        return new DecideResult("ALLOW", risk, conf, "No strong scam signs.", packV, familyId);
    }

    static Double lrScore(PayFeatures f, JSONObject model) {
        if (model == null || !model.has("coef")) return null;
        try {
            JSONArray coef = model.getJSONArray("coef");
            double[] x = new double[]{f.amount, f.newBeneficiary, f.timeOfDay, f.deviceChange, f.locationChange, f.pastAvgAmount, f.pastFrequency};
            double z = model.optDouble("intercept", 0);
            for (int i = 0; i < coef.length() && i < x.length; i++) z += coef.getDouble(i) * x[i];
            return Math.round((1.0 / (1.0 + Math.exp(-z))) * 100.0) / 100.0;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean saidYes(String a) {
        return a != null && a.trim().toLowerCase(Locale.US).startsWith("yes");
    }

    static boolean saidNo(String a) {
        return a != null && a.trim().toLowerCase(Locale.US).startsWith("no");
    }

    static JSONObject findFamily(JSONObject pack, String id) {
        if (pack == null || id == null || id.isEmpty()) return null;
        JSONArray fams = pack.optJSONArray("families");
        if (fams == null) return null;
        for (int i = 0; i < fams.length(); i++) {
            JSONObject f = fams.optJSONObject(i);
            if (f != null && id.equals(f.optString("familyId"))) return f;
        }
        return null;
    }

    static boolean keywordHit(JSONObject fam, String last) {
        JSONArray kws = fam.optJSONArray("keywords");
        if (kws == null) return false;
        String low = last.toLowerCase(Locale.US);
        for (int i = 0; i < kws.length(); i++) {
            String k = kws.optString(i, "");
            if (k.length() >= 4) {
                String first = k.toLowerCase(Locale.US).split(" ")[0];
                if (low.contains(first)) return true;
            }
        }
        return false;
    }
}
