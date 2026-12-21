package com.brady.sofareading;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
* 沙发精读: split-screen intensive reading for Android TV.
* Left = original paragraph, current sentence highlighted.
* Right = AI 翻译 / 拆解 / 扩展 for the current sentence (local Ollama, streamed, cached).
* Remote: ↑↓ sentence, ←→ right-panel tab, OK speak, long-press OK mark, Back shelf.
*/
public class MainActivity extends Activity {
static final int BG = Color.parseColor("#0D1117");
static final int PANEL = Color.parseColor("#161C26");
static final int PANEL2 = Color.parseColor("#1C2432");
static final int TEXT = Color.parseColor("#F2F4F8");
static final int MUTED = Color.parseColor("#9AA7BA");
static final int DIM = Color.parseColor("#77839A");
static final int ACCENT = Color.parseColor("#FFB454");
static final int ACCENT2 = Color.parseColor("#6EE7C8");
static final int LINE = Color.parseColor("#2A3446");

static class Para { String section; String text; List<String> sentences = new ArrayList<>();}
static class Article {
String id, title, author; int wordCount; List<Para> paras = new ArrayList<>();
}

final List<Article> articles = new ArrayList<>();
final Map<String, String> samples = new HashMap<>(); // articleId|p:s -> marked text
final Handler ui = new Handler(Looper.getMainLooper());
final ExecutorService io = Executors.newSingleThreadExecutor();
CacheDb cache;
OllamaClient client = new OllamaClient();
TextToSpeech tts;
SharedPreferences prefs;

LinearLayout shelfView, readerView, cardsBox;
TextView footerHints, footerPos, sectionTitle, paraText, statusText, rightText;
ScrollView paraScroll, rightScroll;
TextView[] tabViews = new TextView[3];
static final String[] TABS = {"翻译", "拆解", "扩展"};

boolean inReader = false;
int focusIdx = 0, para = 0, sent = 0, tab = 1;
Article art;
String currentExplanation = "";
boolean explanationDone = false;
int generation = 0;
long okDownAt = 0;
int currentSpanStart = 0;

@Override protected void onCreate(Bundle saved) {
super.onCreate(saved);
cache = new CacheDb(this);
prefs = getSharedPreferences("sofa", MODE_PRIVATE);
loadData();
setContentView(buildUi());
renderShelf();
tts = new TextToSpeech(this, status -> {
if (status == TextToSpeech.SUCCESS) tts.setLanguage(Locale.US);
});
}

@Override protected void onDestroy() {
client.cancel();
if (tts!= null) tts.shutdown();
io.shutdownNow();
super.onDestroy();
}

// ---------- data ----------
String readAsset(String name) {
try (InputStream in = getAssets().open(name)) {
byte[] buf = new byte[in.available()];
int off = 0, n;
while ((n = in.read(buf, off, buf.length - off)) > 0) off += n;
return new String(buf, 0, off, StandardCharsets.UTF_8);
} catch (Exception e) { return "";}
}

void loadData() {
try {
JSONObject root = new JSONObject(readAsset("articles.json"));
JSONArray arr = root.getJSONArray("articles");
for (int i = 0; i < arr.length(); i++) {
JSONObject o = arr.getJSONObject(i);
Article a = new Article();
a.id = o.optString("id"); a.title = o.optString("title");
a.author = o.optString("author"); a.wordCount = o.optInt("wordCount");
JSONArray ps = o.getJSONArray("paragraphs");
for (int j = 0; j < ps.length(); j++) {
JSONObject po = ps.getJSONObject(j);
Para p = new Para();
p.section = po.optString("section"); p.text = po.optString("text");
JSONArray ss = po.getJSONArray("sentences");
for (int k = 0; k < ss.length(); k++) p.sentences.add(ss.getString(k));
if (!p.sentences.isEmpty()) a.paras.add(p);
}
articles.add(a);
}
} catch (Exception ignored) {}
try {
JSONObject root = new JSONObject(readAsset("annotations.json"));
java.util.Iterator<String> ids = root.keys();
while (ids.hasNext()) {
String id = ids.next();
JSONObject byKey = root.getJSONObject(id);
java.util.Iterator<String> keys = byKey.keys();
while (keys.hasNext()) {
String k = keys.next();
JSONObject v = byKey.getJSONObject(k);
samples.put(id + "|" + k,
"\u3010翻译\u3011\n" + v.optString("translation")
+ "\n\u3010拆解\u3011\n" + v.optString("dissection")
+ "\n\u3010扩展\u3011\n" + v.optString("expansion"));
}
}
} catch (Exception ignored) {}
}

// ---------- ui ----------
TextView tv(String s, float sp, int color) {
TextView t = new TextView(this);
t.setText(s); t.setTextSize(sp); t.setTextColor(color);
t.setLineSpacing(0, 1.35f);
return t;
}
GradientDrawable bg(int color, int radius, int stroke) {
GradientDrawable d = new GradientDrawable();
d.setColor(color); d.setCornerRadius(radius);
if (stroke!= 0) d.setStroke(3, stroke);
return d;
}
LinearLayout.LayoutParams lp(int w, int h, float weight) {
return new LinearLayout.LayoutParams(w, h, weight);
}
int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density);}

View buildUi() {
LinearLayout root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setBackgroundColor(BG);
root.setPadding(dp(48), dp(28), dp(48), dp(20));

LinearLayout header = new LinearLayout(this);
TextView brand = tv("沙发精读 SOFA READING", 15, MUTED);
brand.setTypeface(Typeface.DEFAULT_BOLD);
header.addView(brand);
TextView ai = tv(Config.DEFAULT_BASE_URL.isEmpty()
? "本地 AI：待配置地址": "本地 AI：" + Config.DEFAULT_MODEL, 14, MUTED);
ai.setGravity(Gravity.END);
header.addView(ai, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
root.addView(header);

FrameLayout content = new FrameLayout(this);
root.addView(content, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

// shelf
shelfView = new LinearLayout(this);
shelfView.setOrientation(LinearLayout.VERTICAL);
shelfView.setGravity(Gravity.CENTER_VERTICAL);
TextView st = tv("继续精读", 40, TEXT); st.setTypeface(Typeface.DEFAULT_BOLD);
shelfView.addView(st);
TextView ss = tv("上下键选文章，OK 继续上次读到的地方", 17, MUTED);
ss.setPadding(0, dp(6), 0, dp(24));
shelfView.addView(ss);
cardsBox = new LinearLayout(this);
cardsBox.setOrientation(LinearLayout.VERTICAL);
shelfView.addView(cardsBox);
content.addView(shelfView);

// reader: left 58 / right 42
readerView = new LinearLayout(this);
readerView.setOrientation(LinearLayout.HORIZONTAL);
readerView.setVisibility(View.GONE);

LinearLayout left = new LinearLayout(this);
left.setOrientation(LinearLayout.VERTICAL);
left.setPadding(0, dp(10), dp(28), 0);
sectionTitle = tv("", 20, ACCENT);
sectionTitle.setTypeface(Typeface.DEFAULT_BOLD);
left.addView(sectionTitle);
paraScroll = new ScrollView(this);
paraScroll.setVerticalScrollBarEnabled(false);
paraText = tv("", 27, TEXT);
paraText.setTypeface(Typeface.SERIF);
paraText.setLineSpacing(0, 1.55f);
paraText.setPadding(0, dp(18), 0, dp(40));
paraScroll.addView(paraText);
left.addView(paraScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
readerView.addView(left, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 58));

View divider = new View(this);
divider.setBackgroundColor(LINE);
readerView.addView(divider, new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));

LinearLayout right = new LinearLayout(this);
right.setOrientation(LinearLayout.VERTICAL);
right.setPadding(dp(28), dp(10), 0, 0);
LinearLayout tabs = new LinearLayout(this);
for (int i = 0; i < 3; i++) {
tabViews[i] = tv(TABS[i], 18, MUTED);
tabViews[i].setGravity(Gravity.CENTER);
tabViews[i].setPadding(dp(18), dp(8), dp(18), dp(8));
tabs.addView(tabViews[i]);
}
right.addView(tabs);
statusText = tv("", 14, MUTED);
statusText.setPadding(0, dp(10), 0, dp(6));
right.addView(statusText);
rightScroll = new ScrollView(this);
rightScroll.setVerticalScrollBarEnabled(false);
rightText = tv("", 19, Color.parseColor("#DBE3EF"));
rightText.setLineSpacing(0, 1.5f);
rightText.setPadding(0, dp(6), 0, dp(40));
rightScroll.addView(rightText);
right.addView(rightScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
readerView.addView(right, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 42));
content.addView(readerView);

LinearLayout footer = new LinearLayout(this);
footer.setPadding(0, dp(14), 0, 0);
footerHints = tv("", 15, MUTED);
footer.addView(footerHints, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
footerPos = tv("", 15, TEXT);
footer.addView(footerPos);
root.addView(footer);
return root;
}

void renderShelf() {
inReader = false;
shelfView.setVisibility(View.VISIBLE);
readerView.setVisibility(View.GONE);
cardsBox.removeAllViews();
for (int i = 0; i < articles.size(); i++) {
Article a = articles.get(i);
int savedPara = prefs.getInt(a.id + ":para", 0);
int pct = a.paras.isEmpty()? 0: savedPara * 100 / a.paras.size();
LinearLayout card = new LinearLayout(this);
card.setOrientation(LinearLayout.HORIZONTAL);
card.setGravity(Gravity.CENTER_VERTICAL);
card.setPadding(dp(24), dp(18), dp(24), dp(18));
card.setBackground(bg(i == focusIdx? PANEL2: PANEL, dp(16), i == focusIdx? ACCENT: 0));
LinearLayout.LayoutParams clp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
clp.bottomMargin = dp(14);
card.setLayoutParams(clp);
LinearLayout texts = new LinearLayout(this);
texts.setOrientation(LinearLayout.VERTICAL);
TextView title = tv(a.title, 24, TEXT);
title.setTypeface(Typeface.DEFAULT_BOLD);
texts.addView(title);
texts.addView(tv(a.author + " · " + a.wordCount + " 词 · " + a.paras.size() + " 段", 15, MUTED));
card.addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
TextView cont = tv((savedPara > 0? "继续第 " + (savedPara + 1) + " 段": "开始阅读")
+ "\n" + pct + "%", 16, ACCENT);
cont.setGravity(Gravity.END);
card.addView(cont);
cardsBox.addView(card);
}
footerHints.setText("↑↓ 选择 OK 继续阅读");
footerPos.setText("");
}

void openArticle() {
art = articles.get(focusIdx);
para = Math.min(prefs.getInt(art.id + ":para", 0), art.paras.size() - 1);
sent = Math.min(prefs.getInt(art.id + ":sent", 0), art.paras.get(para).sentences.size() - 1);
inReader = true;
shelfView.setVisibility(View.GONE);
readerView.setVisibility(View.VISIBLE);
renderPara(true);
}

String cacheKey(int p, int s) {
return art.id + "|" + p + ":" + s + "|" + Config.DEFAULT_MODEL + "|v2";
}
String markKey(int p, int s) { return art.id + "|" + p + ":" + s;}

void renderPara(boolean explainNow) {
Para p = art.paras.get(para);
sectionTitle.setText(p.section == null || p.section.isEmpty()? art.title: p.section);
SpannableStringBuilder sb = new SpannableStringBuilder();
for (int i = 0; i < p.sentences.size(); i++) {
int start = sb.length();
sb.append(p.sentences.get(i));
int end = sb.length();
if (i == sent) {
currentSpanStart = start;
sb.setSpan(new ForegroundColorSpan(TEXT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new BackgroundColorSpan(Color.parseColor("#3A2E1A")), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new RelativeSizeSpan(1.07f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else {
sb.setSpan(new ForegroundColorSpan(i < sent? Color.parseColor("#AEB9CC"): DIM),
start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (cache.isMarked(markKey(para, i))) {
sb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (i < p.sentences.size() - 1) sb.append(" ");
}
paraText.setTextSize(p.text.length() < 260? 29: p.text.length() < 520? 25: 22);
paraText.setText(sb);
paraText.post(() -> {
if (paraText.getLayout()!= null) {
int line = paraText.getLayout().getLineForOffset(currentSpanStart);
int y = paraText.getLayout().getLineTop(line) - dp(60);
paraScroll.smoothScrollTo(0, Math.max(0, y));
}
});
footerHints.setText("↑↓ 上一句/下一句 ←→ 翻译/拆解/扩展 OK 朗读 长按 OK 标记难句 返回 书架");
footerPos.setText("第 " + (para + 1) + " / " + art.paras.size() + " 段 · 第 "
+ (sent + 1) + " / " + p.sentences.size() + " 句");
prefs.edit().putInt(art.id + ":para", para).putInt(art.id + ":sent", sent).apply();
renderTabs();
if (explainNow) scheduleExplain();
}

void renderTabs() {
for (int i = 0; i < 3; i++) {
tabViews[i].setTextColor(i == tab? BG: MUTED);
tabViews[i].setBackground(bg(i == tab? ACCENT: PANEL, dp(10), 0));
LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) tabViews[i].getLayoutParams();
if (tlp!= null) tlp.rightMargin = dp(10);
}
rightText.setText(sectionOf(currentExplanation, tab));
rightScroll.scrollTo(0, 0);
}

String sectionOf(String full, int which) {
if (full == null || full.isEmpty()) return "";
full = full.replace("**", "").replaceAll("(?m)^\\s*(翻译|拆解|扩展)[:：]\\s*", "\u3010$1\u3011\\n");
String[] markers = {"\u3010翻译\u3011", "\u3010拆解\u3011", "\u3010扩展\u3011"};
int start = full.indexOf(markers[which]);
if (start < 0) return !explanationDone ? "生成中…" : (which == 1 ? full.trim() : "（这一部分还没生成）");
start += markers[which].length();
int end = full.length();
for (String m: markers) {
int idx = full.indexOf(m, start);
if (idx >= 0) end = Math.min(end, idx);
}
String s = full.substring(start, end).trim();
return s.isEmpty()? "生成中…": s;
}

// ---------- explanation flow ----------
void scheduleExplain() {
final int gen = ++generation;
client.cancel();
currentExplanation = "";
explanationDone = false;
statusText.setText("");
renderTabs();
// Debounce: only explain the sentence the user settles on.
ui.postDelayed(() -> { if (gen == generation && inReader) explainCurrent(gen);}, 350);
}

void explainCurrent(final int gen) {
final int p = para, s = sent;
final String key = cacheKey(p, s);
io.execute(() -> {
String cached = cache.get(key);
if (cached!= null) {
ui.post(() -> { if (gen == generation) {
currentExplanation = cached; explanationDone = true; statusText.setText("已缓存"); renderTabs();
}});
return;
}
String sample = samples.get(art.id + "|" + p + ":" + s);
if (sample!= null && Config.DEFAULT_BASE_URL.isEmpty()) {
ui.post(() -> { if (gen == generation) {
currentExplanation = sample; explanationDone = true; statusText.setText("示例拆解"); renderTabs();
}});
return;
}
if (Config.DEFAULT_BASE_URL.isEmpty()) {
ui.post(() -> { if (gen == generation) {
statusText.setText("等待配置本地 AI 地址");
currentExplanation = "\u3010拆解\u3011\n本地 AI 地址还没打进 App。把 Mac 上 Ollama 的地址给我，我改一行默认值重新打包即可。";
renderTabs();
}});
return;
}
ui.post(() -> { if (gen == generation) statusText.setText("本地 AI 生成中…");});
Para paraObj = art.paras.get(p);
client.explain(paraObj.text, paraObj.sentences.get(s), art.title, paraObj.section,
new OllamaClient.Listener() {
long lastUi = 0;
public void onToken(String full) {
long now = System.currentTimeMillis();
if (now - lastUi < 120) return;
lastUi = now;
ui.post(() -> { if (gen == generation) {
currentExplanation = full; renderTabs();
}});
}
public void onDone(String full) {
if (!full.trim().isEmpty()) cache.put(key, full);
ui.post(() -> { if (gen == generation) {
currentExplanation = full; explanationDone = true; statusText.setText("本地 AI · " + Config.DEFAULT_MODEL);
renderTabs();
}});
prefetchNext(p, s);
}
public void onError(String message) {
ui.post(() -> { if (gen == generation) {
statusText.setText(message);
if (sample!= null) { currentExplanation = sample; renderTabs();}
}});
}
});
});
}

void prefetchNext(int p, int s) {
int np = p, ns = s + 1;
if (ns >= art.paras.get(np).sentences.size()) { np++; ns = 0;}
if (np >= art.paras.size() || Config.DEFAULT_BASE_URL.isEmpty()) return;
final int fp = np, fs = ns;
final String key = cacheKey(fp, fs);
io.execute(() -> {
if (cache.get(key)!= null) return;
Para paraObj = art.paras.get(fp);
new OllamaClient().explain(paraObj.text, paraObj.sentences.get(fs), art.title, paraObj.section,
new OllamaClient.Listener() {
public void onToken(String full) {}
public void onDone(String full) { if (!full.trim().isEmpty()) cache.put(key, full);}
public void onError(String message) {}
});
});
}

// ---------- remote ----------
void moveSent(int d) {
Para p = art.paras.get(para);
if (d > 0) {
if (sent < p.sentences.size() - 1) sent++;
else if (para < art.paras.size() - 1) { para++; sent = 0;}
else { statusText.setText("这一篇读完了"); return;}
} else {
if (sent > 0) sent--;
else if (para > 0) { para--; sent = art.paras.get(para).sentences.size() - 1;}
else { statusText.setText("已经是第一句了"); return;}
}
renderPara(true);
}

@Override public boolean dispatchKeyEvent(KeyEvent e) {
int code = e.getKeyCode();
if (e.getAction() == KeyEvent.ACTION_DOWN) {
if (!inReader) {
if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
focusIdx = Math.min(articles.size() - 1, focusIdx + 1); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_UP) {
focusIdx = Math.max(0, focusIdx - 1); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
if (!articles.isEmpty()) openArticle(); return true;
}
return super.dispatchKeyEvent(e);
}
switch (code) {
case KeyEvent.KEYCODE_DPAD_DOWN: moveSent(1); return true;
case KeyEvent.KEYCODE_DPAD_UP: moveSent(-1); return true;
case KeyEvent.KEYCODE_DPAD_RIGHT: tab = Math.min(2, tab + 1); renderTabs(); return true;
case KeyEvent.KEYCODE_DPAD_LEFT: tab = Math.max(0, tab - 1); renderTabs(); return true;
case KeyEvent.KEYCODE_DPAD_CENTER:
case KeyEvent.KEYCODE_ENTER:
if (e.getRepeatCount() == 0) okDownAt = System.currentTimeMillis();
return true;
case KeyEvent.KEYCODE_BACK:
case KeyEvent.KEYCODE_ESCAPE:
generation++; client.cancel(); renderShelf(); return true;
case KeyEvent.KEYCODE_M:
toggleMark(); return true;
}
} else if (e.getAction() == KeyEvent.ACTION_UP && inReader
&& (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
if (System.currentTimeMillis() - okDownAt > 600) toggleMark();
else speak();
return true;
}
return super.dispatchKeyEvent(e);
}

void toggleMark() {
boolean marked = cache.toggleMark(markKey(para, sent));
statusText.setText(marked? "已标记难句": "已取消标记");
renderPara(false);
}

void speak() {
if (tts == null) return;
String s = art.paras.get(para).sentences.get(sent);
tts.setSpeechRate(0.92f);
tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "sentence");
}
}
