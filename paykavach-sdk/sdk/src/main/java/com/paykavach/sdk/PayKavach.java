package com.paykavach.sdk;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * PayKavach on-device kit. UPI apps embed this AAR.
 * Pay path: evaluate → answer → decide. Zero NPCI calls.
 * Background: pullModel, pullPack, reportFraud → PSP only.
 */
public final class PayKavach {
    private static PayKavach inst;
    private final Store store;
    private final PspClient psp;
    private final String pspId;
    private PayFeatures lastFeatures;
    private double risk;
    private List<String> stage1 = new ArrayList<String>();
    private List<Engine.Asked> asked = new ArrayList<Engine.Asked>();
    private int si;
    private final List<String> gA = new ArrayList<String>();
    private final List<Engine.Mark> marks = new ArrayList<Engine.Mark>();
    private final List<String> nA = new ArrayList<String>();
    private String familyId = "";
    private String currentQuestion = "";
    private boolean inFollowUp;
    private DecideResult lastDecide;

    private PayKavach(Context ctx, String pspBaseUrl, String pspId) {
        this.store = new Store(ctx.getApplicationContext());
        this.psp = new PspClient(pspBaseUrl);
        this.pspId = pspId == null ? "psp-demo-01" : pspId;
    }

    public static synchronized PayKavach init(Context ctx, String pspBaseUrl, String pspId) {
        inst = new PayKavach(ctx, pspBaseUrl, pspId);
        return inst;
    }

    public static PayKavach get() {
        if (inst == null) throw new IllegalStateException("Call PayKavach.init first");
        return inst;
    }

    /** On-device. Does not call PSP or NPCI. */
    public EvaluateResult evaluate(PayFeatures in) {
        JSONObject habit = store.read("habit.json");
        if (habit != null) {
            in.pastAvgAmount = habit.optDouble("avg", in.pastAvgAmount);
            in.pastFrequency = habit.optInt("freq", in.pastFrequency);
        }
        lastFeatures = in;
        gA.clear();
        marks.clear();
        nA.clear();
        familyId = "";
        inFollowUp = false;
        lastDecide = null;
        EvaluateResult r = Engine.evaluate(in, store.read("model.json"), store.read("pack.json"), store.read("qrot.json"));
        if (r.rotation != null && r.rotation.length() > 0) store.write("qrot.json", r.rotation);
        risk = r.risk;
        stage1 = new ArrayList<String>(r.stage1);
        asked = new ArrayList<Engine.Asked>(r.asked);
        si = 0;
        currentQuestion = stage1.isEmpty() ? "" : stage1.get(0);
        if ("ALLOW".equals(r.decision)) remember("ALLOW");
        return r;
    }

    public String currentQuestion() { return currentQuestion; }

    /**
     * Record Yes/No on the current fraud-family question.
     * Yes confirms that family and returns empty (call decide()).
     * No drops that family and returns the next trend, or empty when none remain.
     */
    public String answer(boolean yes) {
        String line = (yes ? "Yes. " : "No. ") + currentQuestion;
        if (si < asked.size()) {
            Engine.Asked q = asked.get(si);
            marks.add(new Engine.Mark(q.factor, yes, q.riskyYes, q.weight));
            gA.add(line);
            if (yes) {
                familyId = q.factor;
                currentQuestion = "";
                return "";
            }
            si++;
            if (si < stage1.size()) {
                currentQuestion = stage1.get(si);
                return currentQuestion;
            }
        }
        currentQuestion = "";
        return "";
    }

    public boolean readyToDecide() {
        return currentQuestion.isEmpty() && !marks.isEmpty();
    }

    /** On-device. Does not call PSP or NPCI. */
    public DecideResult decide() {
        lastDecide = Engine.decide(risk, marks, nA, familyId, store.read("pack.json"));
        remember(lastDecide.decision);
        return lastDecide;
    }

    /** Background. GET /model/current */
    public JSONObject pullModel() throws Exception {
        JSONObject m = psp.get("/model/current");
        store.write("model.json", m);
        if (m.has("pastAvgAmount") && !m.isNull("pastAvgAmount")) {
            JSONObject h = new JSONObject();
            h.put("avg", Math.round(m.optDouble("pastAvgAmount")));
            h.put("freq", m.optInt("pastFrequency", 0));
            store.write("habit.json", h);
        }
        return m;
    }

    /** One day. App-open refresh. Not used by evaluate, answer, or decide. */
    public static final long PACK_REFRESH_MS = 24L * 60L * 60L * 1000L;

    /**
     * Background. Downloads the fraud pack only when the saved copy is missing
     * or older than {@link #PACK_REFRESH_MS}. Pay never calls this.
     * Returns the saved pack with <code>fromCache: true</code> when no download was needed.
     */
    public JSONObject pullPackIfDue() throws Exception {
        JSONObject meta = store.read("meta.json");
        long last = meta == null ? 0L : meta.optLong("packAt", 0L);
        JSONObject cached = store.read("pack.json");
        if (cached != null && System.currentTimeMillis() - last < PACK_REFRESH_MS) {
            cached.put("fromCache", true);
            return cached;
        }
        return pullPack();
    }

    /** Background. GET /psp/trendPack. Saves pack.json and the pull time. */
    public JSONObject pullPack() throws Exception {
        JSONObject t = psp.get("/psp/trendPack");
        store.write("pack.json", t);
        JSONObject meta = store.read("meta.json");
        if (meta == null) meta = new JSONObject();
        meta.put("packAt", System.currentTimeMillis());
        store.write("meta.json", meta);
        return t;
    }

    /** Background. POST /psp/outcome. Pay must already have decided. */
    public JSONObject reportFraud() throws Exception {
        if (lastDecide == null) throw new IllegalStateException("decide() first");
        JSONObject body = new JSONObject();
        body.put("pspId", pspId);
        body.put("familyId", lastDecide.familyId == null ? "" : lastDecide.familyId);
        body.put("risk", lastDecide.risk);
        body.put("confidence", lastDecide.confidence);
        body.put("decision", lastDecide.decision);
        body.put("trendPackVersion", lastDecide.packVersion == null ? "" : lastDecide.packVersion);
        return psp.post("/psp/outcome", body);
    }

    public JSONObject pullPatternToPsp() throws Exception {
        JSONObject body = new JSONObject();
        body.put("pays", store.readArray("pays.json"));
        return psp.post("/psp/pattern", body);
    }

    public double lockedPastAvg() {
        JSONObject h = store.read("habit.json");
        return h == null ? 800 : h.optDouble("avg", 800);
    }

    public String packVersion() {
        JSONObject p = store.read("pack.json");
        return p == null ? "?" : p.optString("version", p.optString("trendPackVersion", "?"));
    }

    public FileHint storageHint() {
        return new FileHint(store.dir().getAbsolutePath());
    }

    private void remember(String dec) {
        if (lastFeatures == null) return;
        try {
            JSONArray pays = store.readArray("pays.json");
            JSONObject row = new JSONObject();
            row.put("amount", lastFeatures.amount);
            row.put("newBeneficiary", lastFeatures.newBeneficiary);
            row.put("timeOfDay", lastFeatures.timeOfDay);
            row.put("decision", dec);
            JSONArray next = new JSONArray();
            next.put(row);
            for (int i = 0; i < pays.length() && i < 19; i++) next.put(pays.get(i));
            store.write("pays.json", next);
        } catch (Exception ignored) { }
    }

    public static final class FileHint {
        public final String folder;
        public FileHint(String folder) { this.folder = folder; }
    }
}
