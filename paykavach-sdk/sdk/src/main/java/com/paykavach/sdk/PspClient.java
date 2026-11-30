package com.paykavach.sdk;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Talks only to PSP. Never NPCI. Background use only — not during evaluate(). */
final class PspClient {
    private final String base;

    PspClient(String pspBaseUrl) {
        this.base = pspBaseUrl.endsWith("/") ? pspBaseUrl.substring(0, pspBaseUrl.length() - 1) : pspBaseUrl;
    }

    JSONObject get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestMethod("GET");
        return read(c);
    }

    JSONObject post(String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        byte[] raw = body.toString().getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(raw.length);
        OutputStream os = c.getOutputStream();
        os.write(raw);
        os.close();
        return read(c);
    }

    private static JSONObject read(HttpURLConnection c) throws Exception {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) return new JSONObject();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        String s = bos.toString("UTF-8");
        return s.isEmpty() ? new JSONObject() : new JSONObject(s);
    }
}
