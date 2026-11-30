package com.paykavach.sdk;

import java.util.Collections;
import java.util.List;

public class EvaluateResult {
    public final double risk;
    /** ALLOW or CHALLENGE */
    public final String decision;
    public final List<String> stage1;
    public final String modelVersion;
    public final String packVersion;
    /** Factor checks for this payment. Empty on ALLOW. Wording is already chosen. */
    final List<Engine.Asked> asked;

    public EvaluateResult(double risk, String decision, List<String> stage1, String modelVersion, String packVersion) {
        this(risk, decision, stage1, modelVersion, packVersion, null);
    }

    EvaluateResult(double risk, String decision, List<String> stage1, String modelVersion, String packVersion, List<Engine.Asked> asked) {
        this.risk = risk;
        this.decision = decision;
        this.stage1 = stage1 == null ? Collections.emptyList() : stage1;
        this.modelVersion = modelVersion;
        this.packVersion = packVersion;
        this.asked = asked == null ? Collections.<Engine.Asked>emptyList() : asked;
    }

    public boolean needsQuestions() {
        return "CHALLENGE".equals(decision);
    }
}
