package com.paykavach.sdk;

import org.json.JSONObject;
import java.util.Collections;
import java.util.List;

public class EvaluateResult {
    public final double risk;
    /** ALLOW or CHALLENGE */
    public final String decision;
    public final List<String> stage1;
    public final String modelVersion;
    public final String packVersion;
    /** Family questions for this payment, highest prevalence first. Empty on ALLOW. */
    final List<Engine.Asked> asked;
    /** Variant index used for each family, so the next payment picks different words. */
    final JSONObject rotation;

    public EvaluateResult(double risk, String decision, List<String> stage1, String modelVersion, String packVersion) {
        this(risk, decision, stage1, modelVersion, packVersion, null, null);
    }

    EvaluateResult(double risk, String decision, List<String> stage1, String modelVersion, String packVersion, List<Engine.Asked> asked, JSONObject rotation) {
        this.risk = risk;
        this.decision = decision;
        this.stage1 = stage1 == null ? Collections.emptyList() : stage1;
        this.modelVersion = modelVersion;
        this.packVersion = packVersion;
        this.asked = asked == null ? Collections.<Engine.Asked>emptyList() : asked;
        this.rotation = rotation == null ? new JSONObject() : rotation;
    }

    public boolean needsQuestions() {
        return "CHALLENGE".equals(decision);
    }
}
