package com.paykavach.sdk;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * On-device files. Pay reads only these. Never NPCI.
 * filesDir/paykavach/model.json  — LR weights
 * filesDir/paykavach/pack.json   — fraudPack
 * filesDir/paykavach/habit.json  — locked past avg
 * filesDir/paykavach/pays.json   — local ALLOW/WARN/BLOCK list
 * filesDir/paykavach/meta.json   — last pack pull time (background only)
 */
final class Store {
    private final File dir;

    Store(Context ctx) {
        dir = new File(ctx.getFilesDir(), "paykavach");
        if (!dir.exists()) dir.mkdirs();
    }

    JSONObject read(String name) {
        File f = new File(dir, name);
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            if (n <= 0) return null;
            return new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    JSONArray readArray(String name) {
        File f = new File(dir, name);
        if (!f.exists()) return new JSONArray();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            if (n <= 0) return new JSONArray();
            return new JSONArray(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    void write(String name, Object json) {
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(String.valueOf(json).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    File dir() { return dir; }
}
