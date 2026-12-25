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

    // Per-preset priority. HIGH/NORMAL/LOW order both current-sentence
    // and prefetch assignment (low = only when higher models are busy,
    // e.g. spare the Mac). ONLY_PREFETCH never takes the current
    // sentence but is first in line for background prefetch.
    public static final int PRIORITY_ONLY_PREFETCH = -2;
    public static final int PRIORITY_LOW = -1;
    public static final int PRIORITY_NORMAL = 0;
    public static final int PRIORITY_HIGH = 1;

    public static String priorityLabel(int priority) {
        switch (priority) {
            case PRIORITY_HIGH: return "优先用";
            case PRIORITY_LOW: return "尽量少用";
            case PRIORITY_ONLY_PREFETCH: return "只提前生成";
            default: return "正常";
        }
    }

    /** Human display name for a preset. The preset name itself is a
     *  storage key (prefs ai_*_<name>), so it must never be renamed;
     *  only what the user sees goes through here. Drops the repeated
     *  （免费）tag (shown once as 免费额度 in the row value instead)
     *  and shortens vendor+product doubles. */
    public static String displayName(String name) {
        if (name == null) return "";
        switch (name) {
            case "本地 Ollama (Mac)": return "本地 Ollama";
            case "魔搭 ModelScope（免费）": return "魔搭";
            case "英伟达 NIM（免费）": return "英伟达";
            case "智谱 GLM（免费）": return "智谱";
            case "自定义 OpenAI 兼容": return "自定义接口";
            default: return name.replace("（免费）", "");
        }
    }

    // Presets: name, type, baseUrl, default model. All fields remain editable
    // per preset (overrides in prefs: ai_type_/ai_url_/ai_model_/ai_key_<name>).
    public static final String[][] PRESETS = {
        {"本地 Ollama (Mac)", TYPE_OLLAMA, "http://192.168.6.105:11434", "gemma4:e4b-mlx"},
        // MegaSeek: third-party free lane, key entered on the TV only, never in code.
        {"MegaSeek（免费）", TYPE_OPENAI, "https://api.megaseek.dev/v1", "deepseek-v4.1-flash"},
        {"DeepSeek", TYPE_OPENAI, "https://api.deepseek.com/v1", "deepseek-chat"},
        {"通义千问", TYPE_OPENAI, "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"},
        {"OpenAI", TYPE_OPENAI, "https://api.openai.com/v1", "gpt-4o-mini"},
        // Gemini free tier (AI Studio key, no card; needs a proxy exit in
        // a supported region). Flash-Lite: ~500 req/day observed 2026-12.
        // Model field editable, e.g. gemini-3.8-flash (stronger, lower quota).
        {"Gemini（免费）", TYPE_OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.5-flash-lite"},
        // Zhipu: glm-4.7-flash is the free tier (domestic direct, no card).
        // Do not rename to glm-5.3-flash / glm-4.7-flashx: those are paid.
        {"智谱 GLM（免费）", TYPE_OPENAI, "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash"},
        // ModelScope: daily 魔粒 allowance, charged per call not per token
        // (Qwen4-35B-A3B = 1/call as of 2026-12). Catalog churns; the model
        // field stays editable, e.g. deepseek-ai/DeepSeek-V4.1-Flash-1017.
        {"魔搭 ModelScope（免费）", TYPE_OPENAI, "https://api-inference.modelscope.cn/v1", "Qwen/Qwen4-35B-A3B"},
        // NVIDIA NIM free endpoints (Developer Program key, no card;
        // ~40 RPM / 10k req/day published). Catalog churns and only
        // "Free Endpoint" models are free; model field stays editable,
        // e.g. moonshotai/kimi-k3.1-pro. Needs proxy exit abroad.
        {"英伟达 NIM（免费）", TYPE_OPENAI, "https://integrate.api.nvidia.com/v1", "z-ai/glm-5.3-flash"},
        // Groq free plan (no card): very fast, but tight since the
        // 2026-12 cut — 10 RPM / 100 req/day / 8K TPM per model.
        // Model field editable, e.g. openai/gpt-oss-120b.
        {"Groq（免费）", TYPE_OPENAI, "https://api.groq.com/openai/v1", "qwen/qwen3.8-27b"},
        {"自定义 OpenAI 兼容", TYPE_OPENAI, "", ""},
    };

    // Edit-target preset shown in the settings editor rows.
    public static String providerName = PRESETS[0][0];
    public static String type = PRESETS[0][1];
    public static String baseUrl = PRESETS[0][2];
    public static String model = PRESETS[0][3];
    public static String apiKey = "";
    public static int priority = PRIORITY_NORMAL;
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
        migratePresetIndices(prefs);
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
            .putInt("ai_priority_" + providerName, priority)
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
        priority = p.priority;
    }

    /** Immutable snapshot of one preset's settings, safe to hand to a
     *  background request while the user edits the live Config. */
    public static final class Provider {
        public final String name, type, baseUrl, model, apiKey;
        public final int priority;

        Provider(String name, String type, String baseUrl, String model, String apiKey, int priority) {
            this.name = name == null ? "" : name;
            this.type = type == null ? TYPE_OPENAI : type;
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.model = model == null ? "" : model;
            this.apiKey = apiKey == null ? "" : apiKey;
            this.priority = Math.max(PRIORITY_ONLY_PREFETCH, Math.min(PRIORITY_HIGH, priority));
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
                    && apiKey.equals(o.apiKey) && priority == o.priority;
        }
        /** Short display name for the pool status line. */
        public String shortName() {
            return displayName(name);
        }
    }

    static boolean isLocalUrl(String url) {
        return url.contains("127.0.0.1") || url.contains("localhost")
                || url.contains("192.168.") || url.contains("10.0.")
                || url.matches(".*172\\.(1[6-9]|2\\d|3[01])\\..*");
    }

    /** Snapshot of the edit target (settings test-connection uses this). */
    public static Provider current() {
        return new Provider(providerName, type, baseUrl, model, apiKey, priority);
    }

    public static Provider presetProvider(int idx, SharedPreferences prefs) {
        String[] p = PRESETS[idx];
        return new Provider(p[0],
                prefs.getString("ai_type_" + p[0], p[1]),
                prefs.getString("ai_url_" + p[0], p[2]),
                prefs.getString("ai_model_" + p[0], p[3]),
                prefs.getString("ai_key_" + p[0], ""),
                prefs.getInt("ai_priority_" + p[0], PRIORITY_NORMAL));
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

    /** v0.13.1 inserted 智谱/魔搭 before 自定义 (old index 6, now 8).
     *  Pool membership and the edit target persist preset indices, so
     *  remap stored indices >= 6 once; 0-5 are unchanged. */
    static void migratePresetIndices(SharedPreferences prefs) {
        if (prefs.getBoolean("ai_pool_idx_v2", false)) {
            migratePresetIndicesV3(prefs);
            return;
        }
        SharedPreferences.Editor e = prefs.edit().putBoolean("ai_pool_idx_v2", true);
        String raw = prefs.getString("ai_pool", null);
        if (raw != null) {
            StringBuilder sb = new StringBuilder();
            for (String part : raw.split(",")) {
                try {
                    int i = Integer.parseInt(part.trim());
                    if (i >= 6) i += 2;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(i);
                } catch (Exception ignored) {}
            }
            e.putString("ai_pool", sb.toString());
        }
        int edit = prefs.getInt("ai_edit_preset", -1);
        if (edit >= 6) e.putInt("ai_edit_preset", edit + 2);
        e.apply();
        migratePresetIndicesV3(prefs);
    }

    static void migratePresetIndicesV3(SharedPreferences prefs) {
        if (prefs.getBoolean("ai_pool_idx_v3", false)) {
            migratePresetIndicesV4(prefs);
            return;
        }
        SharedPreferences.Editor e = prefs.edit().putBoolean("ai_pool_idx_v3", true);
        for (String field : new String[]{"ai_type_", "ai_url_", "ai_model_", "ai_key_"}) {
            String v = prefs.getString(field + "Gemini", null);
            if (v != null && prefs.getString(field + "Gemini（免费）", null) == null) {
                // Old default model is deprecated/routed; let the new
                // preset default apply instead of carrying it over.
                if (!(field.equals("ai_model_") && v.equals("gemini-2.5-flash"))) {
                    e.putString(field + "Gemini（免费）", v);
                }
            }
        }
        if (prefs.contains("ai_priority_Gemini")
                && !prefs.contains("ai_priority_Gemini（免费）")) {
            e.putInt("ai_priority_Gemini（免费）",
                    prefs.getInt("ai_priority_Gemini", PRIORITY_NORMAL));
        }
        String raw = prefs.getString("ai_pool", null);
        if (raw != null) {
            StringBuilder sb = new StringBuilder();
            for (String part : raw.split(",")) {
                try {
                    int i = Integer.parseInt(part.trim());
                    if (i >= 8) i += 1;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(i);
                } catch (Exception ignored) {}
            }
            e.putString("ai_pool", sb.toString());
        }
        int edit = prefs.getInt("ai_edit_preset", -1);
        if (edit >= 8) e.putInt("ai_edit_preset", edit + 1);
        e.apply();
        migratePresetIndicesV4(prefs);
    }

    // Groq inserted before 自定义: old index 9 (自定义) becomes 10.
    static void migratePresetIndicesV4(SharedPreferences prefs) {
        if (prefs.getBoolean("ai_pool_idx_v4", false)) return;
        SharedPreferences.Editor e = prefs.edit().putBoolean("ai_pool_idx_v4", true);
        String raw = prefs.getString("ai_pool", null);
        if (raw != null) {
            StringBuilder sb = new StringBuilder();
            for (String part : raw.split(",")) {
                try {
                    int i = Integer.parseInt(part.trim());
                    if (i >= 9) i += 1;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(i);
                } catch (Exception ignored) {}
            }
            e.putString("ai_pool", sb.toString());
        }
        int edit = prefs.getInt("ai_edit_preset", -1);
        if (edit >= 9) e.putInt("ai_edit_preset", edit + 1);
        e.apply();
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
