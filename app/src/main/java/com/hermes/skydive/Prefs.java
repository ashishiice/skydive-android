package com.hermes.skydive;

import android.content.Context;
import android.content.SharedPreferences;

public class Prefs {
    public static final String[] PRESET_NAMES = {
            "OpenRouter", "Ollama Cloud", "Google Gemini (OpenAI-compat)", "Kimi / Moonshot", "Custom"
    };
    public static final String[] PRESET_URLS = {
            "https://openrouter.ai/api/v1",
            "https://ollama.com/v1",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "https://api.moonshot.ai/v1",
            "http://192.168.1.5:11434/v1"
    };
    public static final String[] PRESET_MODELS = {
            "google/gemini-3.8-flash",
            "deepseek-v4.1-flash:1214",
            "gemini-3.5-flash",
            "kimi-k2.6",
            "llama3.2-vision"
    };

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences("skydive", Context.MODE_PRIVATE);
    }

    public String baseUrl() {
        return sp.getString("baseUrl", PRESET_URLS[0]);
    }

    public String apiKey() {
        return sp.getString("apiKey", "");
    }

    public String model() {
        return sp.getString("model", PRESET_MODELS[0]);
    }

    public boolean vision() {
        return sp.getBoolean("vision", true);
    }

    public boolean confirm() {
        return sp.getBoolean("confirm", true);
    }

    public int maxSteps() {
        return sp.getInt("maxSteps", 15);
    }

    public void save(String baseUrl, String apiKey, String model, boolean vision, boolean confirm, int maxSteps) {
        sp.edit()
                .putString("baseUrl", baseUrl.trim())
                .putString("apiKey", apiKey.trim())
                .putString("model", model.trim())
                .putBoolean("vision", vision)
                .putBoolean("confirm", confirm)
                .putInt("maxSteps", Math.max(1, Math.min(maxSteps, 40)))
                .apply();
    }
}
