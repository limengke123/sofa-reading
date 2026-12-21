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
+ "拆解要详细、深入，宁可多讲也不要泛泛而谈；但太基础的词（B2 以下常识词）和太简单的语法不要写出来，跳过。"
+ "严格按下面两个标记分段输出，不要输出标记以外的前言或结语：\n"
+ "\u3010拆解\u3011\n"
+ "分三部分：1) 结构：把句子按意群切开，逐块说明主干、从句、修饰成分各自的作用，长句要画出层次；"
+ "2) 好表达：挑 2-4 个值得学的词组、搭配或句型，每个给出中文意思、为什么地道，并各造 2 个例句强化记忆，一个工作场景、一个生活场景，例句后附简短中文；"
+ "3) 语法点：如有值得注意的时态、语气、省略、倒装等，单独点明；没有就省略这一部分。\n"
+ "\u3010翻译扩展\u3011\n"
+ "先给自然的中文意译，难句补直译对照；再扩展：作者为什么这么写、背后的背景或潜台词，"
+ "以及一个可替换的说法或仿写句式，让学生能套用到自己的工作表达里。\n"
+ "总长度 600-900 字，用中文讲解，英文例句保留英文。";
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
options.put("num_predict", 1400);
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
