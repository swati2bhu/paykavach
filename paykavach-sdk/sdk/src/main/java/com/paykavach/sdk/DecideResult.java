package com.paykavach.sdk;

public class DecideResult {
    public final String decision;
    public final double risk;
    public final double confidence;
    public final String reason;
    public final String packVersion;
    public final String familyId;

    public DecideResult(String decision, double risk, double confidence, String reason, String packVersion, String familyId) {
        this.decision = decision;
        this.risk = risk;
        this.confidence = confidence;
        this.reason = reason;
        this.packVersion = packVersion;
        this.familyId = familyId;
    }
}
