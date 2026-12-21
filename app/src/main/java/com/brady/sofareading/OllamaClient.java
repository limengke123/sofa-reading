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

public void cancel() {
cancelled = true;
HttpURLConnection c = active;
if (c!= null) c.disconnect();
}

public static String systemPrompt() {
return "你是一位英语精读老师，学生词汇量约 B2，听力和口语较弱，目标是工作会议和电话沟通。"
+ "每次只讲解用户给出的当前句，结合段落上下文理解，但不要总结整段。"
+ "只讲学生大概率不懂的词、搭配和结构，简单的部分一句话带过，不要逐词翻译。"
+ "严格按下面三个标记分段输出，不要输出标记以外的前言或结语：\n"
+ "\u3010翻译\u3011\n自然的中文意译，难句可补一句直译对照。\n"
+ "\u3010拆解\u3011\n句子主干和从句/修饰成分；重点词和搭配 2-3 个，带中文意思。\n"
+ "\u3010扩展\u3011\n作者为什么这么写或背景一句；一个可替换说法或工作场景仿写。\n"
+ "总长度控制在 350 字以内，用中文讲解，英文例句保留英文。";
}

public static String userPrompt(String articleTitle, String section, String paragraph, String sentence) {
return "文章：" + articleTitle + (section == null || section.isEmpty()? "": "\n章节：" + section)
+ "\n段落上下文：" + paragraph
+ "\n当前句：" + sentence
+ "\n请按标记格式讲解当前句。";
}

/** Blocking; call from a background thread. */
public void explain(String paragraph, String sentence, String title, String section, Listener listener) {
cancelled = false;
if (Config.DEFAULT_BASE_URL == null || Config.DEFAULT_BASE_URL.isEmpty()) {
listener.onError("还没配置本地 AI 地址");
return;
}
try {
JSONObject body = new JSONObject();
body.put("model", Config.DEFAULT_MODEL);
body.put("stream", true);
            body.put("think", false);
body.put("keep_alive", Config.KEEP_ALIVE);
JSONArray msgs = new JSONArray();
msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt()));
msgs.put(new JSONObject().put("role", "user")
.put("content", userPrompt(title, section, paragraph, sentence)));
body.put("messages", msgs);
JSONObject options = new JSONObject();
options.put("temperature", 0.4);
options.put("num_predict", 700);
body.put("options", options);

URL url = new URL(Config.DEFAULT_BASE_URL.replaceAll("/+$", "") + "/api/chat");
HttpURLConnection conn = (HttpURLConnection) url.openConnection();
active = conn;
conn.setRequestMethod("POST");
conn.setConnectTimeout(5000);
conn.setReadTimeout(120000);
conn.setDoOutput(true);
conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
try (OutputStream os = conn.getOutputStream()) { os.write(payload);}

int code = conn.getResponseCode();
if (code!= 200) {
listener.onError("本地 AI 返回 HTTP " + code + "（模型 " + Config.DEFAULT_MODEL + " 是否已下载？）");
return;
}
StringBuilder full = new StringBuilder();
try (BufferedReader br = new BufferedReader(
new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
String line;
while (!cancelled && (line = br.readLine())!= null) {
if (line.trim().isEmpty()) continue;
JSONObject obj = new JSONObject(line);
JSONObject msg = obj.optJSONObject("message");
if (msg!= null) {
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
} catch (Exception e) {
if (!cancelled) listener.onError("连不上本地 AI：" + e.getMessage());
} finally {
active = null;
}
}
}
