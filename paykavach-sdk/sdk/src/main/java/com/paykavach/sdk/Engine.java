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

        Asked(String factor, String label, String text, boolean riskyYes, double weight) {
            this.factor = factor;
            this.label = label;
            this.text = text;
            this.riskyYes = riskyYes;
            this.weight = weight;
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

    private static final String[] AMOUNT = {
            "This amount is much higher than you usually pay. Did someone push you to send it?",
            "Are you sending this much because someone told you to do it now?",
            "Is this amount bigger than your normal payments because someone is rushing you?"
    };
    private static final String[] NEW_PAYEE = {
            "Are you paying someone you have not paid before?",
            "This looks like a new beneficiary. Is that right?",
            "Is this the first time you are paying this person?"
    };
    private static final String[] NIGHT = {
            "Is someone asking you to pay at this late hour?",
            "Did someone tell you this payment cannot wait until daytime?",
            "Are you paying now because someone is rushing you tonight?"
    };
    private static final String[] DEVICE = {
            "Are you paying from a phone you do not usually use?",
            "Did you switch to a new device for this payment?",
            "Is this payment being made from a new phone?"
    };
    private static final String[] LOCATION = {
            "Are you paying from a place you do not usually use?",
            "Is this payment happening away from your normal location?",
            "Have you changed location for this payment?"
    };
    private static final String[] UNUSUAL = {
            "This payment looks unusual for you. Did someone ask you to make it?",
            "Something about this payment does not match your habit. Is someone pushing you to pay?",
            "Does this payment feel out of the ordinary because someone told you to send it?"
    };

    static EvaluateResult evaluate(PayFeatures f, JSONObject model, JSONObject pack) {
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
        List<Asked> asked = questionsFor(f);
        List<String> q = new ArrayList<String>();
        for (Asked a : asked) q.add(a.text);
        return new EvaluateResult(risk, "CHALLENGE", q, mv, packV, asked);
    }

    /** Factors that raised this score. Each call picks a fresh wording; the list is then fixed. */
    static List<Asked> questionsFor(PayFeatures f) {
        int salt = (int) (System.nanoTime() ^ (System.currentTimeMillis() << 8));
        double avg = Math.max(f.pastAvgAmount, 1);
        List<Asked> qs = new ArrayList<Asked>();
        int slot = 0;
        if (f.amount > 3 * avg) qs.add(ask("amount", "About this amount", AMOUNT, salt, slot++, 0.40));
        if (f.newBeneficiary == 1) qs.add(ask("new_payee", "New payee", NEW_PAYEE, salt, slot++, 0.30));
        if (f.timeOfDay >= 2) qs.add(ask("night", "Time of this payment", NIGHT, salt, slot++, 0.20));
        if (f.deviceChange == 1) qs.add(ask("device", "New device", DEVICE, salt, slot++, 0.25));
        if (f.locationChange == 1) qs.add(ask("location", "New place", LOCATION, salt, slot++, 0.25));
        if (qs.isEmpty()) qs.add(ask("unusual", "Unusual payment", UNUSUAL, salt, slot, 0.40));
        return qs;
    }

    private static Asked ask(String factor, String label, String[] lines, int salt, int slot, double weight) {
        String text = lines[Math.floorMod(salt + slot * 3, lines.length)];
        return new Asked(factor, label, text, true, weight);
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
                boolean risky = m.riskyYes ? m.yes : !m.yes;
                if (risky) g += m.weight;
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
