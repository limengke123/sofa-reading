package com.brady.sofareading;

/** Baked-in defaults. Change these two lines and rebuild; no in-app setup needed. */
public final class Config {
    /** Local LLM provider base URL, e.g. http://192.168.6.10:11434 (Ollama). */
    public static final String DEFAULT_BASE_URL = "";
    /** Ollama model name, e.g. qwen3:8b */
    public static final String DEFAULT_MODEL = "qwen3:8b";
    /** Keep the model resident in Mac memory between sentences. */
    public static final String KEEP_ALIVE = "30m";
    private Config() {}
}
