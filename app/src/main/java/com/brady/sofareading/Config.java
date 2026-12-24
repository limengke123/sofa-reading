package com.brady.sofareading;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * AI model pool configuration. Each preset (local Ollama, MegaSeek, ...)
 * keeps its own type/baseUrl/model/key overrides; the user checks any
 * subset into the pool and the scheduler hands queued sentences to
 * whichever pooled model is free. No primary/secondary distinction.
 * The static fields hold the preset currently being edited in settings.
 */
public final class Config {
    public static final String TYPE_OLLAMA = "ollama";
    public static final String TYPE_OPENAI = "openai";

    // Presets: name, type, baseUrl, default model. All fields remain editable
    // per preset (overrides in prefs: ai_type_/ai_url_/ai_model_/ai_key_<name>).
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

    // Edit-target preset shown in the settings editor rows.
    public static String providerName = PRESETS[0][0];
    public static String type = PRESETS[0][1];
    public static String baseUrl = PRESETS[0][2];
    public static String model = PRESETS[0][3];
    public static String apiKey = "";
    public static final String KEEP_ALIVE = "30m";

    private Config() {}

    public static boolean isOllama() { return TYPE_OLLAMA.equals(type); }

    public static void load(SharedPreferences prefs) {
        // Migrate pre-pool single-provider settings into per-preset overrides.
        String legacyName = prefs.getString("ai_provider", PRESETS[0][0]);
        if (!prefs.contains("ai_url_" + legacyName) && prefs.contains("ai_base_url")) {
            prefs.edit()
                .putString("ai_type_" + legacyName, prefs.getString("ai_type", TYPE_OLLAMA))
                .putString("ai_url_" + legacyName, prefs.getString("ai_base_url", ""))
                .putString("ai_model_" + legacyName, prefs.getString("ai_model", ""))
                .apply();
        }
        int editIdx = prefs.getInt("ai_edit_preset", indexOfName(legacyName));
        if (editIdx < 0 || editIdx >= PRESETS.length) editIdx = 0;
        applyPreset(editIdx, prefs);
        ensurePool(prefs, indexOfName(legacyName));
    }

    /** Persist the edit target's fields as its per-preset overrides. */
    public static void save(SharedPreferences prefs) {
        prefs.edit()
            .putString("ai_type_" + providerName, type)
            .putString("ai_url_" + providerName, baseUrl)
            .putString("ai_model_" + providerName, model)
            .putString("ai_key_" + providerName, apiKey)
            .putInt("ai_edit_preset", presetIndex())
            // Legacy mirrors, kept so a downgrade still finds its config.
            .putString("ai_provider", providerName)
            .putString("ai_type", type)
            .putString("ai_base_url", baseUrl)
            .putString("ai_model", model)
            .apply();
    }

    public static int indexOfName(String name) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESETS[i][0].equals(name)) return i;
        }
        return PRESETS.length - 1;
    }

    public static int presetIndex() { return indexOfName(providerName); }

    /** Load a preset (with its overrides) into the edit-target fields.
     *  Callers switching the edit target should save() first. */
    public static void applyPreset(int idx, SharedPreferences prefs) {
        Provider p = presetProvider(idx, prefs);
        providerName = p.name;
        type = p.type;
        baseUrl = p.baseUrl;
        model = p.model;
        apiKey = p.apiKey;
    }

    /** Immutable snapshot of one preset's settings, safe to hand to a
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
        /** Ready to take work: configured, and a key present unless the
         *  endpoint is local (Ollama / LM Studio style, no key needed). */
        public boolean ready() {
            return usable() && (isOllama() || !apiKey.isEmpty() || isLocalUrl(baseUrl));
        }
        public boolean sameAs(Provider o) {
            return o != null && name.equals(o.name) && type.equals(o.type)
                    && baseUrl.equals(o.baseUrl) && model.equals(o.model)
                    && apiKey.equals(o.apiKey);
        }
        /** Short display name for the pool status line. */
        public String shortName() {
            return name.replace("（免费）", "").replace(" (Mac)", "")
                    .replace("自定义 OpenAI 兼容", "自定义");
        }
    }

    static boolean isLocalUrl(String url) {
        return url.contains("127.0.0.1") || url.contains("localhost")
                || url.contains("192.168.") || url.contains("10.0.")
                || url.matches(".*172\\.(1[6-9]|2\\d|3[01])\\..*");
    }

    /** Snapshot of the edit target (settings test-connection uses this). */
    public static Provider current() {
        return new Provider(providerName, type, baseUrl, model, apiKey);
    }

    public static Provider presetProvider(int idx, SharedPreferences prefs) {
        String[] p = PRESETS[idx];
        return new Provider(p[0],
                prefs.getString("ai_type_" + p[0], p[1]),
                prefs.getString("ai_url_" + p[0], p[2]),
                prefs.getString("ai_model_" + p[0], p[3]),
                prefs.getString("ai_key_" + p[0], ""));
    }

    // ---------- pool membership ----------

    /** Enabled preset indices, persisted as "0,1,3" in ai_pool. */
    public static TreeSet<Integer> enabledIndices(SharedPreferences prefs) {
        TreeSet<Integer> out = new TreeSet<>();
        String raw = prefs.getString("ai_pool", "");
        for (String part : raw.split(",")) {
            try {
                int i = Integer.parseInt(part.trim());
                if (i >= 0 && i < PRESETS.length) out.add(i);
            } catch (Exception ignored) {}
        }
        return out;
    }

    public static boolean isEnabled(int idx, SharedPreferences prefs) {
        return enabledIndices(prefs).contains(idx);
    }

    /** Toggle pool membership. Returns false when refusing to disable the
     *  last enabled model. */
    public static boolean setEnabled(int idx, boolean on, SharedPreferences prefs) {
        TreeSet<Integer> set = enabledIndices(prefs);
        if (on) set.add(idx);
        else {
            if (set.size() <= 1 && set.contains(idx)) return false;
            set.remove(idx);
        }
        StringBuilder sb = new StringBuilder();
        for (int i : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(i);
        }
        prefs.edit().putString("ai_pool", sb.toString()).apply();
        return true;
    }

    /** First-run pool: the previously selected provider plus its old
     *  counterpart (local <-> first cloud preset with a key), matching the
     *  former dual-lane behaviour until the user changes the checks. */
    static void ensurePool(SharedPreferences prefs, int legacyIdx) {
        if (prefs.contains("ai_pool")) return;
        TreeSet<Integer> set = new TreeSet<>();
        set.add(Math.max(0, legacyIdx));
        Provider legacy = presetProvider(Math.max(0, legacyIdx), prefs);
        boolean legacyLocal = legacy.isOllama() || isLocalUrl(legacy.baseUrl);
        if (legacyLocal) {
            for (int i = 1; i < PRESETS.length; i++) {
                if (!presetProvider(i, prefs).apiKey.isEmpty()) { set.add(i); break; }
            }
        } else {
            set.add(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(i);
        }
        prefs.edit().putString("ai_pool", sb.toString()).apply();
    }

    /** Pooled models ready to take work right now. */
    public static List<Provider> pool(SharedPreferences prefs) {
        List<Provider> out = new ArrayList<>();
        for (int i : enabledIndices(prefs)) {
            Provider p = presetProvider(i, prefs);
            if (p.ready()) out.add(p);
        }
        return out;
    }
}
