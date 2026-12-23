package com.hermes.skydive;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Minimal OpenAI-compatible /chat/completions client (OpenRouter, Ollama Cloud, Gemini, Kimi, custom). */
public class LlmClient {

    public static String chat(String baseUrl, String apiKey, String model, JSONArray messages, int maxTokens) throws Exception {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (url.isEmpty()) throw new IOException("No base URL configured");
        if (!url.endsWith("/chat/completions")) url = url + "/chat/completions";

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + (apiKey == null ? "" : apiKey.trim()));
        c.setRequestProperty("HTTP-Referer", "https://skydive.local");
        c.setRequestProperty("X-Title", "Skydive Android");

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", 0.1);
        body.put("max_tokens", maxTokens);

        byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = c.getOutputStream()) {
            os.write(out);
        }

        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = readAll(is);
        if (code >= 400) throw new IOException("HTTP " + code + ": " + trunc(resp, 400));

        JSONObject j = new JSONObject(resp);
        JSONArray choices = j.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IOException("No choices in response: " + trunc(resp, 300));
        JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
        if (msg == null) throw new IOException("No message in response");
        Object content = msg.opt("content");
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray arr = (JSONArray) content;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p != null) {
                    String t = p.optString("text", "");
                    if (!t.isEmpty()) sb.append(t);
                }
            }
            return sb.toString();
        }
        return String.valueOf(content);
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    static String trunc(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}
