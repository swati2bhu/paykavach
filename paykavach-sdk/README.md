# PayKavach Android SDK (AAR)

On-device UPI fraud kit. The host app scores Pay locally. PSP is used only for pull model, pull pack, and report fraud. NPCI is never called from this kit.

## Build the AAR

1. Open folder `D:\paykavach_V1\paykavach-sdk` in Android Studio.
2. Gradle: `:sdk:assembleRelease`
3. Output: `sdk/build/outputs/aar/sdk-release.aar`

Rename that file to `paykavach-sdk-v1.aar` when you share it.

## Host app integration

```gradle
implementation files("libs/paykavach-sdk-v1.aar")
```

```java
PayKavach.init(context, "https://psp.example.com", "psp-your-id");

// background (Wi-Fi / app open) — not inside Pay
PayKavach.get().pullPack();
PayKavach.get().pullModel();

PayFeatures f = new PayFeatures();
f.amount = 5000;
f.newBeneficiary = 1;
f.timeOfDay = 2;
f.deviceChange = 1;
f.locationChange = 1;
EvaluateResult ev = PayKavach.get().evaluate(f);
if (!ev.needsQuestions()) {
    // ALLOW — continue UPI
} else {
    String q = PayKavach.get().currentQuestion();
    // show Yes/No, then:
    String next = PayKavach.get().answer(false);
    if (next.isEmpty()) {
        DecideResult d = PayKavach.get().decide();
        // d.decision = ALLOW | WARN | BLOCK
    }
}

// only if user or bank marks fraud
PayKavach.get().reportFraud();
```

On-device files (after first pull): `filesDir/paykavach/model.json`, `pack.json`, `habit.json`, `pays.json`.

See `docs/PayKavach-PSP-TSD.md` for the full PSP API the bank must host.
