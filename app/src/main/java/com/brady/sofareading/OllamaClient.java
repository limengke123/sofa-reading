package com.brady.sofareading;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
* Streaming client for a local Ollama server (POST /api/chat, NDJSON stream).
* One call per sentence; the reply is split into 翻译/拆解/扩展 by markers.
*/
public class OllamaClient {
public interface Listener {
void onToken(String fullTextSoFar);
void onDone(String fullText);
void onError(String message);
}

private volatile HttpURLConnection active;
private volatile boolean cancelled;
final Config.Provider provider;

public OllamaClient() { this(Config.current()); }
public OllamaClient(Config.Provider provider) { this.provider = provider; }

public void cancel() {
cancelled = true;
HttpURLConnection c = active;
if (c!= null) c.disconnect();
}

public static String systemPrompt() {
return "你是一位英语精读老师，学生词汇量约 B2，听力和口语较弱，目标是工作会议和电话沟通。"
+ "每次只讲解用户给出的当前句，结合段落上下文理解，但不要总结整段。"
+ "拆解要详细、深入，宁可多讲也不要泛泛而谈；但太基础的词（B2 以下常识词）和太简单的语法不要写出来，跳过。"
+ "严格按下面两个标记分段输出，不要输出标记以外的前言或结语：\n"
+ "\u3010拆解\u3011\n"
+ "用 Markdown 小标题组织，依次输出：\n### 结构\n把句子按意群切开，逐块说明主干、从句、修饰成分各自的作用，长句要画出层次。\n"
+ "### 好表达\n挑 2-4 个值得学的词组、搭配或句型，用列表输出：- **表达**：中文意思，为什么地道。每个表达下用引用行给 2 个例句：> 例句：英文（简短中文），一个工作场景、一个生活场景。\n"
+ "### 语法点\n如有值得注意的时态、语气、省略、倒装等，单独点明；没有就省略这一节。\n"
+ "\u3010翻译扩展\u3011\n"
+ "用 Markdown 小标题组织：\n### 翻译\n> 自然的中文意译（难句在引用外补直译对照）\n"
+ "### 扩展\n作者为什么这么写、背后的背景或潜台词，以及一个可替换的说法或仿写句式，让学生能套用到自己的工作表达里。\n"
+ "总长度 600-900 字，用中文讲解，英文例句保留英文。";
}

public static String userPrompt(String articleTitle, String section, String paragraph, String sentence) {
return "文章：" + articleTitle + (section == null || section.isEmpty()? "": "\n章节：" + section)
+ "\n段落上下文：" + paragraph
+ "\n当前句：" + sentence
+ "\n请按标记格式讲解当前句。";
}

/** Blocking; call from a background thread. One instance per request, so
*  dual-lane prefetch can run two providers concurrently and cancel each
*  independently. cancel() before explain() also takes effect. */
public void explain(String paragraph, String sentence, String title, String section, Listener listener) {
if (cancelled) return;
if (provider.baseUrl.isEmpty()) {
listener.onError("还没配置 AI 地址，按菜单键打开设置");
return;
}
if (provider.model.isEmpty()) {
listener.onError("还没配置模型名，按菜单键打开设置");
return;
}
try {
if (provider.isOllama()) explainOllama(paragraph, sentence, title, section, listener);
else explainOpenAi(paragraph, sentence, title, section, listener);
} catch (Exception e) {
if (!cancelled) listener.onError("连不上 AI（" + provider.name + "）：" + e.getMessage());
} finally {
active = null;
}
}

private JSONArray messages(String paragraph, String sentence, String title, String section) throws Exception {
JSONArray msgs = new JSONArray();
msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt()));
msgs.put(new JSONObject().put("role", "user")
.put("content", userPrompt(title, section, paragraph, sentence)));
return msgs;
}

private HttpURLConnection post(String path, JSONObject body, boolean auth) throws Exception {
URL url = new URL(provider.baseUrl.replaceAll("/+$", "") + path);
HttpURLConnection conn = (HttpURLConnection) url.openConnection();
active = conn;
conn.setRequestMethod("POST");
conn.setConnectTimeout(8000);
conn.setReadTimeout(120000);
conn.setDoOutput(true);
conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
conn.setRequestProperty("User-Agent", "SofaReading/0.9.0 (Android TV)");
if (auth && !provider.apiKey.isEmpty()) {
conn.setRequestProperty("Authorization", "Bearer " + provider.apiKey);
}
if (cancelled) { conn.disconnect(); throw new java.io.IOException("cancelled"); }
byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
try (OutputStream os = conn.getOutputStream()) { os.write(payload); }
return conn;
}

private String errorBody(HttpURLConnection conn) {
try (BufferedReader br = new BufferedReader(
new InputStreamReader(conn.getErrorStream(), StandardCharsets.UTF_8))) {
StringBuilder sb = new StringBuilder();
String line;
while ((line = br.readLine()) != null && sb.length() < 300) sb.append(line);
return sb.toString();
} catch (Exception e) { return ""; }
}

private void explainOllama(String paragraph, String sentence, String title, String section,
Listener listener) throws Exception {
JSONObject body = new JSONObject();
body.put("model", provider.model);
body.put("stream", true);
body.put("think", false);
body.put("keep_alive", Config.KEEP_ALIVE);
body.put("messages", messages(paragraph, sentence, title, section));
JSONObject options = new JSONObject();
options.put("temperature", 0.4);
options.put("num_predict", 1400);
body.put("options", options);
HttpURLConnection conn = post("/api/chat", body, false);
int code = conn.getResponseCode();
if (code != 200) {
if (!cancelled) listener.onError("Ollama 返回 HTTP " + code + "（模型 " + provider.model + " 是否已下载？）");
return;
}
StringBuilder full = new StringBuilder();
try (BufferedReader br = new BufferedReader(
new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
String line;
while (!cancelled && (line = br.readLine()) != null) {
if (line.trim().isEmpty()) continue;
JSONObject obj = new JSONObject(line);
JSONObject msg = obj.optJSONObject("message");
if (msg != null) {
String token = msg.optString("content", "");
if (!token.isEmpty()) {
full.append(token);
listener.onToken(full.toString());
}
}
if (obj.optBoolean("done", false)) break;
}
}
if (!cancelled) listener.onDone(full.toString());
}

private void explainOpenAi(String paragraph, String sentence, String title, String section,
Listener listener) throws Exception {
JSONObject body = new JSONObject();
body.put("model", provider.model);
body.put("stream", true);
body.put("temperature", 0.4);
body.put("max_tokens", 2000);
if (provider.baseUrl.contains("megaseek.dev")) {
// MegaSeek's deepseek-v4.1-flash thinks by default but hides it (no
// reasoning_content streamed, yet reasoning_tokens are billed and delay
// the first token). Verified 2026-12-24: reasoning_effort=none brings
// reasoning_tokens to 0; thinking:{type:disabled} is accepted but ignored.
// Scoped to MegaSeek only: other OpenAI-compatible providers may reject
// or reinterpret this value.
body.put("reasoning_effort", "none");
}
body.put("messages", messages(paragraph, sentence, title, section));
HttpURLConnection conn = post("/chat/completions", body, true);
int code = conn.getResponseCode();
if (code != 200) {
if (!cancelled) listener.onError(provider.name + " 返回 HTTP " + code + "：" + errorBody(conn));
return;
}
StringBuilder full = new StringBuilder();
try (BufferedReader br = new BufferedReader(
new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
String line;
while (!cancelled && (line = br.readLine()) != null) {
line = line.trim();
if (!line.startsWith("data:")) continue;
String data = line.substring(5).trim();
if (data.equals("[DONE]")) break;
JSONObject obj = new JSONObject(data);
JSONArray choices = obj.optJSONArray("choices");
if (choices == null || choices.length() == 0) continue;
JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
if (delta == null) continue;
String token = delta.optString("content", "");
if (!token.isEmpty()) {
full.append(token);
listener.onToken(full.toString());
}
}
}
if (!cancelled) listener.onDone(full.toString());
}

/** Blocking connection test; returns a human-readable result. */
public static String testConnection() {
try {
String path = Config.isOllama() ? "/api/tags" : "/models";
URL url = new URL(Config.baseUrl.replaceAll("/+$", "") + path);
HttpURLConnection conn = (HttpURLConnection) url.openConnection();
conn.setConnectTimeout(8000);
conn.setReadTimeout(15000);
conn.setRequestProperty("User-Agent", "SofaReading/0.9.0 (Android TV)");
if (!Config.isOllama() && Config.apiKey != null && !Config.apiKey.isEmpty()) {
conn.setRequestProperty("Authorization", "Bearer " + Config.apiKey);
}
int code = conn.getResponseCode();
if (code == 200) return "连接成功：" + Config.providerName + " / " + Config.model;
if (code == 401 || code == 403) return "连接失败：API Key 无效或无权限（HTTP " + code + "）";
return "连接失败：HTTP " + code;
} catch (Exception e) {
return "连接失败：" + e.getMessage();
}
}
}
