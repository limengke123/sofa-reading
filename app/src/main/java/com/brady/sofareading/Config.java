package com.brady.sofareading;

import android.content.SharedPreferences;

/** AI provider configuration: baked-in local default, editable in-app (menu key). */
public final class Config {
    public static final String TYPE_OLLAMA = "ollama";
    public static final String TYPE_OPENAI = "openai";

    // Presets: name, type, baseUrl, default model. All fields remain editable.
    public static final String[][] PRESETS = {
        {"本地 Ollama (Mac)", TYPE_OLLAMA, "http://192.168.6.105:11434", "gemma4:e4b-mlx"},
        // MegaSeek: third-party free lane, key entered on the TV only, never in code.
        {"MegaSeek（免费）", TYPE_OPENAI, "https://api.megaseek.dev/v1", "deepseek-v4.1-flash"},
        {"DeepSeek", TYPE_OPENAI, "https://api.deepseek.com/v1", "deepseek-chat"},
        {"通义千问", TYPE_OPENAI, "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"},
        {"OpenAI", TYPE_OPENAI, "https://api.openai.com/v1", "gpt-4o-mini"},
        {"Gemini", TYPE_OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"},
        {"自定义 OpenAI 兼容", TYPE_OPENAI, "", ""},
    };

    public static String providerName = PRESETS[0][0];
    public static String type = PRESETS[0][1];
    public static String baseUrl = PRESETS[0][2];
    public static String model = PRESETS[0][3];
    public static String apiKey = "";
    public static final String KEEP_ALIVE = "30m";

    private Config() {}

    public static boolean isOllama() { return TYPE_OLLAMA.equals(type); }

    public static void load(SharedPreferences prefs) {
        providerName = prefs.getString("ai_provider", providerName);
        type = prefs.getString("ai_type", type);
        baseUrl = prefs.getString("ai_base_url", baseUrl);
        model = prefs.getString("ai_model", model);
        apiKey = prefs.getString("ai_key_" + providerName, "");
    }

    public static void save(SharedPreferences prefs) {
        prefs.edit()
            .putString("ai_provider", providerName)
            .putString("ai_type", type)
            .putString("ai_base_url", baseUrl)
            .putString("ai_model", model)
            .putString("ai_key_" + providerName, apiKey)
            .apply();
    }

    public static int presetIndex() {
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESETS[i][0].equals(providerName)) return i;
        }
        return PRESETS.length - 1;
    }

    public static void applyPreset(int idx, SharedPreferences prefs) {
        String[] p = PRESETS[idx];
        providerName = p[0];
        type = p[1];
        baseUrl = p[2];
        model = p[3];
        apiKey = prefs.getString("ai_key_" + providerName, "");
    }

    /** Immutable snapshot of one provider's settings, safe to hand to a
     *  background request while the user edits the live Config. */
    public static final class Provider {
        public final String name, type, baseUrl, model, apiKey;

        Provider(String name, String type, String baseUrl, String model, String apiKey) {
            this.name = name == null ? "" : name;
            this.type = type == null ? TYPE_OPENAI : type;
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.model = model == null ? "" : model;
            this.apiKey = apiKey == null ? "" : apiKey;
        }

        public boolean isOllama() { return TYPE_OLLAMA.equals(type); }
        public boolean usable() { return !baseUrl.isEmpty() && !model.isEmpty(); }
        public boolean sameAs(Provider o) {
            return o != null && name.equals(o.name) && type.equals(o.type)
                    && baseUrl.equals(o.baseUrl) && model.equals(o.model)
                    && apiKey.equals(o.apiKey);
        }
    }

    public static Provider current() {
        return new Provider(providerName, type, baseUrl, model, apiKey);
    }

    public static Provider presetProvider(int idx, SharedPreferences prefs) {
        String[] p = PRESETS[idx];
        return new Provider(p[0], p[1], p[2], p[3],
                prefs.getString("ai_key_" + p[0], ""));
    }

    /**
     * The other lane for dual-lane prefetch: if the primary is local, the
     * secondary is the first cloud preset with a stored key (MegaSeek first,
     * it is free); if the primary is cloud, the secondary is local Ollama.
     * Returns null when no cloud key has been entered yet.
     */
    public static Provider secondary(SharedPreferences prefs) {
        Provider cur = current();
        boolean curLocal = cur.isOllama()
                || cur.baseUrl.contains("127.0.0.1")
                || cur.baseUrl.contains("localhost")
                || cur.baseUrl.contains(":11434");
        if (!curLocal) return presetProvider(0, prefs);
        for (int i = 1; i <= 5; i++) {
            Provider p = presetProvider(i, prefs);
            if (!p.apiKey.isEmpty()) return p;
        }
        return null;
    }
}
