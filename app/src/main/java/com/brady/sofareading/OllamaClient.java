package com.brady.sofareading;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;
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

public static String langName(String lang) {
if (lang == null) return "英语";
switch (lang) {
case "fr": return "法语";
case "es": return "西班牙语";
case "de": return "德语";
case "it": return "意大利语";
case "pt": return "葡萄牙语";
case "ja": return "日语";
case "zh": return "中文";
case "ko": return "韩语";
case "ru": return "俄语";
case "nl": return "荷兰语";
case "ar": return "阿拉伯语";
default: return "英语";
}
}

public static String systemPrompt() { return systemPrompt("en"); }

public static String systemPrompt(String lang) {
if (lang == null || lang.isEmpty()) lang = "en";
String name = langName(lang);
String intro, focus, exampleRule;
switch (lang) {
case "fr":
intro = "你是一位法语精读老师，学生母语是中文，正在通过阅读学法语。";
focus = "拆解时特别注意法语的特点：名词阴阳性与冠词、形容词性数配合、动词变位与时态语式（直陈式/条件式/虚拟式，点明为什么用这个时态）、代词位置（宾语代词、y/en、自反代词）、否定结构、介词搭配；有连读（liaison）或连诵值得注意时标出来；注意 faux amis（与英语形似义不同的词）。太基础的词跳过，但变位和性数配合即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
case "es":
intro = "你是一位西班牙语精读老师，学生母语是中文，正在通过阅读学西班牙语。";
focus = "拆解时特别注意西班牙语的特点：动词变位与时态（点明为什么用这个时态，虚拟式尤其要讲触发条件）、ser/estar 的区别、por/para 的区别、宾语代词位置、名词阴阳性与配合、重音位置。太基础的词跳过，但变位和阴阳性即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
case "de":
intro = "你是一位德语精读老师，学生母语是中文，正在通过阅读学德语。";
focus = "拆解时特别注意德语的特点：名词的性与格、冠词和形容词词尾变化、动词位置（主句动词第二位、从句动词后置、框式结构）、可分动词、复合词拆解、介词支配的格。太基础的词跳过，但格和语序即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
case "it":
intro = "你是一位意大利语精读老师，学生母语是中文，正在通过阅读学意大利语。";
focus = "拆解时特别注意意大利语的特点：名词阴阳性与配合、动词变位与时态（虚拟式点明触发条件）、代词小品词 ci/ne、介词与冠词的合并形式、双辅音发音。太基础的词跳过，但变位和阴阳性即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
case "pt":
intro = "你是一位葡萄牙语精读老师，学生母语是中文，正在通过阅读学葡萄牙语。";
focus = "拆解时特别注意葡萄牙语的特点：动词变位与时态（虚拟式点明触发条件）、ser/estar/ficar 的区别、代词位置、名词阴阳性、鼻音发音提示。太基础的词跳过，但变位和阴阳性即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
case "ja":
intro = "你是一位日语精读老师，学生母语是中文，正在通过阅读学日语。";
focus = "拆解时特别注意日语的特点：助词（は/が/を/に/で等）的功能、动词活用与时态、敬体与简体的语气差别、授受/使役/被动表达、省略的主语是谁；汉字词标注假名读音。太基础的词跳过，但助词和活用即使简单也要标明。";
exampleRule = "一个日常会话场景、一个书面阅读场景，例句标注假名读音";
break;
case "zh":
intro = "你是一位中文精读老师，学生母语是中文，正在精读中文文本。";
focus = "拆解时特别注意：成语典故的出处与用法、虚词的语气、特殊句式、修辞手法、书面语与口语的差别；文言成分要逐字落实。";
exampleRule = "一个日常表达场景、一个书面写作场景";
break;
case "en":
intro = "你是一位英语精读老师，学生母语是中文，词汇量约 B2，正在通过阅读提高英语。";
focus = "太基础的词（B2 以下常识词）和太简单的语法不要写出来，跳过。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
default:
intro = "你是一位" + name + "精读老师，学生母语是中文，正在通过阅读学" + name + "。";
focus = "拆解时特别注意" + name + "的特点：词形变化、语序、虚词或格标记、惯用搭配；太基础的词跳过，但重要的词形变化即使简单也要标明。";
exampleRule = "一个日常口语场景、一个书面阅读场景";
break;
}
return intro
+ "每次只讲解用户给出的当前句，结合段落上下文理解，但不要总结整段。"
+ "拆解要详细、深入，宁可多讲也不要泛泛而谈；" + focus
+ "严格按下面两个标记分段输出，不要输出标记以外的前言或结语：\n"
+ "\u3010拆解\u3011\n"
+ "用 Markdown 小标题组织，依次输出：\n### 结构\n把句子按意群切开，逐块说明主干、从句、修饰成分各自的作用，长句要画出层次。\n"
+ "### 好表达\n挑 2-4 个值得学的词组、搭配或句型，用列表输出：- **表达**：中文意思，为什么地道。每个表达下用引用行给 2 个例句：> 例句：" + name + "例句（简短中文），" + exampleRule + "。\n"
+ "### 语法点\n如有值得注意的时态、语气、省略、倒装等，单独点明；没有就省略这一节。\n"
+ "\u3010翻译扩展\u3011\n"
+ "用 Markdown 小标题组织：\n### 翻译\n> 自然的中文意译（难句在引用外补直译对照）\n"
+ "### 扩展\n作者为什么这么写、背后的背景或潜台词，以及一个可替换的说法或仿写句式，让学生能套用到自己的" + name + "表达里。\n"
+ "总长度 600-900 字，用中文讲解，例句保留" + name + "原文。";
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
public void explain(String paragraph, String sentence, String title, String section, String lang, Listener listener) {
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
if (provider.isOllama()) explainOllama(paragraph, sentence, title, section, lang, listener);
else explainOpenAi(paragraph, sentence, title, section, lang, listener);
} catch (Exception e) {
if (!cancelled) listener.onError("连不上 AI（" + provider.name + "）：" + e.getMessage());
} finally {
active = null;
}
}

private JSONArray messages(String paragraph, String sentence, String title, String section, String lang) throws Exception {
JSONArray msgs = new JSONArray();
msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt(lang)));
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
conn.setRequestProperty("User-Agent", "SofaReading/0.12.0 (Android TV)");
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

private void explainOllama(String paragraph, String sentence, String title, String section, String lang,
Listener listener) throws Exception {
JSONObject body = new JSONObject();
body.put("model", provider.model);
body.put("stream", true);
body.put("think", false);
body.put("keep_alive", Config.KEEP_ALIVE);
body.put("messages", messages(paragraph, sentence, title, section, lang));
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

private void explainOpenAi(String paragraph, String sentence, String title, String section, String lang,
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
} else if (provider.baseUrl.contains("bigmodel.cn")) {
// GLM-4.7 thinks by default; reasoning_content is not displayed here,
// so it only delays the first visible token and eats the max_tokens
// budget. Documented off switch for the free glm-4.7-flash.
body.put("thinking", new JSONObject().put("type", "disabled"));
} else if (provider.baseUrl.contains("modelscope.cn")) {
// ModelScope Qwen models are hybrid-thinking; same reasoning as above.
// Top-level enable_thinking is the documented API-Inference switch.
body.put("enable_thinking", false);
} else if (provider.baseUrl.contains("integrate.api.nvidia.com")) {
// GLM-5.3 on NIM always reasons and rejects enable_thinking;
// reasoning_effort=low is its documented floor (low/high/max).
body.put("reasoning_effort", "low");
} else if (provider.baseUrl.contains("generativelanguage.googleapis.com")) {
// Gemini 3+ cannot disable thinking. Flash-Lite accepts minimal;
// 3.7/3.8 Flash reject it, so only send minimal to lite models.
body.put("reasoning_effort",
provider.model.contains("flash-lite") ? "minimal" : "low");
} else if (provider.baseUrl.contains("api.groq.com")) {
// Qwen3.8 on Groq accepts reasoning_effort=none (no reasoning
// tokens, saves the tight 8K TPM budget); GPT-OSS only low+.
body.put("reasoning_effort",
provider.model.contains("qwen") ? "none" : "low");
}
body.put("messages", messages(paragraph, sentence, title, section, lang));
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
JSONObject choice = choices.getJSONObject(0);
JSONObject delta = choice.optJSONObject("delta");
String token = delta != null ? delta.optString("content", "") : "";
if (!token.isEmpty()) {
full.append(token);
listener.onToken(full.toString());
}
String finish = choice.optString("finish_reason", "");
if (!finish.isEmpty() && !"null".equals(finish)) break;
}
}
if (!cancelled) listener.onDone(full.toString());
}

/** Blocking connection test against a snapshotted edit target (the user
 *  may move focus while it runs). Returns a human-readable result that
 *  names the provider, so a late result is never ambiguous.
 *
 *  First pass is the model list (Ollama /api/tags, OpenAI /models): a hit
 *  proves reachability + key + model name without spending quota. But a
 *  miss is NOT proof the model name is wrong — Zhipu's /models lists only
 *  its paid flagship models and omits every free flash model, so
 *  glm-4.7-flash "not found" there is a false alarm while chat works
 *  (seen on the TV 2026-12-25). Some providers have no /models at all.
 *  So for OpenAI-type providers a list miss (or 404/405) falls through
 *  to one real minimal chat call, which is the only verdict that counts.
 *  Ollama's tag list is authoritative (a missing model needs a pull),
 *  so it keeps the warning. */
public static String testConnection(String baseUrl, String apiKey, boolean ollama,
String providerName, String model) {
String who = providerName == null || providerName.isEmpty() ? "这家" : providerName;
HttpURLConnection conn = null;
try {
String path = ollama ? "/api/tags" : "/models";
URL url = new URL(baseUrl.replaceAll("/+$", "") + path);
conn = (HttpURLConnection) url.openConnection();
conn.setConnectTimeout(7000);
conn.setReadTimeout(10000);
conn.setRequestProperty("User-Agent", "SofaReading (Android TV)");
if (!ollama && apiKey != null && !apiKey.isEmpty()) {
conn.setRequestProperty("Authorization", "Bearer " + apiKey);
}
int code = conn.getResponseCode();
if (code == 200) {
if (model != null && !model.isEmpty()) {
String body = readCapped(conn.getInputStream(), 512 * 1024);
if (!body.isEmpty() && !body.contains(model)) {
if (ollama) {
return "⚠ " + who + " 连通了，但本地没装 " + model + "（先 ollama pull 这个模型）";
}
return chatTest(baseUrl, apiKey, who, model);
}
}
return "✓ 连接成功：" + who + (model == null || model.isEmpty() ? "" : " / " + model);
}
if (!ollama && (code == 404 || code == 405)) {
return chatTest(baseUrl, apiKey, who, model);
}
if (code == 401) {
return "✗ " + who + " 连接失败：API Key 无效（HTTP 401）" + readErrorSnippet(conn);
}
if (code == 403) {
// 403 is not a bad key (that is 401): Groq/Gemini-style providers
// refuse the request itself, usually the exit IP/region (direct
// mainland exit, or a datacenter-flagged proxy node).
return "✗ " + who + " 请求被拒（HTTP 403，多半是电视的出口 IP/地区被拦，"
+ "不是 Key 问题；检查电视代理是否在跑、换个节点）" + readErrorSnippet(conn);
}
if (code == 404) return "✗ " + who + " 连接失败：接口不存在，Base URL 可能填错（HTTP 404）";
if (code == 429) return "⚠ " + who + " 已连通但被限流（HTTP 429，额度或频率受限）";
if (code >= 500) return "✗ " + who + " 连接失败：服务器错误（HTTP " + code + "），稍后再试";
return "✗ " + who + " 连接失败：HTTP " + code;
} catch (Exception e) {
return connError(who, e);
} finally {
if (conn != null) conn.disconnect();
}
}

/** One real minimal chat completion (16 tokens) as the tiebreaker when
 *  the model list cannot vouch for the configured model. Costs one
 *  request of quota, only on an explicit test tap. */
private static String chatTest(String baseUrl, String apiKey, String who, String model) {
if (model == null || model.isEmpty()) {
return "⚠ " + who + " 连通了，但还没填模型名";
}
HttpURLConnection conn = null;
try {
JSONObject body = new JSONObject();
body.put("model", model);
body.put("stream", false);
body.put("max_tokens", 16);
body.put("messages", new JSONArray().put(
new JSONObject().put("role", "user").put("content", "hi")));
if (baseUrl.contains("bigmodel.cn")) {
body.put("thinking", new JSONObject().put("type", "disabled"));
}
URL url = new URL(baseUrl.replaceAll("/+$", "") + "/chat/completions");
conn = (HttpURLConnection) url.openConnection();
conn.setConnectTimeout(7000);
conn.setReadTimeout(30000);
conn.setRequestMethod("POST");
conn.setDoOutput(true);
conn.setRequestProperty("User-Agent", "SofaReading (Android TV)");
conn.setRequestProperty("Content-Type", "application/json");
if (apiKey != null && !apiKey.isEmpty()) {
conn.setRequestProperty("Authorization", "Bearer " + apiKey);
}
try (OutputStream os = conn.getOutputStream()) {
os.write(body.toString().getBytes(StandardCharsets.UTF_8));
}
int code = conn.getResponseCode();
if (code == 200) {
String resp = readCapped(conn.getInputStream(), 64 * 1024);
if (resp.contains("\"choices\"")) {
return "✓ 连接成功：" + who + " / " + model + "（实际调用验证）";
}
return "⚠ " + who + " 返回了 200 但没有生成内容：" + errorSnippet(resp);
}
String err = readErrorSnippet(conn);
if (code == 401) {
return "✗ " + who + " 连接失败：API Key 无效（HTTP 401）" + err;
}
if (code == 403) {
return "✗ " + who + " 请求被拒（HTTP 403，多半是电视的出口 IP/地区被拦，"
+ "不是 Key 问题；检查电视代理是否在跑、换个节点）" + err;
}
if (code == 429) return "⚠ " + who + " 模型可用但被限流（HTTP 429，额度或频率受限）" + err;
if (code >= 500) return "✗ " + who + " 服务器错误（HTTP " + code + "），稍后再试" + err;
return "✗ " + who + " 连通了，但模型 " + model + " 调用失败（HTTP " + code
+ "，模型名可能填错或账号无此模型权限）" + err;
} catch (Exception e) {
return connError(who, e);
} finally {
if (conn != null) conn.disconnect();
}
}

private static String readErrorSnippet(HttpURLConnection conn) {
try {
InputStream es = conn.getErrorStream();
if (es != null) return errorSnippet(readCapped(es, 64 * 1024));
} catch (Exception ignored) {}
return "";
}

/** Short human tail for an error body: JSON error.message when present,
 *  else a capped raw snippet. Never includes the request/key. */
private static String errorSnippet(String body) {
if (body == null || body.trim().isEmpty()) return "";
try {
JSONObject err = new JSONObject(body).optJSONObject("error");
if (err != null) {
String msg = err.optString("message", "");
if (!msg.isEmpty()) return "：" + (msg.length() > 120 ? msg.substring(0, 120) + "…" : msg);
}
} catch (Exception ignored) {}
String flat = body.replaceAll("\\s+", " ").trim();
return "：" + (flat.length() > 120 ? flat.substring(0, 120) + "…" : flat);
}

private static String connError(String who, Exception e) {
if (e instanceof SocketTimeoutException) {
return "✗ " + who + " 连接失败：超时无响应（检查网络/代理，或 Base URL 是否可达）";
}
if (e instanceof UnknownHostException) {
return "✗ " + who + " 连接失败：域名解析不了（检查网络/代理和 Base URL）";
}
if (e instanceof ConnectException) {
return "✗ " + who + " 连接失败：连不上这个地址（检查 Base URL 和端口，本地服务是否在跑）";
}
if (e instanceof SSLException) {
return "✗ " + who + " 连接失败：TLS/证书错误（代理或 Base URL 的 https 可能有问题）";
}
if (e instanceof MalformedURLException) {
return "✗ " + who + " 连接失败：Base URL 格式不对（要带 https:// 或 http://）";
}
String msg = e.getMessage();
return "✗ " + who + " 连接失败：" + (msg == null || msg.isEmpty()
? e.getClass().getSimpleName() : msg);
}

private static String readCapped(InputStream in, int cap) {
try {
StringBuilder sb = new StringBuilder();
byte[] buf = new byte[8192];
int total = 0, n;
while ((n = in.read(buf)) > 0 && total < cap) {
total += n;
sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
}
return sb.toString();
} catch (Exception e) {
return "";
}
}
}
