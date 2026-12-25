package com.brady.sofareading;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.LineBackgroundSpan;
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
import android.widget.ImageView;
import android.graphics.BitmapFactory;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
* 沙发精读: split-screen intensive reading for Android TV.
* Left = original paragraph, current sentence highlighted.
* Right = AI 翻译 / 拆解 / 扩展 for the current sentence (local Ollama, streamed, cached).
* Remote: ↑↓ sentence, ←→ right-panel tab, OK speak, long-press OK mark, Back shelf.
*/
public class MainActivity extends Activity {
// Warm, low-glare palette: soft charcoal + ivory text (not pure black/white,
// which halates on a TV), amber marker highlight matching the accent.
static int BG = Color.parseColor("#131214");
static int PANEL = Color.parseColor("#1C1B1E");
static int PANEL2 = Color.parseColor("#262428");
static int TEXT = Color.parseColor("#EDE8DC");
static int MUTED = Color.parseColor("#A9A398");
static int DIM = Color.parseColor("#7D786E");
static int ACCENT = Color.parseColor("#FFB454");
static int ACCENT2 = Color.parseColor("#7FD1B9");
static int LINE = Color.parseColor("#2E2C30");
static int HIGHLIGHT = Color.parseColor("#4DFFB454"); // amber wash, 30% alpha
static int SENT_PAST = Color.parseColor("#C9C2B4");
static int SENT_NEXT = Color.parseColor("#9D978A");
static int SENT_FAR = Color.parseColor("#716B60");

// reading preferences
boolean aiPanelOn = true;
boolean lightTheme = false;
int fontSize = 25; // original-text pane only
int aiFontSize = 21; // AI pane (Chinese), independent of fontSize
float lineSpacing = 1.55f;
int splitLeft = 58; // reader/AI split, percent for the text pane
String langMode = "auto"; // auto/en/fr/es/de/it/ja/zh, per-book override in prefs
String fontFamily = "serif"; // serif=Literata, sans=Atkinson, system
Typeface literataTf, atkinsonTf, literataBoldTf, atkinsonBoldTf;
LinearLayout rightPane, leftPane;
View dividerView;
boolean aiFullscreen = false;
boolean readerFullscreen = false;
boolean focusRight = false;
long lrDownAt = 0;
ScrollView settingsScroll;

void applyTheme() {
if (lightTheme) {
BG = Color.parseColor("#F7F1E5"); PANEL = Color.parseColor("#FFFDF8");
PANEL2 = Color.parseColor("#EFE5D0"); TEXT = Color.parseColor("#2E2A23");
MUTED = Color.parseColor("#6F6759"); DIM = Color.parseColor("#9C9484");
ACCENT = Color.parseColor("#B96A00"); ACCENT2 = Color.parseColor("#0E7A63");
LINE = Color.parseColor("#E2D7BE"); HIGHLIGHT = Color.parseColor("#59E8A33D");
SENT_PAST = Color.parseColor("#4F4A3E"); SENT_NEXT = Color.parseColor("#7E7767");
SENT_FAR = Color.parseColor("#A79D89");
} else {
BG = Color.parseColor("#131214"); PANEL = Color.parseColor("#1C1B1E");
PANEL2 = Color.parseColor("#262428"); TEXT = Color.parseColor("#EDE8DC");
MUTED = Color.parseColor("#A9A398"); DIM = Color.parseColor("#7D786E");
ACCENT = Color.parseColor("#FFB454"); ACCENT2 = Color.parseColor("#7FD1B9");
LINE = Color.parseColor("#2E2C30"); HIGHLIGHT = Color.parseColor("#4DFFB454");
SENT_PAST = Color.parseColor("#C9C2B4"); SENT_NEXT = Color.parseColor("#9D978A");
SENT_FAR = Color.parseColor("#716B60");
}
}

void loadReadingPrefs() {
aiPanelOn = prefs.getBoolean("read_ai_panel", true);
lightTheme = prefs.getBoolean("read_light_theme", false);
fontSize = prefs.getInt("read_font_size", 25);
// First upgrade keeps the AI size the user already sees (fontSize - 6);
// after that the two sizes move independently.
aiFontSize = Math.max(12, Math.min(28,
prefs.getInt("ai_font_size", Math.max(16, fontSize - 6))));
lineSpacing = prefs.getFloat("read_line_spacing", 1.55f);
splitLeft = Math.max(46, Math.min(74, prefs.getInt("read_split_left", 58)));
tab = prefs.getInt("read_ai_tab", 0) == 1 ? 1 : 0;
prefetchDepth = prefs.getInt("read_prefetch_depth", 4);
if (prefetchDepth != 0 && prefetchDepth != 2 && prefetchDepth != 4 && prefetchDepth != 6 && prefetchDepth != 8) prefetchDepth = 4;
langMode = prefs.getString("read_lang_mode", "auto");
fontFamily = prefs.getString("read_font_family", "serif");
applyTheme();
}

void saveReadingPrefs() {
prefs.edit().putBoolean("read_ai_panel", aiPanelOn)
.putBoolean("read_light_theme", lightTheme)
.putInt("read_font_size", fontSize)
.putInt("ai_font_size", aiFontSize)
.putFloat("read_line_spacing", lineSpacing)
.putInt("read_split_left", splitLeft)
.putInt("read_prefetch_depth", prefetchDepth)
.putString("read_lang_mode", langMode)
.putString("read_font_family", fontFamily).apply();
}

/** Bundled Latin reading fonts (system serif on CN TVs maps to the Latin
*  glyphs of a CJK font, which read poorly for English/French). CJK text
*  still falls back to the system font automatically. */
Typeface readingTypeface() {
try {
if ("sans".equals(fontFamily)) {
if (atkinsonTf == null) atkinsonTf = new Typeface.Builder(getAssets(), "fonts/Atkinson-Regular.ttf").build();
if (atkinsonTf != null) return atkinsonTf;
} else if ("serif".equals(fontFamily)) {
if (literataTf == null) literataTf = new Typeface.Builder(getAssets(), "fonts/Literata.ttf")
.setFontVariationSettings("'opsz' 24, 'wght' 460").build();
if (literataTf != null) return literataTf;
}
} catch (Exception ignored) {}
return "sans".equals(fontFamily) ? Typeface.SANS_SERIF : Typeface.SERIF;
}

/** Real bold instance for cover titles, not synthetic emboldening. */
Typeface readingTypefaceBold() {
try {
if ("sans".equals(fontFamily)) {
if (atkinsonBoldTf == null) atkinsonBoldTf = new Typeface.Builder(getAssets(), "fonts/Atkinson-Bold.ttf").build();
if (atkinsonBoldTf != null) return atkinsonBoldTf;
} else if ("serif".equals(fontFamily)) {
if (literataBoldTf == null) literataBoldTf = new Typeface.Builder(getAssets(), "fonts/Literata.ttf")
.setFontVariationSettings("'opsz' 32, 'wght' 650").build();
if (literataBoldTf != null) return literataBoldTf;
}
} catch (Exception ignored) {}
return Typeface.create(readingTypeface(), Typeface.BOLD);
}

void rebuildUi() {
boolean wasReader = inReader;
setContentView(buildUi());
if (wasReader && art != null) {
inReader = true;
aiFullscreen = false;
readerFullscreen = false;
if (leftPane != null) { leftPane.setVisibility(View.VISIBLE); leftPane.setPadding(0, dp(10), dp(28), 0); }
if (dividerView != null) dividerView.setVisibility(View.VISIBLE);
if (rightPane != null) { rightPane.setVisibility(aiPanelOn ? View.VISIBLE : View.GONE); rightPane.setPadding(dp(28), dp(10), 0, 0); }
shelfView.setVisibility(View.GONE);
readerView.setVisibility(View.VISIBLE);
renderPara(aiPanelOn);
} else {
renderShelf();
}
if (settingsOpen) {
settingsView.setVisibility(View.VISIBLE);
renderSettings();
}
if (tocOpen && art != null) {
tocView.setVisibility(View.VISIBLE);
renderToc();
}
}

static class Para { String section; String text; List<String> sentences = new ArrayList<>(); boolean splitStable = true; boolean heading = false;}
static class Article {
String id, title, author; int wordCount; List<Para> paras = new ArrayList<>();
String lang = "en"; // detected/metadata language code, "" = unknown yet
String remoteUrl; String localPath; String coverPath; long remoteSize;
// Shelf-catalog fields: a downloaded book can sit on the shelf as metadata
// only (paras empty, localPath set) until it is opened / background-parsed.
int paraCount = 0; long fileSize = 0; long fileModified = 0;
}

final List<Article> articles = new ArrayList<>();
final Map<String, String> samples = new HashMap<>(); // articleId|p:s -> marked text
final Handler ui = new Handler(Looper.getMainLooper());
final ExecutorService io = Executors.newSingleThreadExecutor();
// Shelf refresh runs off the download/test queue, and local vs NAS scans run
// in parallel so neither waits for the other.
final ExecutorService shelfIo = Executors.newSingleThreadExecutor(daemonThreads("shelf", Thread.NORM_PRIORITY - 2));
final ExecutorService nasIo = Executors.newSingleThreadExecutor(daemonThreads("nas", Thread.NORM_PRIORITY - 1));
final ExecutorService coverIo = Executors.newFixedThreadPool(2, daemonThreads("cover", Thread.NORM_PRIORITY - 1));
static ThreadFactory daemonThreads(final String name, final int priority) {
return r -> {
Thread t = new Thread(r, "sofa-" + name);
t.setDaemon(true);
t.setPriority(priority);
return t;
};
}
volatile boolean destroyed = false;
String openingBookId = "";
final Set<String> bodyLoadedIds = Collections.newSetFromMap(new ConcurrentHashMap<>());
boolean shelfRefreshPending = false;
boolean catalogSavePending = false;
String localStatus = "";
String cachedVersion = null;
CacheDb cache;
TextToSpeech tts;
SharedPreferences prefs;

LinearLayout shelfView, readerView, cardsBox, settingsView, settingsRows, tocView, tocRows;
ScrollView tocScroll, shelfScroll;
final Map<String, android.graphics.Bitmap> coverCache = new ConcurrentHashMap<>();
final Set<String> coverLoading = Collections.newSetFromMap(new ConcurrentHashMap<>());
final Set<String> coverFailed = Collections.newSetFromMap(new ConcurrentHashMap<>());
boolean tocOpen = false;
int tocFocus = 0;
int shelfCols = 5;
int tocWindowStart = -1;
final List<LinearLayout> tocRowViews = new ArrayList<>();
final List<TextView> tocRowNames = new ArrayList<>();
final List<String> tocNames = new ArrayList<>();
final List<Integer> tocParas = new ArrayList<>();
boolean settingsOpen = false;
boolean settingsInPool = false;
boolean settingsInPoolDetail = false;
boolean settingsInStats = false;
int settingsSubPage = 0; // 0 main, 1 reading, 2 NAS (pool/stats use the flags above)
List<CacheDb.Stat> settingsStats = new ArrayList<>();
String nasHost = "192.168.6.3:5005", nasPath = "/books", nasUser = "", nasPass = "";
String nasStatus = "";
boolean rightManuallyScrolled = false;
int settingsFocus = 0;
int[] poolOrderCache = null; // pool list order, frozen while the pool page is open
long lastSettingsRepeatAt = 0; // throttle for held-key repeats in settings
int settingsRenderGen = 0; // drops stale scroll callbacks from older renders
boolean testRunning = false;
String testStateText = "", testStateKey = ""; // last connection-test state, shown on its row
String settingsSnapPool = "", settingsSnapReading = "", settingsSnapNas = "";
TextView footerHints, footerPos, sectionTitle, paraText, rightText, toastText, readerMeta, readerPos;
TextView readerClock, aiClock; // clock copies inside the panes' bottom rows (reader hides the global footer)
TextView settingsTitle, settingsHint;
View progressTrack, progressFill;
LinearLayout footerBar;
LoadingView loadingView;
ScrollView paraScroll, rightScroll;
TextView[] tabViews = new TextView[2];
TextView poolStatus;
View leftFocusBar, rightFocusBar;
boolean shownReaderHint = false, shownAiHint = false;
static final String[] TABS = {"拆解", "翻译·扩展"};

boolean inReader = false;
final Runnable clockTick = new Runnable() {
public void run() { updateClock(); ui.postDelayed(this, 15000); }
};
void updateClock() {
java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("M月d日 EEEE HH:mm", java.util.Locale.CHINA);
String now = fmt.format(new java.util.Date());
if (footerHints != null) footerHints.setText(now);
if (readerClock != null) readerClock.setText(now);
if (aiClock != null) aiClock.setText(now);
}
int focusIdx = 0, para = 0, sent = 0, tab = 0;
Article art;
String currentExplanation = "";
boolean explanationDone = false;
String currentSourceLabel = ""; // who generated currentExplanation, for the AI pane's bottom-right status
int generation = 0;
long okDownAt = 0;
boolean okDownInReader = false;
boolean okLongPressed = false;
int currentSpanStart = 0;

@Override protected void onCreate(Bundle saved) {
super.onCreate(saved);
cache = new CacheDb(this);
prefs = getSharedPreferences("sofa", MODE_PRIVATE);
Config.load(prefs);
loadReadingPrefs();
loadData();
loadCatalogCache();
nasHost = prefs.getString("nas_host", nasHost);
nasPath = prefs.getString("nas_path", nasPath);
nasUser = prefs.getString("nas_user", "");
nasPass = prefs.getString("nas_pass", "");
setContentView(buildUi());
renderShelf();
loadLocalBooks();
if (!nasUser.isEmpty()) scanNas(false);
tts = new TextToSpeech(this, status -> {
if (status == TextToSpeech.SUCCESS) tts.setLanguage(Locale.US);
});
}

@Override protected void onDestroy() {
destroyed = true;
cancelAllAi();
aiExec.shutdownNow();
if (tts!= null) tts.shutdown();
io.shutdownNow();
shelfIo.shutdownNow();
nasIo.shutdownNow();
coverIo.shutdownNow();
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

/** Rounded highlight centered on the glyphs. BackgroundColorSpan paints
*  the full line box including leading, so with 1.55 line spacing the text
*  sits at the top of a tall rectangle; this draws from cap-height to just
*  below the descender instead. spanStart/spanEnd must be set by the caller
*  because drawBackground only receives the line's range. */
static class HighlightSpan implements LineBackgroundSpan {
final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
final RectF rect = new RectF();
final float padX, radius;
int spanStart = -1, spanEnd = -1;
HighlightSpan(int color, float padX, float radius) {
paint.setColor(color);
this.padX = padX;
this.radius = radius;
}
public void drawBackground(Canvas canvas, Paint p, int left, int right,
int top, int baseline, int bottom, CharSequence text, int start, int end, int lineNumber) {
if (spanStart < 0) return;
int segStart = Math.max(start, spanStart);
int segEnd = Math.min(end, spanEnd);
while (segEnd > segStart && text.charAt(segEnd - 1) == ' ') segEnd--;
while (segStart < segEnd && text.charAt(segStart) == ' ') segStart++;
if (segEnd <= segStart) return;
float x1 = left + p.measureText(text, start, segStart);
float x2 = left + p.measureText(text, start, segEnd);
float ts = p.getTextSize();
rect.set(x1 - padX, baseline - ts * 0.84f, x2 + padX, baseline + ts * 0.30f);
canvas.drawRoundRect(rect, radius, radius, paint);
}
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
a.lang = o.optString("lang", "en");
JSONArray ps = o.getJSONArray("paragraphs");
String prevSection = "";
for (int j = 0; j < ps.length(); j++) {
JSONObject po = ps.getJSONObject(j);
Para p = new Para();
p.section = po.optString("section"); p.text = po.optString("text");
JSONArray ss = po.getJSONArray("sentences");
List<String> stored = new ArrayList<>();
for (int k = 0; k < ss.length(); k++) stored.add(ss.getString(k));
// Re-split with the current splitter so bundled articles get dash
// chunking too; remember whether indices still line up with the
// stored split (index-keyed cache/marks validity).
List<String> resplit = p.text == null || p.text.isEmpty()
? stored : Epub.splitSentences(p.text);
if (!resplit.isEmpty()) {
p.splitStable = resplit.size() == stored.size();
p.sentences = resplit;
} else {
p.sentences = stored;
}
if (!p.sentences.isEmpty()) {
// Headings carry the thesis in these articles; make each one a
// reading unit instead of a label navigation jumps over.
if (p.section != null && !p.section.equals(prevSection)
&& Epub.isReadableHeading(p.section, a.title)) {
Para hd = new Para();
hd.section = p.section;
hd.text = p.section;
hd.heading = true;
hd.splitStable = false;
hd.sentences = Epub.splitSentences(p.section);
if (!hd.sentences.isEmpty()) a.paras.add(hd);
}
a.paras.add(p);
}
prevSection = p.section == null ? "" : p.section;
}
a.paraCount = a.paras.size();
if (!hiddenBooks().contains(a.id)) articles.add(a);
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
"\u3010拆解\u3011\n" + v.optString("dissection")
+ "\n\u3010翻译扩展\u3011\n" + v.optString("translation") + "\n\n" + v.optString("expansion"));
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

/** Thin always-visible scrollbar for lists/panes that scroll past the
 *  screen (settings, TOC, AI pane): without it there is no cue that
 *  more content exists below. Reading/shelf stay clean. */
void slimScrollbar(ScrollView sv) {
sv.setVerticalScrollBarEnabled(true);
sv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
sv.setScrollbarFadingEnabled(false);
if (android.os.Build.VERSION.SDK_INT >= 29) {
GradientDrawable thumb = bg(ACCENT, dp(2), 0);
thumb.setSize(dp(4), dp(48));
thumb.setAlpha(170);
sv.setVerticalScrollbarThumbDrawable(thumb);
GradientDrawable track = bg(LINE, dp(2), 0);
track.setSize(dp(4), dp(48));
sv.setVerticalScrollbarTrackDrawable(track);
}
}

View buildUi() {
LinearLayout root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setBackgroundColor(BG);
root.setPadding(dp(48), dp(16), dp(48), dp(16));
progressTrack = new FrameLayout(this);
progressTrack.setBackgroundColor(LINE);
progressFill = new View(this);
progressFill.setBackgroundColor(ACCENT);
((FrameLayout) progressTrack).addView(progressFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
progressTrack.setVisibility(View.GONE);
LinearLayout.LayoutParams progressLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), 0);
progressLp.bottomMargin = dp(14);
root.addView(progressTrack, progressLp);

FrameLayout content = new FrameLayout(this);
root.addView(content, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

// shelf
shelfView = new LinearLayout(this);
shelfView.setOrientation(LinearLayout.VERTICAL);
shelfView.setPadding(0, dp(10), 0, 0);
shelfView.setClipChildren(false);
TextView shelfTitle = tv("沙发精读", 24, TEXT);
shelfTitle.setTypeface(Typeface.DEFAULT_BOLD);
shelfTitle.setPadding(dp(22), 0, dp(22), dp(2));
shelfView.addView(shelfTitle);
cardsBox = new LinearLayout(this);
cardsBox.setOrientation(LinearLayout.VERTICAL);
cardsBox.setPadding(dp(22), dp(10), dp(22), dp(28));
cardsBox.setClipToPadding(false);
shelfScroll = new ScrollView(this);
shelfScroll.setVerticalScrollBarEnabled(false);
shelfScroll.setClipToPadding(false);
shelfScroll.setClipChildren(false);
shelfScroll.addView(cardsBox);
shelfView.addView(shelfScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
content.addView(shelfView);

// reader: left 58 / right 42
readerView = new LinearLayout(this);
readerView.setOrientation(LinearLayout.HORIZONTAL);
readerView.setVisibility(View.GONE);

LinearLayout left = new LinearLayout(this);
leftPane = left;
left.setOrientation(LinearLayout.VERTICAL);
left.setPadding(0, dp(10), dp(28), 0);
LinearLayout readerHeader = new LinearLayout(this);
readerHeader.setGravity(Gravity.CENTER_VERTICAL);
sectionTitle = tv("", 19, ACCENT);
sectionTitle.setTypeface(Typeface.DEFAULT_BOLD);
sectionTitle.setSingleLine(true);
sectionTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
readerHeader.addView(sectionTitle, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
left.addView(readerHeader);
leftFocusBar = new View(this);
leftFocusBar.setBackgroundColor(ACCENT);
LinearLayout.LayoutParams lfbLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), 0);
lfbLp.topMargin = dp(6);
left.addView(leftFocusBar, lfbLp);
paraScroll = new ScrollView(this);
paraScroll.setVerticalScrollBarEnabled(false);
paraText = tv("", 27, TEXT);
paraText.setTypeface(readingTypeface());
paraText.setLineSpacing(0, lineSpacing);
paraText.setLetterSpacing(0.008f);
paraText.setIncludeFontPadding(false);
// Side padding gives the highlight pill room so it is not clipped at line edges.
paraText.setPadding(dp(10), dp(18), dp(10), dp(40));
paraScroll.addView(paraText);
left.addView(paraScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
// Bottom row of the reading pane: clock left, page position right, on
// one line. The global footer is hidden in the reader (renderPara), so
// this row sits at the very bottom, level with the AI pane's status row.
LinearLayout readerFoot = new LinearLayout(this);
readerFoot.setGravity(Gravity.CENTER_VERTICAL);
readerClock = tv("", 17, MUTED);
readerClock.setSingleLine(true);
readerFoot.addView(readerClock);
readerFoot.addView(new View(this), lp(0, 1, 1));
readerPos = tv("", 15, MUTED);
readerPos.setSingleLine(true);
readerFoot.addView(readerPos);
left.addView(readerFoot, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(30), 0));
readerView.addView(left, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, splitLeft));

View divider = new View(this);
dividerView = divider;
divider.setBackgroundColor(LINE);
readerView.addView(divider, new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));

LinearLayout right = new LinearLayout(this);
rightPane = right;
right.setOrientation(LinearLayout.VERTICAL);
right.setPadding(dp(28), dp(10), 0, 0);
LinearLayout tabs = new LinearLayout(this);
for (int i = 0; i < 2; i++) {
tabViews[i] = tv(TABS[i], 18, MUTED);
tabViews[i].setGravity(Gravity.CENTER);
tabViews[i].setPadding(dp(18), dp(8), dp(18), dp(8));
tabs.addView(tabViews[i]);
}
right.addView(tabs);
rightFocusBar = new View(this);
rightFocusBar.setBackgroundColor(LINE);
LinearLayout.LayoutParams rfbLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), 0);
rfbLp.topMargin = dp(4);
right.addView(rightFocusBar, rfbLp);
loadingView = new LoadingView(this);
loadingView.setVisibility(View.GONE);
LinearLayout.LayoutParams loadLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(104), 0);
loadLp.topMargin = dp(10);
right.addView(loadingView, loadLp);
rightScroll = new ScrollView(this);
slimScrollbar(rightScroll);
rightText = tv("", aiFontSize + (aiFullscreen ? 3 : 0), TEXT);
rightText.setLineSpacing(0, lineSpacing);
rightText.setLetterSpacing(0.005f);
rightText.setIncludeFontPadding(false);
rightText.setPadding(dp(8), dp(6), dp(8), dp(40));
rightScroll.addView(rightText);
right.addView(rightScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
// AI generation info (model / 生成中 / 提前生成) at the AI pane's bottom-right,
// same row height as the reading pane's clock/page row so the two lines
// align; the tab row stays clean. aiClock only shows in AI fullscreen,
// when the reading pane (with the clock) is hidden.
LinearLayout aiFoot = new LinearLayout(this);
aiFoot.setGravity(Gravity.CENTER_VERTICAL);
aiClock = tv("", 17, MUTED);
aiClock.setSingleLine(true);
aiClock.setVisibility(View.GONE);
aiFoot.addView(aiClock);
aiFoot.addView(new View(this), lp(0, 1, 1));
poolStatus = tv("", 15, MUTED);
poolStatus.setSingleLine(true);
poolStatus.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
poolStatus.setMaxWidth(dp(640));
aiFoot.addView(poolStatus);
right.addView(aiFoot, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(30), 0));
readerView.addView(right, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - splitLeft));
rightPane.setVisibility(aiPanelOn ? View.VISIBLE : View.GONE);
if (aiFullscreen && aiPanelOn) {
left.setVisibility(View.GONE);
divider.setVisibility(View.GONE);
int side = Math.max(dp(48), getResources().getDisplayMetrics().widthPixels * 14 / 100);
right.setPadding(side, dp(10), side, 0);
}
if (readerFullscreen) {
right.setVisibility(View.GONE);
divider.setVisibility(View.GONE);
int side = Math.max(dp(48), getResources().getDisplayMetrics().widthPixels * 14 / 100);
left.setPadding(side, dp(10), side, 0);
}
renderFocus();
content.addView(readerView);

LinearLayout footer = new LinearLayout(this);
footerBar = footer;
footer.setPadding(0, dp(12), 0, 0);
footerHints = tv("", 17, MUTED);
updateClock();
ui.removeCallbacks(clockTick);
ui.postDelayed(clockTick, 15000);
footer.addView(footerHints);
footer.addView(new View(this), lp(0, 1, 1));
TextView shelfHint = tv("OK 打开 · 长按移除 · 菜单 设置", 14, DIM);
footer.addView(shelfHint);
footer.addView(new View(this), lp(0, 1, 1));
footerPos = tv("", 16, TEXT);
footer.addView(footerPos);
root.addView(footer);

// settings overlay. Panel size adapts to the screen: a fixed 520dp scroll
// area made the panel ~673dp tall, taller than a 540dp-logical-height TV,
// so the panel bottom (and the last rows, e.g. 精读语言) was clipped by
// the screen and no amount of inner scrolling could reveal it. The scroll
// area now takes whatever height the panel actually has.
settingsView = new LinearLayout(this);
settingsView.setOrientation(LinearLayout.VERTICAL);
settingsView.setBackground(bg(PANEL, dp(20), LINE));
settingsView.setPadding(dp(40), dp(24), dp(40), dp(24));
settingsView.setVisibility(View.GONE);
settingsTitle = tv("设置", 30, TEXT);
settingsTitle.setTypeface(Typeface.DEFAULT_BOLD);
settingsView.addView(settingsTitle);
settingsHint = tv("", 16, MUTED);
settingsHint.setPadding(0, dp(8), 0, dp(14));
settingsView.addView(settingsHint);
settingsRows = new LinearLayout(this);
settingsRows.setOrientation(LinearLayout.VERTICAL);
settingsScroll = new ScrollView(this);
slimScrollbar(settingsScroll);
settingsScroll.addView(settingsRows);
settingsView.addView(settingsScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
int screenWdp = (int) (dm.widthPixels / dm.density);
int screenHdp = (int) (dm.heightPixels / dm.density);
int panelW = dp(Math.min(880, Math.max(320, screenWdp - 64)));
int panelH = dp(Math.min(800, Math.max(340, screenHdp - 96)));
FrameLayout.LayoutParams settingsLp = new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER);
content.addView(settingsView, settingsLp);

tocView = new LinearLayout(this);
tocView.setOrientation(LinearLayout.VERTICAL);
tocView.setBackground(bg(PANEL, dp(20), LINE));
tocView.setPadding(dp(32), dp(28), dp(32), dp(28));
tocView.setVisibility(View.GONE);
TextView tocTitle = tv("目录", 28, TEXT);
tocTitle.setTypeface(Typeface.DEFAULT_BOLD);
tocView.addView(tocTitle);
TextView tocHint = tv("↑↓ 选章 · OK 跳转 · 返回关闭", 15, MUTED);
tocHint.setPadding(0, dp(6), 0, dp(18));
tocView.addView(tocHint);
tocRows = new LinearLayout(this);
tocRows.setOrientation(LinearLayout.VERTICAL);
tocScroll = new ScrollView(this);
slimScrollbar(tocScroll);
tocScroll.addView(tocRows);
tocView.addView(tocScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
FrameLayout.LayoutParams tocLp = new FrameLayout.LayoutParams(dp(580),
ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
tocLp.topMargin = dp(8); tocLp.bottomMargin = dp(8);
content.addView(tocView, tocLp);

toastText = tv("", 16, TEXT);
toastText.setGravity(Gravity.CENTER);
toastText.setPadding(dp(24), dp(10), dp(24), dp(10));
toastText.setBackground(bg(PANEL2, dp(999), LINE));
toastText.setAlpha(0f);
FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(
ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
toastLp.bottomMargin = dp(72);
content.addView(toastText, toastLp);
return root;
}

void renderShelf() {
cancelAllAi();
inReader = false;
shelfView.setVisibility(View.VISIBLE);
readerView.setVisibility(View.GONE);
cardsBox.removeAllViews();
int widthDp = (int) (getResources().getDisplayMetrics().widthPixels
/ getResources().getDisplayMetrics().density);
shelfCols = Math.max(4, Math.min(6, (widthDp - 140) / 185));
int[][] coverPalettes = {
{0xFF1D3557, 0xFF457B9D}, {0xFF3A2E5C, 0xFF7B5EA7}, {0xFF134E4A, 0xFF2A9D8F},
{0xFF5C2E2E, 0xFFBC6C25}, {0xFF22223B, 0xFF4A4E69}, {0xFF3D348B, 0xFF7678ED},
{0xFF583101, 0xFFBC6C25}, {0xFF0B3954, 0xFF087E8B}};
Map<String, Integer> markCounts = cache.countAllMarks();
for (int rowStart = 0; rowStart < articles.size(); rowStart += shelfCols) {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
row.setClipChildren(false);
LinearLayout.LayoutParams rowLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
rowLp.bottomMargin = dp(18);
row.setLayoutParams(rowLp);
for (int col = 0; col < shelfCols; col++) {
int i = rowStart + col;
if (i >= articles.size()) {
View spacer = new View(this);
LinearLayout.LayoutParams slp = lp(0, 1, 1);
slp.leftMargin = dp(9); slp.rightMargin = dp(9);
row.addView(spacer, slp);
continue;
}
Article a = articles.get(i);
boolean focused = i == focusIdx;
int savedPara = prefs.getInt(a.id + ":para", 0);
int totalParas = articleParaCount(a);
boolean downloaded = isDownloaded(a);
int pct = totalParas > 0 ? Math.min(100, savedPara * 100 / totalParas) : 0;
LinearLayout card = new LinearLayout(this);
card.setOrientation(LinearLayout.VERTICAL);
card.setPadding(dp(10), dp(10), dp(10), dp(12));
card.setBackgroundColor(0x00000000);
card.setClipChildren(false);
LinearLayout.LayoutParams clp = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
clp.leftMargin = dp(9); clp.rightMargin = dp(9);
card.setLayoutParams(clp);

// cover
FrameLayout coverFrame = new FrameLayout(this);
GradientDrawable coverBg = new GradientDrawable(
GradientDrawable.Orientation.TL_BR,
coverPalettes[Math.abs(a.title.hashCode()) % coverPalettes.length]);
coverBg.setCornerRadius(dp(12));
coverFrame.setBackground(coverBg);
boolean hasCoverImage = false;
if (a.coverPath != null) {
// Never decode covers on the UI thread: show the generated cover first,
// swap the real one in when the background decode lands.
android.graphics.Bitmap thumb = coverCache.get(a.coverPath);
if (thumb == null) requestCover(a.coverPath);
else {
ImageView cover = new ImageView(this);
cover.setImageBitmap(thumb);
cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
coverFrame.addView(cover, new FrameLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
hasCoverImage = true;
}
}
if (!hasCoverImage) {
LinearLayout coverTexts = new LinearLayout(this);
coverTexts.setOrientation(LinearLayout.VERTICAL);
coverTexts.setPadding(dp(16), dp(16), dp(16), dp(14));
TextView coverTitle = tv(a.title, 19, 0xFFFFFFFF);
coverTitle.setTypeface(readingTypefaceBold());
coverTitle.setLineSpacing(0, 1.25f);
coverTexts.addView(coverTitle, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
View rule = new View(this);
rule.setBackgroundColor(ACCENT);
LinearLayout.LayoutParams ruleLp = lp(dp(34), dp(3), 0);
ruleLp.bottomMargin = dp(10);
coverTexts.addView(rule, ruleLp);
String coverFoot = !downloaded ? "NAS 书库"
: (a.author == null || a.author.isEmpty() ? "内置" : a.author);
TextView foot = tv(coverFoot, 13, 0xCCFFFFFF);
foot.setSingleLine(true);
foot.setEllipsize(android.text.TextUtils.TruncateAt.END);
coverTexts.addView(foot);
coverFrame.addView(coverTexts, new FrameLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
}
FrameLayout coverWrap = new FrameLayout(this);
if (focused) {
coverWrap.setScaleX(1.06f);
coverWrap.setScaleY(1.06f);
coverWrap.setElevation(dp(18));
}
card.setAlpha(focused ? 1f : 0.8f);
coverWrap.addView(coverFrame, new FrameLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
card.addView(coverWrap, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(228), 0));

// progress line under cover
FrameLayout track = new FrameLayout(this);
track.setBackground(bg(LINE, dp(2), 0));
View fill = new View(this);
fill.setBackground(bg(ACCENT, dp(2), 0));
track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
LinearLayout.LayoutParams trackLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(4), 0);
trackLp.topMargin = dp(10);
card.addView(track, trackLp);
final int pctFinal = pct;
track.post(() -> {
FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) fill.getLayoutParams();
flp.width = track.getWidth() * pctFinal / 100;
fill.setLayoutParams(flp);
});

TextView title = tv(a.title, 16, focused ? TEXT : MUTED);
title.setTypeface(Typeface.DEFAULT_BOLD);
title.setMaxLines(2);
title.setEllipsize(android.text.TextUtils.TruncateAt.END);
title.setPadding(0, dp(8), 0, 0);
card.addView(title);
Integer markCount = markCounts.get(a.id);
int marks = markCount == null ? 0 : markCount;
String meta = !downloaded
? "未下载" + (a.remoteSize > 0 ? " · " + String.format("%.1f MB", a.remoteSize / 1048576f) : "")
: (savedPara > 0 ? "读到第 " + (savedPara + 1) + " 段"
: totalParas > 0 ? "未开始" : "已下载")
+ (marks > 0 ? " · 标记 " + marks + " 句" : "");
TextView metaView = tv(meta, 14, focused ? ACCENT : MUTED);
metaView.setSingleLine(true);
metaView.setEllipsize(android.text.TextUtils.TruncateAt.END);
metaView.setPadding(0, dp(2), 0, 0);
card.addView(metaView);
row.addView(card);
}
cardsBox.addView(row);
}
if (shelfScroll != null) shelfScroll.post(() -> {
int rowIdx = shelfCols == 0 ? 0 : focusIdx / shelfCols;
if (rowIdx < cardsBox.getChildCount()) {
View rowView = cardsBox.getChildAt(rowIdx);
int top = rowView.getTop();
int bottom = rowView.getBottom();
int viewTop = shelfScroll.getScrollY();
int viewBottom = viewTop + shelfScroll.getHeight();
if (top < viewTop) shelfScroll.smoothScrollTo(0, Math.max(0, top - dp(14)));
else if (bottom > viewBottom) shelfScroll.smoothScrollTo(0, bottom - shelfScroll.getHeight() + dp(14));
}
});
if (progressTrack != null) progressTrack.setVisibility(View.GONE);
if (footerBar != null) footerBar.setVisibility(View.VISIBLE);
footerPos.setText(shelfFooterStatus());
updateClock();
}

int articleParaCount(Article a) {
return !a.paras.isEmpty() ? a.paras.size() : a.paraCount;
}
boolean isDownloaded(Article a) {
return !a.paras.isEmpty() || a.localPath != null;
}
String shelfFooterStatus() {
String status;
if (!localStatus.isEmpty() && !nasStatus.isEmpty()) status = localStatus + " · " + nasStatus;
else status = !localStatus.isEmpty() ? localStatus : nasStatus;
String version = appVersion();
if (version.isEmpty()) return status;
return status.isEmpty() ? version : status + " · " + version;
}
/** Version label for the shelf footer, read from the package so it can
 *  never drift from the installed build. */
String appVersion() {
if (cachedVersion != null) return cachedVersion;
try {
cachedVersion = "v" + getPackageManager()
.getPackageInfo(getPackageName(), 0).versionName;
} catch (Exception e) {
cachedVersion = "";
}
return cachedVersion;
}
/** Coalesced shelf refresh for background updates: many books landing in a
 *  row cause one re-render (and one catalog save), not one per book. */
void scheduleShelfRefresh(boolean saveCatalog) {
if (saveCatalog) catalogSavePending = true;
if (shelfRefreshPending) return;
shelfRefreshPending = true;
ui.postDelayed(() -> {
shelfRefreshPending = false;
if (catalogSavePending) { catalogSavePending = false; saveCatalogCache(); }
if (!inReader && !destroyed) renderShelf();
}, 120);
}
void requestCover(final String path) {
if (path == null || coverCache.containsKey(path)
|| coverFailed.contains(path) || !coverLoading.add(path)) return;
final int targetW = dp(160), targetH = dp(230);
coverIo.execute(() -> {
android.graphics.Bitmap thumb = null;
try {
BitmapFactory.Options bounds = new BitmapFactory.Options();
bounds.inJustDecodeBounds = true;
BitmapFactory.decodeFile(path, bounds);
int sample = 1;
while (bounds.outWidth / (sample * 2) >= targetW
&& bounds.outHeight / (sample * 2) >= targetH) sample *= 2;
BitmapFactory.Options opts = new BitmapFactory.Options();
opts.inSampleSize = sample;
thumb = BitmapFactory.decodeFile(path, opts);
} catch (Exception ignored) {}
coverLoading.remove(path);
if (thumb != null) {
coverCache.put(path, thumb);
ui.post(() -> scheduleShelfRefresh(false));
} else {
coverFailed.add(path);
}
});
}

void confirmDeleteArticle() {
if (articles.isEmpty()) return;
final Article target = articles.get(Math.min(focusIdx, articles.size() - 1));
String msg = target.localPath != null
? "删除电视上的本地副本并从书架移除。NAS 上的原文件不会被删除。"
: target.remoteUrl != null
? "从书架移除这本书，重新扫描也不会再出现。NAS 上的原文件不会被删除。"
: "从书架移除这篇文章。";
new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
.setTitle("移除《" + target.title + "》？")
.setMessage(msg)
.setNegativeButton("取消", null)
.setPositiveButton("移除", (d, w) -> deleteArticle(target))
.show();
}
void deleteArticle(Article target) {
if (target.localPath != null) new java.io.File(target.localPath).delete();
if (target.coverPath != null) {
new java.io.File(target.coverPath).delete();
coverCache.remove(target.coverPath);
coverFailed.remove(target.coverPath);
}
java.util.Set<String> hidden = hiddenBooks();
hidden.add(target.id);
prefs.edit().putStringSet("hidden_books", hidden).apply();
articles.remove(target);
focusIdx = Math.max(0, Math.min(focusIdx, articles.size() - 1));
saveCatalogCache();
renderShelf();
toast("已移除《" + target.title + "》");
}

void openArticle() {
if (articles.isEmpty()) return;
Article target = articles.get(Math.min(focusIdx, articles.size() - 1));
if (!openingBookId.isEmpty()) { toast("正在打开…"); return; }
if (target.paras.isEmpty() && target.localPath != null) {
openLocalBook(target);
return;
}
if (target.paras.isEmpty() && target.remoteUrl != null) {
downloadAndOpen(target);
return;
}
if (target.paras.isEmpty()) { toast("这本书还没下载"); return; }
cancelAllAi();
synchronized (aiLock) { prefetchAttempts.clear(); failedCurrentKey = ""; }
art = target;
setCurrentExplanation("", false, "");
if (rightScroll != null) rightScroll.scrollTo(0, 0);
int savedPara = prefs.getInt(art.id + ":para", 0);
// v0.13.0 inserted heading paras; shift saved progress past the
// headings that now sit before it, once per book.
if (prefs.contains(art.id + ":para")
&& !prefs.getBoolean(art.id + ":heading_migrated", false)) {
int add = 0;
for (int i = 0; i < Math.min(savedPara + 1, art.paras.size()); i++) {
if (art.paras.get(i).heading) add++;
}
savedPara += add;
prefs.edit().putBoolean(art.id + ":heading_migrated", true)
.putInt(art.id + ":para", savedPara).apply();
}
para = Math.min(savedPara, art.paras.size() - 1);
sent = Math.min(prefs.getInt(art.id + ":sent", 0), art.paras.get(para).sentences.size() - 1);
inReader = true;
shelfView.setVisibility(View.GONE);
readerView.setVisibility(View.VISIBLE);
String effLang = effectiveLang();
if (!"en".equals(effLang) && !prefs.getBoolean(art.id + ":lang_notified", false)) {
prefs.edit().putBoolean(art.id + ":lang_notified", true).apply();
toast("已识别为" + OllamaClient.langName(effLang) + "，按" + OllamaClient.langName(effLang) + "语法拆解（设置里可改）");
}
renderPara(true);
if (!shownReaderHint) {
shownReaderHint = true;
toast(aiPanelOn ? "↑↓ 换句 · → 看拆解 · OK 全屏 · ← 目录"
: "↑↓ 换句 · OK 全屏 · ← 目录 · 菜单 设置", 4500);
}
}

/** A downloaded book may be on the shelf as catalog metadata only; parse
 *  the body on demand instead of paying that cost for every book at startup. */
void openLocalBook(final Article target) {
openingBookId = target.id;
toast("正在打开《" + target.title + "》…");
final String path = target.localPath;
io.execute(() -> {
try {
java.io.File f = new java.io.File(path);
Article parsed = articleFromEpub(f, f.getName());
parsed.remoteUrl = target.remoteUrl;
parsed.remoteSize = target.remoteSize;
ui.post(() -> {
openingBookId = "";
Article merged = mergeArticle(parsed);
saveCatalogCache();
if (merged == null) { toast("这本书已被移除"); return; }
// Only yank the user into the book if they are still on its card.
if (!inReader && focusIdx < articles.size()
&& articles.get(focusIdx).id.equals(merged.id)) {
focusIdx = articles.indexOf(merged);
openArticle();
} else if (!inReader) {
toast("《" + merged.title + "》已准备好");
scheduleShelfRefresh(false);
}
});
} catch (Exception e) {
ui.post(() -> {
openingBookId = "";
toast("打开失败：" + e.getMessage());
});
}
});
}

/** Effective intensive-reading language: per-book override (set in
*  settings while reading) > global setting > detected/metadata > English. */
String effectiveLang() {
if (art != null && prefs != null) {
String ov = prefs.getString(art.id + ":lang_override", "");
if (!ov.isEmpty()) return ov;
}
if (!"auto".equals(langMode)) return langMode;
if (art != null && art.lang != null && !art.lang.isEmpty()) return art.lang;
return "en";
}
String cacheKey(int p, int s) {
// Model-agnostic on purpose: an explanation generated by any model is
// reused by every other model. Language is part of the key so switching
// a book's language never serves the old language's dissection. The
// sentence-text hash (v6) keeps a splitter change from serving an
// explanation cached for a different chunk at the same index.
String text = "";
if (art != null && p >= 0 && p < art.paras.size()
&& s >= 0 && s < art.paras.get(p).sentences.size()) {
text = art.paras.get(p).sentences.get(s);
}
// English prompt changed in v0.12.8 (dropped the work-meeting framing);
// v7 keeps old work-flavored cached explanations from being served.
// Other languages keep v6 and their existing cache.
String version = "en".equals(effectiveLang()) ? "v7" : "v6";
return art.id + "|" + p + ":" + s + "|" + version + "-" + effectiveLang()
+ "|" + text.length() + "-" + Integer.toHexString(text.hashCode());
}
boolean splitStableAt(int p) {
return art != null && p >= 0 && p < art.paras.size() && art.paras.get(p).splitStable;
}
CacheDb.Entry cachedEntry(int p, int s) {
String key = cacheKey(p, s);
CacheDb.Entry hit = cache.getEntry(key);
if (hit != null) return hit;
// Paragraph indices shift when headings become reading units; the
// sentence-hash suffix still identifies the same sentence's cache.
int vIdx = key.indexOf("|v");
if (vIdx > 0) {
CacheDb.Entry shifted = cache.getByArtAndSuffix(art.id, key.substring(vIdx));
if (shifted != null) {
cache.put(key, shifted.body, shifted.provider, shifted.model, shifted.durMs);
return shifted;
}
}
// Legacy index-only keys are only trustworthy when dash-chunking did
// not change this paragraph's sentence count. English legacy entries
// also carry the old work-framed prompt, so never migrate them.
if (!splitStableAt(p) || "en".equals(effectiveLang())) return null;
String legacy = cache.get(art.id + "|" + p + ":" + s + "|v5-" + effectiveLang());
if (legacy != null) {
cache.put(cacheKey(p, s), legacy);
return cache.getEntry(cacheKey(p, s));
}
return null;
}
String cachedExplanation(int p, int s) {
CacheDb.Entry e = cachedEntry(p, s);
return e == null ? null : e.body;
}
/** "deepseek-v4.1-flash 生成 · 8.2s" for the AI status line; old cache entries
 *  without provenance say so instead of guessing a model. */
String sourceLabel(String provider, String model, long durMs) {
String who = model != null && !model.isEmpty() ? model
: provider != null && !provider.isEmpty()
? Config.displayName(provider) : "";
if (who.isEmpty()) return "缓存 · 旧版生成";
String label = who + " 生成";
if (durMs > 0) label += " · " + String.format(Locale.US, "%.1fs", durMs / 1000f);
return label;
}
String entrySourceLabel(CacheDb.Entry e) {
return e == null ? "" : sourceLabel(e.provider, e.model, e.durMs);
}
void setCurrentExplanation(String body, boolean done, String sourceLabel) {
currentExplanation = body == null ? "" : body;
explanationDone = done;
currentSourceLabel = sourceLabel == null ? "" : sourceLabel;
}
String sampleExplanation(int p, int s) {
if (!splitStableAt(p)) return null;
return samples.get(art.id + "|" + p + ":" + s);
}
String markKey(int p, int s) { return art.id + "|" + p + ":" + s;}

/** Generic container headings from generated EPUBs ("原文" wrapping the
 *  whole body) carry no navigation value; never show them as sections. */
static boolean isGenericSection(String section) {
if (section == null) return true;
String t = section.trim();
return t.isEmpty() || t.equals("原文") || t.equals("正文")
|| t.equals("原文内容") || t.equals("正文内容");
}
void renderPara(boolean explainNow) {
Para p = art.paras.get(para);
sectionTitle.setText(art.title + (p.heading || isGenericSection(p.section) || p.section.equals(art.title) ? "" : "  ·  " + p.section));
if (progressTrack != null) {
progressTrack.setVisibility(View.VISIBLE);
progressTrack.post(() -> {
FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) progressFill.getLayoutParams();
flp.width = progressTrack.getWidth() * (para + 1) / art.paras.size();
progressFill.setLayoutParams(flp);
});
}
SpannableStringBuilder sb = new SpannableStringBuilder();
int from = Math.max(0, para - 4);
int to = Math.min(art.paras.size() - 1, para + 8);
// Section headings belong at true transitions only. The old logic
// suppressed the current section up to the current paragraph but never
// recorded it, so the heading (e.g. "原文") reappeared after the current
// paragraph on every render.
String prevSection = from > 0 ? art.paras.get(from - 1).section : null;
for (int pi = from; pi <= to; pi++) {
Para pp = art.paras.get(pi);
String sec = pp.section == null ? "" : pp.section;
if (!pp.heading && !isGenericSection(sec) && !sec.equals(prevSection)) {
int hs = sb.length();
sb.append(sec).append("\n");
sb.setSpan(new ForegroundColorSpan(ACCENT), hs, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new RelativeSizeSpan(0.82f), hs, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), hs, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
prevSection = sec;
for (int i = 0; i < pp.sentences.size(); i++) {
int start = sb.length();
sb.append(pp.sentences.get(i));
int end = sb.length();
boolean current = (pi == para && i == sent);
boolean past = pi < para || (pi == para && i < sent);
if (current) {
currentSpanStart = start;
sb.setSpan(new ForegroundColorSpan(TEXT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
HighlightSpan hl = new HighlightSpan(HIGHLIGHT, dp(7), dp(7));
hl.spanStart = start; hl.spanEnd = end;
sb.setSpan(hl, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else if (pp.heading) {
sb.setSpan(new ForegroundColorSpan(ACCENT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else if (pi == para) {
sb.setSpan(new ForegroundColorSpan(past ? SENT_PAST : SENT_NEXT),
start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else {
sb.setSpan(new ForegroundColorSpan(Math.abs(pi - para) <= 1 ? SENT_NEXT : SENT_FAR), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (pp.heading) {
sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new RelativeSizeSpan(1.07f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (cache.isMarked(markKey(pi, i))) {
sb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (i < pp.sentences.size() - 1) sb.append(" ");
}
int gapStart = sb.length();
sb.append("\n\n");
// Half-height blank line: paragraph break without a full empty line of air.
sb.setSpan(new RelativeSizeSpan(0.5f), gapStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
paraText.setTextSize(fontSize + (readerFullscreen ? 3 : 0));
paraText.setText(sb);
paraText.post(() -> {
if (paraText.getLayout() != null) {
int line = paraText.getLayout().getLineForOffset(currentSpanStart);
int lineTop = paraText.getLayout().getLineTop(line) + paraText.getPaddingTop();
int viewH = paraScroll.getHeight();
int scrollY = paraScroll.getScrollY();
int rel = lineTop - scrollY;
if (rel < viewH * 0.18f || rel > viewH * 0.62f) {
int y = lineTop - (int) (viewH * 0.38f);
paraScroll.smoothScrollTo(0, Math.max(0, y));
}
}
});
renderFocus();
readerPos.setText((para + 1) + "/" + art.paras.size() + " 段 · "
+ (sent + 1) + "/" + p.sentences.size() + " 句");
// Reader hides the global footer: clock + page position + AI status all
// live in the panes' own bottom rows, on one line at the screen bottom.
if (footerBar != null) footerBar.setVisibility(View.GONE);
updateClock();
prefs.edit().putInt(art.id + ":para", para).putInt(art.id + ":sent", sent).putLong(art.id + ":last", System.currentTimeMillis()).apply();
renderTabs();
if (explainNow) scheduleExplain();
}

void renderTabs() {
for (int i = 0; i < 2; i++) {
boolean rightFocused = focusRight || aiFullscreen;
tabViews[i].setTextColor(i == tab ? (rightFocused ? BG : TEXT) : MUTED);
tabViews[i].setBackground(bg(i == tab ? (rightFocused ? ACCENT : PANEL2) : PANEL, dp(10), 0));
LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) tabViews[i].getLayoutParams();
if (tlp!= null) tlp.rightMargin = dp(10);
}
rightText.setText(renderMarkdown(sectionOf(currentExplanation, tab)));
// no auto-scroll: keep wherever the user left it (top on sentence change)
updatePoolStatus();
}

String sectionOf(String full, int which) {
if (full == null || full.isEmpty()) return "";
full = full.replace("$\\rightarrow$", "→").replace("\\rightarrow", "→")
.replaceAll("(?m)^\\s*\\*{0,2}(拆解)\\*{0,2}[:：]\\s*", "\u3010$1\u3011\\n")
.replaceAll("(?m)^\\s*\\*{0,2}(翻译扩展|翻译|扩展)\\*{0,2}[:：]\\s*", "\u3010翻译扩展\u3011\\n");
String[] markers = {"\u3010拆解\u3011", "\u3010翻译扩展\u3011"};
int start = full.indexOf(markers[which]);
if (start < 0) return !explanationDone ? "" : (which == 0 ? full.trim() : "（这一部分还没生成）");
start += markers[which].length();
int end = full.length();
for (String m: markers) {
int idx = full.indexOf(m, start);
if (idx >= 0) end = Math.min(end, idx);
}
String s = full.substring(start, end).trim();
return s;
}

void setLoading(boolean on) {
if (loadingView == null) return;
loadingView.setVisibility(on ? View.VISIBLE : View.GONE);
if (on) loadingView.start(); else loadingView.stop();
}

void toast(String msg) { toast(msg, 3500); }
void toast(String msg, long holdMs) {
if (toastText == null) return;
toastText.setText(msg);
toastText.bringToFront();
toastText.animate().cancel();
toastText.setAlpha(1f);
toastText.animate().alpha(0f).setStartDelay(holdMs).setDuration(400).start();
}


/** Minimal Markdown -> spans: headings, bold, italic, inline code, lists, quotes, links. */
CharSequence renderMarkdown(String md) {
if (md == null || md.isEmpty()) return "";
SpannableStringBuilder out = new SpannableStringBuilder();
String[] lines = md.split("\n", -1);
for (int li = 0; li < lines.length; li++) {
String line = lines[li];
String trimmed = line.trim();
if (trimmed.startsWith("```")) continue;
int heading = 0;
while (heading < trimmed.length() && heading < 4 && trimmed.charAt(heading) == '#') heading++;
boolean isHeading = heading > 0 && heading < trimmed.length() && trimmed.charAt(heading) == ' ';
boolean isQuote = trimmed.startsWith("> ");
boolean isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ");
java.util.regex.Matcher num = java.util.regex.Pattern.compile("^(\\d+)[.、)]\\s+").matcher(trimmed);
boolean isNumbered = num.find();
boolean isRule = trimmed.matches("-{3,}|\\*{3,}|_{3,}");
boolean isExample = trimmed.startsWith("例句") || trimmed.startsWith("Example");
String content = trimmed;
if (isRule) content = "────────────────";
else if (isHeading) {
if (out.length() > 0) out.append("\n");
content = trimmed.substring(heading + 1).trim();
}
else if (isQuote) content = trimmed.substring(2).trim();
else if (isBullet) content = "•  " + trimmed.substring(2).trim();
else if (isNumbered) content = num.group(1) + ".  " + trimmed.substring(num.end()).trim();
int lineStart = out.length();
appendInline(out, content);
int lineEnd = out.length();
if (isHeading) {
out.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new ForegroundColorSpan(ACCENT), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new RelativeSizeSpan(heading <= 2 ? 1.16f : 1.08f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
HighlightSpan hh = new HighlightSpan(PANEL2, dp(7), dp(6));
hh.spanStart = lineStart; hh.spanEnd = lineEnd;
out.setSpan(hh, lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else if (isQuote || isExample) {
out.setSpan(new android.text.style.LeadingMarginSpan.Standard(dp(18), dp(18)), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new android.text.style.QuoteSpan(ACCENT), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new ForegroundColorSpan(TEXT), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else if (isBullet || isNumbered) {
out.setSpan(new android.text.style.LeadingMarginSpan.Standard(dp(8), dp(28)), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
if (lineEnd > lineStart) out.setSpan(new ForegroundColorSpan(ACCENT), lineStart, lineStart + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
} else if (isRule) {
out.setSpan(new ForegroundColorSpan(LINE), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new RelativeSizeSpan(0.7f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (li < lines.length - 1) out.append("\n");
}
return out;
}

void appendInline(SpannableStringBuilder out, String s) {
int i = 0;
while (i < s.length()) {
if (s.startsWith("**", i)) {
int end = s.indexOf("**", i + 2);
if (end > i + 2) {
int start = out.length();
appendInline(out, s.substring(i + 2, end));
out.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
i = end + 2;
continue;
}
}
char c = s.charAt(i);
if (c == '`') {
int end = s.indexOf('`', i + 1);
if (end > i + 1) {
int start = out.length();
out.append(s.substring(i + 1, end));
out.setSpan(new android.text.style.TypefaceSpan("monospace"), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
i = end + 1;
continue;
}
}
if (c == '*' || c == '_') {
int end = s.indexOf(c, i + 1);
if (end > i + 1 && end - i < 80) {
int start = out.length();
appendInline(out, s.substring(i + 1, end));
out.setSpan(new android.text.style.StyleSpan(Typeface.ITALIC), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
i = end + 1;
continue;
}
}
if (c == '[') {
int close = s.indexOf("](", i);
int paren = close > 0 ? s.indexOf(')', close) : -1;
if (close > i && paren > close) {
int start = out.length();
out.append(s.substring(i + 1, close));
out.setSpan(new ForegroundColorSpan(ACCENT2), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
out.setSpan(new UnderlineSpan(), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
i = paren + 1;
continue;
}
}
out.append(c);
i++;
}
}

// ---------- explanation flow: model-pool task queue ----------
// The user checks any subset of models into a pool. Work is a queue:
// the current sentence first, then the next prefetchDepth uncached
// sentences in reading order. Whichever pooled model is free takes the
// next task — no primary/secondary, no preemption: a queued current
// sentence waits for the first model to finish (the current sentence
// goes to the fastest free model by recent average latency; prefetch
// prefers the slowest free model, keeping fast ones available).
// A job already in flight is never cancelled just because the user
// flipped past it: the request is already spent, so it runs to
// completion and lands in the cache (flipping back then hits cache, or
// reattaches to the still-streaming partial). Only a job from another
// article, a provider unchecked/edited, a language change, or an
// explicit regenerate cancels it; leaving the reader / fullscreen /
// panel-off still cancel everything via cancelAllAi. The trade-off the
// user chose: if every pooled model is busy finishing flipped-past
// sentences, the current sentence waits for the first one to free up.
// Failures cool that model down and the task
// goes back to the queue for another model; the current sentence only
// shows an error after every pooled model has failed it once. The cache
// stays model-agnostic.
static class AiJob {
String artId; int p, s; String key; String lang;
boolean current;
Config.Provider provider; OllamaClient client;
volatile boolean cancelled; volatile String partial = ""; long lastUi = 0;
long startedAt = 0;
}
final Object aiLock = new Object();
final ExecutorService aiExec = Executors.newFixedThreadPool(7);
final List<AiJob> aiJobs = new ArrayList<>(); // running jobs, one per model
final Map<String, Long> providerDownUntil = new HashMap<>();
final Map<String, Long> providerAvgMs = new HashMap<>();
final Map<String, Integer> currentFailures = new HashMap<>();
boolean aiRetryScheduled = false;
String failedCurrentKey = ""; long failedCurrentAt = 0;
final Map<String, Integer> prefetchAttempts = new HashMap<>();
int prefetchDepth = 4;

void cancelJobLocked(AiJob job) {
if (job == null) return;
job.cancelled = true;
if (job.client != null) job.client.cancel();
aiJobs.remove(job);
}
void cancelAllAi() {
synchronized (aiLock) {
for (AiJob job : new ArrayList<>(aiJobs)) cancelJobLocked(job);
}
updatePoolStatus();
}
void cancelPrefetchJobs() {
synchronized (aiLock) {
for (AiJob job : new ArrayList<>(aiJobs)) if (!job.current) cancelJobLocked(job);
}
updatePoolStatus();
}
AiJob jobForLocked(int p, int s) {
for (AiJob job : aiJobs) {
if (job.p == p && job.s == s && art != null && job.artId.equals(art.id)) return job;
}
return null;
}
boolean providerBusyLocked(String name) {
for (AiJob job : aiJobs) if (job.provider.name.equals(name)) return true;
return false;
}
long avgMs(Config.Provider provider) {
Long avg = providerAvgMs.get(provider.name);
return avg != null ? avg : 15000;
}
boolean isCurrentPos(AiJob job) {
return inReader && art != null && job.artId.equals(art.id)
&& job.p == para && job.s == sent;
}

void updatePoolStatus() {
if (poolStatus == null) return;
String text = "";
synchronized (aiLock) {
AiJob cur = null;
int prefetchRunning = 0;
for (AiJob job : aiJobs) {
if (isCurrentPos(job)) cur = job;
else if (art != null && job.artId.equals(art.id)) prefetchRunning++;
}
if (cur != null) {
text = cur.provider.model + " 生成中";
} else if (explanationDone && !currentSourceLabel.isEmpty()) {
text = currentSourceLabel;
} else if (inReader && aiPanelOn && !readerFullscreen && art != null
&& cachedExplanation(para, sent) == null) {
text = aiJobs.isEmpty() ? "等模型恢复…" : "等模型空出来";
}
if (prefetchRunning > 0) {
text += (text.isEmpty() ? "" : " · ") + "提前生成 " + prefetchRunning + " 句";
}
if (loadingView != null && loadingView.getVisibility() == View.VISIBLE) {
loadingView.label = cur != null ? cur.provider.shortName() + " 正在拆解…"
: aiJobs.isEmpty() ? "等模型恢复…" : "等模型空出来…";
}
}
poolStatus.setText(text);
}

void scheduleExplain() {
rightManuallyScrolled = false;
if (rightScroll != null) rightScroll.scrollTo(0, 0);
if (!aiPanelOn) { cancelAllAi(); setLoading(false); return; }
if (readerFullscreen) {
// Pure reading: never call the AI while the panel is hidden, prefetch
// included. Cached text still loads so exiting fullscreen is instant.
generation++;
cancelAllAi();
CacheDb.Entry cachedFs = cachedEntry(para, sent);
setCurrentExplanation(cachedFs != null ? cachedFs.body : "",
cachedFs != null, entrySourceLabel(cachedFs));
setLoading(false);
renderTabs();
return;
}
final int gen = ++generation;
// Arriving on a sentence is a user action: clear the failure guards so
// a sentence that failed on every model gets a fresh attempt on return.
synchronized (aiLock) {
if (cacheKey(para, sent).equals(failedCurrentKey)) failedCurrentKey = "";
currentFailures.remove(cacheKey(para, sent));
}
// Cache first, synchronously: returning to an explained sentence shows it
// immediately, never a loading skeleton. An in-flight sentence shows its
// partial text instead.
CacheDb.Entry cached = cachedEntry(para, sent);
if (cached != null) {
setCurrentExplanation(cached.body, true, entrySourceLabel(cached));
setLoading(false);
} else {
AiJob running;
synchronized (aiLock) { running = jobForLocked(para, sent); }
setCurrentExplanation(running != null ? running.partial : "", false,
running != null ? sourceLabel(running.provider.name, running.provider.model, 0) : "");
setLoading(running == null || running.partial.isEmpty());
if (loadingView != null) {
loadingView.label = running != null
? running.provider.shortName() + " 正在拆解…" : "正在拆解…";
}
}
renderTabs();
// Debounce the queue rebuild: flipping fast does not start requests
// for every sentence passed; the settled position rebuilds the queue
// (in-flight jobs keep running into the cache, free models pull work).
ui.postDelayed(() -> { if (gen == generation && inReader) refreshAiWindow(false); }, 350);
}

void regenerateExplain() {
if (!aiPanelOn) { toast("AI 拆解已隐藏，在设置里打开"); return; }
if (Config.pool(prefs).isEmpty()) {
toast("没有可用的 AI 模型，去设置里勾选并填 Key");
return;
}
rightManuallyScrolled = false;
if (rightScroll != null) rightScroll.scrollTo(0, 0);
generation++;
synchronized (aiLock) {
failedCurrentKey = "";
prefetchAttempts.remove(cacheKey(para, sent));
currentFailures.remove(cacheKey(para, sent));
}
setCurrentExplanation("", false, "");
setLoading(true);
renderTabs();
toast("重新生成这一句…");
refreshAiWindow(true);
}

void refreshAiWindow(boolean forceCurrent) {
synchronized (aiLock) {
if (!inReader || !aiPanelOn || readerFullscreen || art == null) return;
List<Config.Provider> pool = Config.pool(prefs);
if (pool.isEmpty()) {
for (AiJob job : new ArrayList<>(aiJobs)) cancelJobLocked(job);
if (cachedExplanation(para, sent) == null) {
String sample = sampleExplanation(para, sent);
setCurrentExplanation(sample != null ? sample
: "\u3010拆解\u3011\n还没有可用的 AI 模型。按遥控器菜单键打开设置，勾选一家并填好 Key。",
sample != null, sample != null ? "内置示例" : "");
setLoading(false);
renderTabs();
}
updatePoolStatus();
return;
}
if (forceCurrent) failedCurrentKey = "";
// Task queue: current sentence first, then the next prefetchDepth
// uncached sentences (cached ones are skipped).
List<int[]> queue = new ArrayList<>();
boolean currentCached = !forceCurrent && cachedExplanation(para, sent) != null;
boolean currentFailed = !forceCurrent
&& cacheKey(para, sent).equals(failedCurrentKey)
&& System.currentTimeMillis() - failedCurrentAt < 60000;
if (!currentCached && !currentFailed) queue.add(new int[]{para, sent, 1});
if (prefetchDepth > 0) {
int found = 0, p = para, s = sent;
int lookahead = Math.max(8, prefetchDepth + 4);
for (int step = 0; step < lookahead && found < prefetchDepth; step++) {
if (s + 1 < art.paras.get(p).sentences.size()) s++;
else if (p + 1 < art.paras.size()) { p++; s = 0; }
else break;
if (cachedExplanation(p, s) != null) continue;
Integer att = prefetchAttempts.get(cacheKey(p, s));
if (att != null && att >= 2) continue;
queue.add(new int[]{p, s, 0});
found++;
}
}
// Keep every in-flight job of this article running to completion and
// into the cache, even ones the user flipped past and that fell out of
// the queue. Cancel only jobs from another article, on a model since
// unchecked/edited, in a stale language, or being regenerated.
for (AiJob job : new ArrayList<>(aiJobs)) {
boolean keep = job.artId.equals(art.id);
boolean providerInPool = false;
for (Config.Provider provider : pool) {
if (job.provider.sameAs(provider)) providerInPool = true;
}
if (!providerInPool) keep = false;
if (!effectiveLang().equals(job.lang)) keep = false;
if (forceCurrent && job.artId.equals(art.id) && job.p == para && job.s == sent) keep = false;
if (!keep) cancelJobLocked(job);
else job.current = (job.p == para && job.s == sent);
}
// Free models pull from the queue in order, by user priority first
// and measured latency as tie-break (current: fastest of the top
// priority; prefetch: slowest, keeping fast models free for flips).
// ONLY_PREFETCH models never take the current sentence (unless they
// are the only ready model) but lead prefetch. A task with no
// eligible free model waits; later queue items may still run.
long now = System.currentTimeMillis();
for (int[] d : queue) {
if (jobForLocked(d[0], d[1]) != null) continue;
Config.Provider chosen = null;
for (Config.Provider provider : pool) {
if (providerBusyLocked(provider.name)) continue;
Long down = providerDownUntil.get(provider.name);
if (down != null && down > now) continue;
if (d[2] == 1 && provider.priority == Config.PRIORITY_ONLY_PREFETCH
&& pool.size() > 1) continue;
if (chosen == null) { chosen = provider; continue; }
int rankP = d[2] == 1 ? provider.priority
: provider.priority == Config.PRIORITY_ONLY_PREFETCH ? 2 : provider.priority;
int rankC = d[2] == 1 ? chosen.priority
: chosen.priority == Config.PRIORITY_ONLY_PREFETCH ? 2 : chosen.priority;
if (rankP != rankC) { if (rankP > rankC) chosen = provider; }
else if (d[2] == 1 ? avgMs(provider) < avgMs(chosen)
: avgMs(provider) > avgMs(chosen)) chosen = provider;
}
if (chosen == null) continue;
startJobLocked(d, chosen);
}
// Tasks left queued only because every free model is cooling down:
// wake up when the first one recovers, in case the user is still here.
boolean unassigned = false;
for (int[] d : queue) if (jobForLocked(d[0], d[1]) == null) unassigned = true;
if (unassigned && !aiRetryScheduled) {
long wake = Long.MAX_VALUE;
for (Config.Provider provider : pool) {
Long down = providerDownUntil.get(provider.name);
if (down != null && down > now && !providerBusyLocked(provider.name)) {
wake = Math.min(wake, down);
}
}
if (wake != Long.MAX_VALUE) {
aiRetryScheduled = true;
long delay = Math.max(1000, Math.min(125000, wake - now + 200));
ui.postDelayed(() -> {
synchronized (aiLock) { aiRetryScheduled = false; }
refreshAiWindow(false);
}, delay);
}
}
}
updatePoolStatus();
}

void startJobLocked(int[] d, Config.Provider provider) {
AiJob job = new AiJob();
job.artId = art.id; job.p = d[0]; job.s = d[1]; job.key = cacheKey(d[0], d[1]);
job.current = d[2] == 1; job.lang = effectiveLang();
job.provider = provider;
job.client = new OllamaClient(provider);
job.startedAt = System.currentTimeMillis();
aiJobs.add(job);
Para paraObj = art.paras.get(job.p);
String pText = paraObj.text, sentence = paraObj.sentences.get(job.s);
String title = art.title, section = paraObj.section;
if (paraObj.heading) {
// Explain the heading with the paragraph it introduces as context.
section = "";
if (job.p + 1 < art.paras.size()) {
pText = paraObj.text + "\n" + art.paras.get(job.p + 1).text;
}
}
final String jobText = pText, jobSection = section;
aiExec.execute(() -> runJob(job, jobText, sentence, title, jobSection));
}

void runJob(AiJob job, String pText, String sentence, String title, String section) {
job.client.explain(pText, sentence, title, section, job.lang, new OllamaClient.Listener() {
public void onToken(String full) {
job.partial = full;
long now = System.currentTimeMillis();
if (now - job.lastUi < 120) return;
job.lastUi = now;
ui.post(() -> {
if (isCurrentPos(job) && !readerFullscreen) {
setCurrentExplanation(full, false,
sourceLabel(job.provider.name, job.provider.model, 0));
if (!full.isEmpty()) setLoading(false);
renderTabs();
}
});
}
public void onDone(String full) {
if (full == null || full.trim().isEmpty()) {
handleJobError(job, "AI 返回空内容（" + job.provider.name + "）");
return;
}
long dur = System.currentTimeMillis() - job.startedAt;
cache.put(job.key, full, job.provider.name, job.provider.model, dur);
cache.recordEvent(job.provider.name, job.provider.model, true, dur,
full.length(), job.artId, job.lang, job.current);
synchronized (aiLock) {
aiJobs.remove(job);
prefetchAttempts.remove(job.key);
currentFailures.remove(job.key);
if (job.key.equals(failedCurrentKey)) failedCurrentKey = "";
Long avg = providerAvgMs.get(job.provider.name);
providerAvgMs.put(job.provider.name,
avg == null ? dur : Math.round(avg * 0.6 + dur * 0.4));
}
ui.post(() -> {
if (isCurrentPos(job) && !readerFullscreen) {
setCurrentExplanation(full, true,
sourceLabel(job.provider.name, job.provider.model, dur));
setLoading(false); renderTabs();
}
refreshAiWindow(false);
});
}
public void onError(String message) { handleJobError(job, message); }
});
}

void handleJobError(AiJob job, String message) {
boolean finalFailure = false;
synchronized (aiLock) {
aiJobs.remove(job);
if (job.cancelled) return;
cache.recordEvent(job.provider.name, job.provider.model, false,
System.currentTimeMillis() - job.startedAt, 0,
job.artId, job.lang, job.current);
// Cool the failing model down: rate limits and bad keys longer than a
// plain connect failure (e.g. the Mac being asleep). The task returns
// to the queue and another free model picks it up on refresh.
long now = System.currentTimeMillis();
long down = message.contains("429") ? 60000
: (message.contains("401") || message.contains("403")) ? 120000 : 20000;
providerDownUntil.put(job.provider.name, now + down);
if (!job.current) {
Integer att = prefetchAttempts.get(job.key);
prefetchAttempts.put(job.key, att == null ? 1 : att + 1);
} else if (inReader && art != null && job.artId.equals(art.id)
&& job.p == para && job.s == sent) {
// Current sentence: only give up after every pooled model failed it.
Integer fails = currentFailures.get(job.key);
int n = (fails == null ? 0 : fails) + 1;
currentFailures.put(job.key, n);
if (n >= Math.max(1, Config.pool(prefs).size())) {
finalFailure = true;
failedCurrentKey = job.key;
failedCurrentAt = now;
currentFailures.remove(job.key);
}
}
}
final boolean didFinalFailure = finalFailure;
ui.post(() -> {
if (didFinalFailure && isCurrentPos(job) && !readerFullscreen) {
setLoading(false);
toast(message);
String sample = art != null && art.id.equals(job.artId) ? sampleExplanation(job.p, job.s) : null;
if (sample != null) {
setCurrentExplanation(sample, true, "内置示例"); renderTabs();
}
}
refreshAiWindow(false);
});
}


// ---------- shelf catalog cache ----------
// The shelf must paint instantly on startup, so the last known book list
// (local downloads + NAS placeholders, metadata only) is persisted and
// shown first; background scans then refresh it book by book.
static final String CATALOG_PREF = "shelf_catalog_v1";

void loadCatalogCache() {
try {
String raw = prefs.getString(CATALOG_PREF, "");
if (raw == null || raw.isEmpty()) return;
JSONArray arr = new JSONArray(raw);
Set<String> hidden = hiddenBooks();
Set<String> seen = new HashSet<>();
for (Article a : articles) seen.add(a.id);
for (int i = 0; i < arr.length(); i++) {
JSONObject o = arr.getJSONObject(i);
Article a = new Article();
a.id = o.optString("id");
if (a.id.isEmpty() || hidden.contains(a.id) || !seen.add(a.id)) continue;
a.title = o.optString("title");
a.author = o.optString("author");
a.lang = o.optString("lang");
a.wordCount = o.optInt("wordCount");
a.paraCount = o.optInt("paraCount");
a.localPath = emptyToNull(o.optString("localPath"));
a.remoteUrl = emptyToNull(o.optString("remoteUrl"));
a.remoteSize = o.optLong("remoteSize");
a.coverPath = emptyToNull(o.optString("coverPath"));
a.fileSize = o.optLong("fileSize");
a.fileModified = o.optLong("fileModified");
if (a.localPath != null && !new java.io.File(a.localPath).exists()) {
a.localPath = null; // downloaded copy gone; keep as NAS placeholder
a.fileSize = 0; a.fileModified = 0;
}
if (a.coverPath != null && !new java.io.File(a.coverPath).exists()) a.coverPath = null;
if (a.localPath == null && a.remoteUrl == null) continue;
if (a.title.isEmpty()) a.title = "未命名";
articles.add(a);
}
} catch (Exception ignored) {}
}
static String emptyToNull(String v) {
return v == null || v.isEmpty() ? null : v;
}
void saveCatalogCache() {
try {
JSONArray arr = new JSONArray();
Set<String> hidden = hiddenBooks();
for (Article a : articles) {
if (hidden.contains(a.id)) continue;
if (a.localPath == null && a.remoteUrl == null) continue; // bundled
JSONObject o = new JSONObject();
o.put("id", a.id);
o.put("title", a.title == null ? "" : a.title);
o.put("author", a.author == null ? "" : a.author);
o.put("lang", a.lang == null ? "" : a.lang);
o.put("wordCount", a.wordCount);
o.put("paraCount", articleParaCount(a));
o.put("localPath", a.localPath == null ? "" : a.localPath);
o.put("remoteUrl", a.remoteUrl == null ? "" : a.remoteUrl);
o.put("remoteSize", a.remoteSize);
o.put("coverPath", a.coverPath == null ? "" : a.coverPath);
o.put("fileSize", a.fileSize);
o.put("fileModified", a.fileModified);
arr.put(o);
}
prefs.edit().putString(CATALOG_PREF, arr.toString()).apply();
} catch (Exception ignored) {}
}
Article findArticle(String id) {
for (Article a : articles) if (a.id.equals(id)) return a;
return null;
}

// ---------- NAS (WebDAV) + EPUB ----------
java.net.HttpURLConnection openNas(String url) throws Exception {
java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
if (c instanceof javax.net.ssl.HttpsURLConnection) {
// Home NAS uses a self-signed certificate for its LAN IP; accept it for
// this user-configured NAS address only.
javax.net.ssl.TrustManager[] trustAll = new javax.net.ssl.TrustManager[]{
new javax.net.ssl.X509TrustManager() {
public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
}};
javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
sc.init(null, trustAll, new java.security.SecureRandom());
javax.net.ssl.HttpsURLConnection hc = (javax.net.ssl.HttpsURLConnection) c;
hc.setSSLSocketFactory(sc.getSocketFactory());
hc.setHostnameVerifier((hostname, session) -> true);
}
return c;
}
String nasBase() {
String host = nasHost.trim();
if (!host.startsWith("http://") && !host.startsWith("https://")) {
    // Synology WebDAV: 5005 = HTTP, 5006 = HTTPS
    host = (host.endsWith(":5006") ? "https://" : "http://") + host;
}
while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
String path = nasPath.trim();
if (!path.startsWith("/")) path = "/" + path;
while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
return host + path;
}
String nasAuth() {
return "Basic " + android.util.Base64.encodeToString(
(nasUser + ":" + nasPass).getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
}
void saveNasPrefs() {
prefs.edit().putString("nas_host", nasHost).putString("nas_path", nasPath)
.putString("nas_user", nasUser).putString("nas_pass", nasPass).apply();
}
String bookId(String fileName) {
return "epub-" + Integer.toHexString(fileName.toLowerCase().hashCode());
}
java.io.File booksDir() {
java.io.File d = new java.io.File(getFilesDir(), "books");
d.mkdirs();
return d;
}
void loadLocalBooks() {
// Snapshot current catalog metadata on the UI thread; the background scan
// only reads the snapshot and posts merges back to the UI thread.
final Map<String, Article> snapshot = new HashMap<>();
for (Article a : articles) {
Article copy = new Article();
copy.id = a.id; copy.title = a.title; copy.author = a.author; copy.lang = a.lang;
copy.wordCount = a.wordCount; copy.paraCount = articleParaCount(a);
copy.localPath = a.localPath; copy.remoteUrl = a.remoteUrl; copy.remoteSize = a.remoteSize;
copy.coverPath = a.coverPath; copy.fileSize = a.fileSize; copy.fileModified = a.fileModified;
snapshot.put(copy.id, copy);
}
localStatus = "正在更新本地书库…";
if (footerPos != null && !inReader) footerPos.setText(shelfFooterStatus());
shelfIo.execute(() -> {
java.io.File[] parts = booksDir().listFiles((d, n) -> n.toLowerCase().endsWith(".part"));
if (parts != null) for (java.io.File pf : parts) pf.delete();
java.io.File[] files = booksDir().listFiles((d, n) -> n.toLowerCase().endsWith(".epub"));
if (files == null) files = new java.io.File[0];
Arrays.sort(files, Comparator.comparing(java.io.File::getName));
Set<String> presentIds = new HashSet<>();
List<java.io.File> needBody = new ArrayList<>();
for (java.io.File f : files) {
if (destroyed) return;
String id = bookId(f.getName());
presentIds.add(id);
Article existing = snapshot.get(id);
boolean unchanged = existing != null
&& f.getAbsolutePath().equals(existing.localPath)
&& existing.fileSize == f.length()
&& existing.fileModified == f.lastModified()
&& existing.title != null && !existing.title.isEmpty()
&& (existing.coverPath == null || new java.io.File(existing.coverPath).exists());
if (unchanged) {
if (existing.paraCount == 0) needBody.add(f);
continue; // cached catalog entry is already on the shelf
}
try {
Article meta = articleFromEpubMetadata(f, f.getName());
if (existing != null && existing.fileSize == f.length()
&& existing.fileModified == f.lastModified()) {
// Same file, just repairing a missing cover etc.: keep known counts.
meta.paraCount = existing.paraCount;
meta.wordCount = existing.wordCount;
if (meta.lang == null || meta.lang.isEmpty()) meta.lang = existing.lang;
}
if (meta.paraCount == 0) needBody.add(f);
ui.post(() -> {
mergeArticle(meta);
scheduleShelfRefresh(true);
});
} catch (Exception ignored) {
// Corrupt/unsupported EPUB: keep any cached card, skip new ones.
}
}
// Reconcile deletions once the directory listing is known.
ui.post(() -> {
for (int i = articles.size() - 1; i >= 0; i--) {
Article a = articles.get(i);
if (a.localPath != null && !presentIds.contains(a.id)) {
if (a.remoteUrl != null) {
a.localPath = null; a.fileSize = 0; a.fileModified = 0;
} else {
articles.remove(i);
}
}
}
focusIdx = Math.max(0, Math.min(focusIdx, Math.max(0, articles.size() - 1)));
localStatus = "";
scheduleShelfRefresh(true);
});
// Fill in paragraph counts (for progress %) in the background, most
// recently read first, pausing while the user is actually reading.
needBody.sort((x, y) -> Long.compare(
prefs.getLong(bookId(y.getName()) + ":last", 0),
prefs.getLong(bookId(x.getName()) + ":last", 0)));
for (java.io.File f : needBody) {
String id = bookId(f.getName());
while (inReader && !destroyed) {
try { Thread.sleep(500); } catch (InterruptedException e) { return; }
}
if (destroyed) return;
if (bodyLoadedIds.contains(id)) continue;
long size = f.length(), modified = f.lastModified();
try {
Article parsed = articleFromEpub(f, f.getName());
if (f.length() != size || f.lastModified() != modified) continue;
ui.post(() -> {
mergeArticle(parsed);
scheduleShelfRefresh(true);
});
} catch (Exception e) {
// Remember the failure (paraCount -1) so we do not re-parse a broken
// book on every startup; opening it still reports the real error.
ui.post(() -> {
Article a = findArticle(id);
if (a != null && a.paraCount == 0 && a.paras.isEmpty()) {
a.paraCount = -1;
saveCatalogCache();
}
});
}
}
});
}
java.util.Set<String> hiddenBooks() {
return new java.util.HashSet<>(prefs.getStringSet("hidden_books", new java.util.HashSet<>()));
}
/** Merge a catalog/metadata/full article into the shelf, preserving the
 *  richer data (parsed body, OPF title, known counts) already present.
 *  Returns the article now on the shelf, or null if hidden. UI thread only. */
Article mergeArticle(Article incoming) {
if (hiddenBooks().contains(incoming.id)) return null;
if (!incoming.paras.isEmpty()) bodyLoadedIds.add(incoming.id);
for (int i = 0; i < articles.size(); i++) {
Article existing = articles.get(i);
if (!existing.id.equals(incoming.id)) continue;
if (!incoming.paras.isEmpty() && existing.paras.isEmpty()) {
if (incoming.remoteUrl == null) incoming.remoteUrl = existing.remoteUrl;
if (incoming.remoteSize == 0) incoming.remoteSize = existing.remoteSize;
if (incoming.coverPath == null) incoming.coverPath = existing.coverPath;
articles.set(i, incoming);
return incoming;
}
updateArticleMetadata(existing, incoming);
return existing;
}
articles.add(incoming);
return incoming;
}
void updateArticleMetadata(Article dst, Article src) {
boolean remotePlaceholder = src.localPath == null && src.paras.isEmpty();
// A NAS placeholder only knows the file name; never let it downgrade
// real OPF metadata already on the card.
if (src.title != null && !src.title.isEmpty()
&& (!remotePlaceholder || dst.title == null || dst.title.isEmpty())) dst.title = src.title;
if (src.author != null && !src.author.isEmpty()) dst.author = src.author;
if (src.lang != null && !src.lang.isEmpty()) dst.lang = src.lang;
if (src.wordCount > 0) dst.wordCount = src.wordCount;
if (src.paraCount > 0) dst.paraCount = src.paraCount;
else if (src.paraCount < 0 && dst.paraCount == 0) dst.paraCount = src.paraCount;
if (src.localPath != null) dst.localPath = src.localPath;
if (src.remoteUrl != null) dst.remoteUrl = src.remoteUrl;
if (src.remoteSize > 0) dst.remoteSize = src.remoteSize;
if (src.coverPath != null) dst.coverPath = src.coverPath;
if (src.fileSize > 0) dst.fileSize = src.fileSize;
if (src.fileModified > 0) dst.fileModified = src.fileModified;
}
Article articleFromEpub(java.io.File f, String fileName) throws Exception {
Epub.Book b = Epub.parse(f);
Article a = new Article();
a.id = bookId(fileName);
a.title = b.title;
a.author = b.author;
a.lang = b.lang.isEmpty() ? "en" : b.lang;
a.wordCount = b.wordCount;
a.localPath = f.getAbsolutePath();
a.fileSize = f.length();
a.fileModified = f.lastModified();
for (Epub.ParaData pd : b.paras) {
Para para = new Para();
para.section = pd.section;
para.text = pd.text;
para.sentences = pd.sentences;
para.splitStable = pd.splitStable;
para.heading = pd.heading;
a.paras.add(para);
}
a.paraCount = a.paras.size();
writeCover(a, b);
return a;
}
Article articleFromEpubMetadata(java.io.File f, String fileName) throws Exception {
Epub.Book b = Epub.parseMetadata(f);
Article a = new Article();
a.id = bookId(fileName);
a.title = b.title;
a.author = b.author;
a.lang = b.lang; // may be ""; full parse detects it later
a.localPath = f.getAbsolutePath();
a.fileSize = f.length();
a.fileModified = f.lastModified();
writeCover(a, b);
return a;
}
void writeCover(Article a, Epub.Book b) {
if (b.cover == null || b.cover.length == 0) return;
try {
java.io.File cover = new java.io.File(getFilesDir(), "covers/" + a.id + "." + b.coverExt);
cover.getParentFile().mkdirs();
try (java.io.FileOutputStream out = new java.io.FileOutputStream(cover)) { out.write(b.cover); }
a.coverPath = cover.getAbsolutePath();
coverFailed.remove(a.coverPath);
} catch (Exception ignored) {}
}
void scanNas(boolean announce) {
if (nasUser.isEmpty()) { if (announce) toast("先在设置里填 NAS 账号"); return; }
saveNasPrefs();
if (announce) toast("正在扫描 NAS 书库…");
nasIo.execute(() -> {
try {
java.net.HttpURLConnection c = openNas(nasBase() + "/");
try {
c.setRequestMethod("PROPFIND");
} catch (java.net.ProtocolException pe) {
// Android's HttpURLConnection rejects WebDAV methods; set the field directly.
java.lang.reflect.Field mf = java.net.HttpURLConnection.class.getDeclaredField("method");
mf.setAccessible(true);
mf.set(c, "PROPFIND");
}
c.setRequestProperty("Depth", "1");
c.setRequestProperty("Authorization", nasAuth());
c.setConnectTimeout(6000);
c.setReadTimeout(10000);
int code = c.getResponseCode();
if (code == 401 || code == 403) throw new Exception("NAS 账号或密码不对（" + code + "）");
if (code >= 400) throw new Exception("NAS 返回 " + code + "，检查地址/路径/WebDAV 是否开启");
String xml = new String(readAll(c.getInputStream()), StandardCharsets.UTF_8);
List<Article> found = new ArrayList<>();
java.util.regex.Matcher responses = java.util.regex.Pattern.compile("(?is)<[^>]*response[^>]*>(.*?)</[^>]*response>").matcher(xml);
while (responses.find()) {
String block = responses.group(1);
java.util.regex.Matcher hrefM = java.util.regex.Pattern.compile("(?is)<[^>]*href[^>]*>(.*?)</[^>]*href>").matcher(block);
if (!hrefM.find()) continue;
String href = Epub.stripTags(hrefM.group(1));
String decoded = java.net.URLDecoder.decode(href, "UTF-8");
String name = decoded.substring(decoded.lastIndexOf('/') + 1);
if (!name.toLowerCase().endsWith(".epub")) continue;
Article a = new Article();
a.id = bookId(name);
a.title = name.replaceAll("(?i)\\.epub$", "");
a.author = "";
a.lang = ""; // unknown until downloaded and parsed
a.remoteUrl = href.startsWith("http") ? href
: nasBase().substring(0, nasBase().indexOf('/', nasBase().indexOf("://") + 3)) + (href.startsWith("/") ? href : "/" + href);
java.util.regex.Matcher lenM = java.util.regex.Pattern.compile("(?is)<[^>]*getcontentlength[^>]*>(\\d+)<").matcher(block);
if (lenM.find()) a.remoteSize = Long.parseLong(lenM.group(1));
found.add(a);
}
ui.post(() -> {
Set<String> foundIds = new HashSet<>();
for (Article a : found) { foundIds.add(a.id); mergeArticle(a); }
// Reconcile: NAS placeholders that vanished from the folder leave the
// shelf; downloaded local copies stay.
for (int i = articles.size() - 1; i >= 0; i--) {
Article a = articles.get(i);
if (a.remoteUrl != null && a.localPath == null && a.paras.isEmpty()
&& !foundIds.contains(a.id)) articles.remove(i);
}
focusIdx = Math.max(0, Math.min(focusIdx, Math.max(0, articles.size() - 1)));
nasStatus = "NAS 书库 " + found.size() + " 本";
scheduleShelfRefresh(true);
if (announce) toast(found.isEmpty() ? "NAS 文件夹里没找到 EPUB" : "扫描完成：" + found.size() + " 本 EPUB");
});
} catch (Exception e) {
ui.post(() -> {
// Keep showing the cached catalog; a failed scan must not empty the shelf.
nasStatus = "NAS 连不上：" + e.getMessage();
scheduleShelfRefresh(false);
if (announce) toast("扫描没成功：" + e.getMessage());
});
}
});
}
byte[] readAll(InputStream in) throws Exception {
java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
byte[] buf = new byte[8192];
int n;
while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
in.close();
return out.toByteArray();
}
void downloadAndOpen(Article target) {
openingBookId = target.id;
toast("正在下载《" + target.title + "》…");
io.execute(() -> {
try {
String fileName = java.net.URLDecoder.decode(
target.remoteUrl.substring(target.remoteUrl.lastIndexOf('/') + 1), "UTF-8");
java.io.File dest = new java.io.File(booksDir(), fileName);
java.io.File part = new java.io.File(booksDir(), fileName + ".part");
java.net.HttpURLConnection c = openNas(target.remoteUrl);
c.setRequestProperty("Authorization", nasAuth());
c.setConnectTimeout(8000);
c.setReadTimeout(30000);
if (c.getResponseCode() >= 400) throw new Exception("下载没成功（NAS 返回 " + c.getResponseCode() + "）");
long total = c.getContentLengthLong();
if (total <= 0) total = target.remoteSize;
long done = 0;
int lastPct = -1;
try (InputStream in = c.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(part)) {
byte[] buf = new byte[16384];
int n;
while ((n = in.read(buf)) > 0) {
out.write(buf, 0, n);
done += n;
if (total > 0) {
int pct = (int) (done * 100 / total);
if (pct >= lastPct + 5 || pct == 100) {
lastPct = pct;
final int showPct = pct;
ui.post(() -> toast("下载《" + target.title + "》" + showPct + "%"));
}
}
}
}
if (dest.exists()) dest.delete();
if (!part.renameTo(dest)) throw new Exception("保存下载文件失败");
ui.post(() -> toast("下载完成，正在解析…"));
Article parsed = articleFromEpub(dest, fileName);
parsed.remoteUrl = target.remoteUrl;
ui.post(() -> {
openingBookId = "";
Article merged = mergeArticle(parsed);
saveCatalogCache();
if (merged == null) { toast("这本书已被移除"); return; }
focusIdx = articles.indexOf(merged);
openArticle();
});
} catch (Exception e) {
try {
String fn = java.net.URLDecoder.decode(
target.remoteUrl.substring(target.remoteUrl.lastIndexOf('/') + 1), "UTF-8");
new java.io.File(booksDir(), fn + ".part").delete();
} catch (Exception ignored) {}
ui.post(() -> {
openingBookId = "";
toast("打开失败：" + e.getMessage());
});
}
});
}

// ---------- settings ----------
static final String[] SETTING_LABELS = {"", "", "", "", "", "", "",
"", "", "", "", "", "",
"显示 AI 拆解", "正文字号", "字体", "主题", "行距", "分屏比例", "提前生成", "精读语言",
"NAS 地址", "NAS 文件夹", "NAS 账号", "NAS 密码", "重新扫描", "", "拆解字号", "生成记录"};

// Settings main page is just three submenu entries; each submenu holds
// its own rows. There is no save button: every change applies and
// persists immediately, Back/Menu just closes. Row ids stay global so
// actions/labels are shared across pages.
static final int ROW_POOL_ENTRY = -1;
static final int ROW_READING_ENTRY = -2;
static final int ROW_NAS_ENTRY = -3;
static final int[] SETTINGS_MAIN_ROWS = {ROW_POOL_ENTRY, 28, ROW_READING_ENTRY, ROW_NAS_ENTRY};
static final int[] SETTINGS_READING_ROWS = {13, 14, 27, 15, 16, 17, 18, 19, 20};
static final int[] SETTINGS_NAS_ROWS = {21, 22, 23, 24, 25};
// Editor rows live far away from preset indices: preset rows are
// 0..PRESETS.length-1 and grow as presets are added (v0.13.1 added
// 智谱/魔搭 and silently shadowed the old editor rows 7/8).
static final int ROW_EDIT_TYPE = 101;
static final int ROW_EDIT_URL = 102;
static final int ROW_EDIT_MODEL = 103;
static final int ROW_EDIT_KEY = 104;
static final int ROW_EDIT_TEST = 105;
static final int ROW_EDIT_PRIORITY = 106;
static final int ROW_EDIT_ENABLED = 107;
// One provider's detail page: enable switch first, then its config.
static final int[] POOL_DETAIL_ROWS = {ROW_EDIT_ENABLED, ROW_EDIT_TYPE,
ROW_EDIT_URL, ROW_EDIT_MODEL, ROW_EDIT_KEY, ROW_EDIT_PRIORITY, ROW_EDIT_TEST};
int[] poolRows() {
int n = Config.PRESETS.length;
// Order is computed once when the pool page opens and frozen while it is
// open: toggling a model or changing priority must not reshuffle the list
// under the focus (the row would jump across the screen). Re-entering the
// page re-sorts, connected models first.
if (poolOrderCache == null || poolOrderCache.length != n) {
Integer[] order = new Integer[n];
for (int i = 0; i < n; i++) order[i] = i;
java.util.Arrays.sort(order, (a, b) -> {
int ta = presetTier(a), tb = presetTier(b);
if (ta != tb) return ta - tb;
int pa = Config.presetProvider(a, prefs).priority;
int pb = Config.presetProvider(b, prefs).priority;
return pa != pb ? pb - pa : a - b;
});
poolOrderCache = new int[n];
for (int i = 0; i < n; i++) poolOrderCache[i] = order[i];
}
int[] rows = new int[n];
for (int i = 0; i < n; i++) rows[i] = poolOrderCache[i];
return rows;
}
/** Pool list ordering: connected models float to the top. */
int presetTier(int idx) {
boolean enabled = Config.isEnabled(idx, prefs);
boolean ready = Config.presetProvider(idx, prefs).ready();
if (enabled && ready) return 0;
if (enabled) return 1;
if (ready) return 2;
return 3;
}
int[] settingsPageRows() {
if (settingsInPoolDetail) return POOL_DETAIL_ROWS;
if (settingsInPool) return poolRows();
if (settingsSubPage == 1) return SETTINGS_READING_ROWS;
if (settingsSubPage == 2) return SETTINGS_NAS_ROWS;
return SETTINGS_MAIN_ROWS;
}
void enterSubPage(int page) {
settingsSubPage = page;
settingsFocus = settingsPageRows()[0];
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
void exitSubPage() {
Config.save(prefs);
saveNasPrefs();
settingsFocus = settingsSubPage == 1 ? ROW_READING_ENTRY : ROW_NAS_ENTRY;
settingsSubPage = 0;
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
void moveSettingsFocus(int delta) {
if (settingsInStats) {
int n = Math.max(1, settingsStats.size());
settingsFocus = Math.max(0, Math.min(n - 1, settingsFocus + delta));
renderSettings();
return;
}
int[] rows = settingsPageRows();
int idx = 0;
for (int i = 0; i < rows.length; i++) if (rows[i] == settingsFocus) idx = i;
idx = Math.max(0, Math.min(rows.length - 1, idx + delta));
settingsFocus = rows[idx];
renderSettings();
}
void enterPoolSettings() {
settingsInPool = true;
settingsInPoolDetail = false;
settingsInStats = false;
poolOrderCache = null; // fresh sort on entry, then frozen (see poolRows)
settingsFocus = poolRows()[0];
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
/** OK on a model opens its own detail page; the edit target is set
 *  here, once, instead of following focus through the list. */
void openPoolDetail(int idx) {
Config.save(prefs);
Config.applyPreset(idx, prefs);
Config.save(prefs);
settingsInPoolDetail = true;
settingsFocus = ROW_EDIT_ENABLED;
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
void exitPoolDetail() {
Config.save(prefs);
settingsInPoolDetail = false;
settingsFocus = Config.presetIndex();
renderSettings();
}
void togglePresetEnabled(int idx) {
boolean on = !Config.isEnabled(idx, prefs);
if (!Config.setEnabled(idx, on, prefs)) {
toast("至少留一家模型");
} else {
Config.save(prefs);
if (inReader) refreshAiWindow(false);
}
renderSettings();
}
void exitPoolSettings() {
Config.save(prefs);
poolOrderCache = null;
settingsInPool = false;
settingsInPoolDetail = false;
settingsInStats = false;
settingsFocus = ROW_POOL_ENTRY;
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
void enterStatsSettings() {
settingsInStats = true;
settingsInPool = false;
settingsInPoolDetail = false;
settingsStats = cache.generationStats();
settingsFocus = 0;
if (settingsScroll != null) settingsScroll.scrollTo(0, 0);
renderSettings();
}
void exitStatsSettings() {
settingsInStats = false;
settingsFocus = 28;
renderSettings();
}
String poolSummaryValue() {
java.util.List<Config.Provider> pool = Config.pool(prefs);
if (pool.isEmpty()) {
int enabled = 0;
for (int i = 0; i < Config.PRESETS.length; i++) {
if (Config.isEnabled(i, prefs)) enabled++;
}
return enabled > 0 ? "已勾选，但还不能用 ›" : "还没选模型 ›";
}
StringBuilder names = new StringBuilder();
for (int i = 0; i < pool.size() && i < 2; i++) {
if (names.length() > 0) names.append("、");
names.append(pool.get(i).shortName());
}
if (pool.size() > 2) return pool.size() + " 家可用 · " + names + "… ›";
return names + " ›";
}

String settingLabel(int row) {
if (row == ROW_POOL_ENTRY) return "AI 模型";
if (row == ROW_READING_ENTRY) return "阅读设置";
if (row == ROW_NAS_ENTRY) return "NAS 书库";
if (row >= 0 && row < Config.PRESETS.length) {
return (Config.isEnabled(row, prefs) ? "✓ " : "○ ") + Config.displayName(Config.PRESETS[row][0]);
}
switch (row) {
case ROW_EDIT_ENABLED: return "启用";
case ROW_EDIT_TYPE: return "接口格式";
case ROW_EDIT_URL: return "Base URL";
case ROW_EDIT_MODEL: return "模型";
case ROW_EDIT_KEY: return "API Key";
case ROW_EDIT_PRIORITY: return "优先级";
case ROW_EDIT_TEST: return "测试连接";
default: return SETTING_LABELS[row];
}
}

/** Relative word for a font size, so the number means something from
 *  the couch: thresholds are [小|偏小|适中|大|特大] upper bounds. */
String sizeWord(int size, int s, int ms, int m, int l) {
return size <= s ? "小" : size <= ms ? "偏小" : size <= m ? "适中"
: size <= l ? "大" : "特大";
}

String settingValue(int row) {
if (row == ROW_POOL_ENTRY) return poolSummaryValue();
if (row == ROW_READING_ENTRY) return "正文 " + fontSize + " · 拆解 " + aiFontSize + " ›";
if (row == ROW_NAS_ENTRY) return nasHost.isEmpty() ? "未配置 ›" : nasHost + " ›";
if (row >= 0 && row < Config.PRESETS.length) {
Config.Provider provider = Config.presetProvider(row, prefs);
if (!provider.usable()) return "还没填完 ›";
String suffix = provider.priority == Config.PRIORITY_NORMAL ? ""
: " · " + Config.priorityLabel(provider.priority);
String free = Config.PRESETS[row][0].contains("（免费）")
&& provider.model.equals(Config.PRESETS[row][3]) ? " · 免费额度" : "";
if (!provider.ready()) return provider.model + " · 还没填 Key" + suffix + " ›";
return provider.model + free + suffix + " ›";
}
switch (row) {
case ROW_EDIT_ENABLED:
return "‹ " + (Config.isEnabled(Config.presetIndex(), prefs) ? "已启用" : "已停用") + " ›";
case ROW_EDIT_TYPE: return "‹ " + (Config.isOllama() ? "Ollama" : "OpenAI 兼容") + " ›";
case ROW_EDIT_URL: return Config.baseUrl.isEmpty() ? "（未填）" : Config.baseUrl;
case ROW_EDIT_MODEL: return Config.model.isEmpty() ? "（未填）" : Config.model;
case ROW_EDIT_KEY: return Config.apiKey.isEmpty() ? "（未填，本地模型不用）"
: "••••••••" + Config.apiKey.substring(Math.max(0, Config.apiKey.length() - 4));
case ROW_EDIT_PRIORITY: return "‹ " + Config.priorityLabel(Config.priority) + " ›";
case ROW_EDIT_TEST:
if (testRunning) return "测试中…";
return testStateKey.equals(testEditKey()) && !testStateText.isEmpty()
? "OK 重新测试" : "OK 开始测试";
case 13: return "‹ " + (aiPanelOn ? "显示" : "隐藏") + " ›";
case 14: return "‹ " + fontSize + " · " + sizeWord(fontSize, 19, 23, 27, 31) + " ›";
case 27: return "‹ " + aiFontSize + " · " + sizeWord(aiFontSize, 15, 18, 21, 24) + " ›";
case 15: return "‹ " + ("sans".equals(fontFamily) ? "无衬线" : "system".equals(fontFamily) ? "系统" : "衬线") + " ›";
case 16: return "‹ " + (lightTheme ? "浅色（纸面）" : "深色（夜间）") + " ›";
case 17: return "‹ " + String.format("%.2f", lineSpacing) + " 倍 ›";
case 18: return "‹ 正文 " + splitLeft + "% · AI " + (100 - splitLeft) + "% ›";
case 19: return "‹ " + (prefetchDepth == 0 ? "关" : "后面 " + prefetchDepth + " 句") + " ›";
case 20: return "‹ " + langSettingLabel() + " ›";
case 21: return nasHost.isEmpty() ? "（未填）" : nasHost;
case 22: return nasPath.isEmpty() ? "（未填）" : nasPath;
case 23: return nasUser.isEmpty() ? "（未填）" : nasUser;
case 24: return nasPass.isEmpty() ? "（未填）" : "••••••••";
case 25: return "OK 开始";
case 28: {
int total = cache.generationOkTotal();
return total == 0 ? "暂无记录 ›" : "一共生成 " + total + " 句 ›";
}
default: return "";
}
}

String langSettingLabel() {
if (inReader && art != null) {
String ov = prefs.getString(art.id + ":lang_override", "");
if (!ov.isEmpty()) return OllamaClient.langName(ov) + " · 只这本书";
if (!"auto".equals(langMode)) return OllamaClient.langName(langMode) + " · 所有书";
return "自动（识别为" + OllamaClient.langName(effectiveLang()) + "）";
}
return "auto".equals(langMode) ? "自动识别" : OllamaClient.langName(langMode) + " · 所有书";
}

// Signatures of each settings category, taken when settings open, so
// closing can report only what actually changed (changing a font size
// must not announce the AI pool, and changing nothing stays silent).
String poolSignature() {
StringBuilder sb = new StringBuilder();
for (int i = 0; i < Config.PRESETS.length; i++) {
Config.Provider p = Config.presetProvider(i, prefs);
sb.append(Config.isEnabled(i, prefs) ? 1 : 0).append('|')
.append(p.type).append('|').append(p.baseUrl).append('|')
.append(p.model).append('|').append(p.apiKey.hashCode()).append('|')
.append(p.priority).append(';');
}
return sb.toString();
}
String readingSignature() {
String ov = inReader && art != null ? prefs.getString(art.id + ":lang_override", "") : "";
return aiPanelOn + "|" + fontSize + "|" + aiFontSize + "|" + fontFamily + "|"
+ lightTheme + "|" + lineSpacing + "|" + splitLeft + "|" + prefetchDepth
+ "|" + langMode + "|" + ov;
}
String nasSignature() {
return nasHost + "|" + nasPath + "|" + nasUser + "|" + nasPass.hashCode();
}

void openSettings() {
settingsOpen = true;
settingsInPool = false;
settingsInPoolDetail = false;
settingsInStats = false;
settingsSubPage = 0;
settingsFocus = ROW_POOL_ENTRY;
poolOrderCache = null;
settingsSnapPool = poolSignature();
settingsSnapReading = readingSignature();
settingsSnapNas = nasSignature();
settingsView.setVisibility(View.VISIBLE);
renderSettings();
}

void closeSettings(boolean save) {
settingsOpen = false;
settingsInPool = false;
settingsInPoolDetail = false;
settingsInStats = false;
settingsSubPage = 0;
poolOrderCache = null;
settingsView.setVisibility(View.GONE);
if (save) {
Config.save(prefs);
saveNasPrefs();
boolean poolChanged = !poolSignature().equals(settingsSnapPool);
boolean readingChanged = !readingSignature().equals(settingsSnapReading);
// Changes apply immediately, so closing stays silent; only warn when
// the pool was left with nothing usable.
if (poolChanged && Config.pool(prefs).isEmpty()) {
toast("没有可用的 AI 模型，去设置里勾选并填 Key");
}
if (inReader && (poolChanged || readingChanged)) scheduleExplain();
}
}

void renderSettings() {
if (settingsTitle != null) {
settingsTitle.setText(settingsInStats ? "生成记录"
: settingsInPoolDetail ? Config.displayName(Config.providerName)
: settingsInPool ? "AI 模型"
: settingsSubPage == 1 ? "阅读设置"
: settingsSubPage == 2 ? "NAS 书库" : "设置");
}
if (settingsHint != null) {
settingsHint.setText(settingsInStats
? "↑↓ 查看 · OK 刷新 · 返回上一级"
: settingsInPoolDetail ? "←→ 调整 · OK 编辑 · 返回上一级"
: settingsInPool
? "OK 打开一家改设置，←→ 勾选/取消。勾选的模型一起生成：正在看的句子优先，后面的提前准备。Key 只存在这台电视上。"
: settingsSubPage == 1 ? "←→ 调整，改完直接生效 · 返回上一级"
: settingsSubPage == 2 ? "OK 编辑 · 返回上一级"
: "↑↓ 选择 · OK 进入 · 返回关闭");
}
if (settingsInStats) { renderStatsPage(); return; }
settingsRows.removeAllViews();
int[] rows = settingsPageRows();
int focusChildIdx = 0;
boolean firstGroup = true;
for (int i : rows) {
String group = null;
if (settingsInPool && !settingsInPoolDetail && i == rows[0]) group = "勾选要用的模型";
if (group != null) {
TextView groupView = tv(group, 17, ACCENT);
groupView.setTypeface(Typeface.DEFAULT_BOLD);
groupView.setPadding(dp(4), firstGroup ? dp(2) : dp(18), 0, dp(10));
settingsRows.addView(groupView);
firstGroup = false;
}
if (i == settingsFocus) focusChildIdx = settingsRows.getChildCount();
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
row.setGravity(Gravity.CENTER_VERTICAL);
row.setPadding(dp(20), dp(13), dp(20), dp(13));
row.setBackground(bg(i == settingsFocus ? PANEL2 : PANEL, dp(12), i == settingsFocus ? ACCENT : 0));
LinearLayout.LayoutParams rlp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
rlp.bottomMargin = dp(8);
row.setLayoutParams(rlp);
TextView label = tv(settingLabel(i), 19, i == settingsFocus ? TEXT : MUTED);
row.addView(label, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
TextView value = tv(settingValue(i), 17, i == settingsFocus ? ACCENT : TEXT);
value.setSingleLine(true);
value.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
value.setGravity(Gravity.CENTER);
value.setPadding(dp(16), dp(7), dp(16), dp(7));
value.setBackground(bg(i == settingsFocus ? BG : PANEL2, dp(999), i == settingsFocus ? ACCENT : 0));
LinearLayout.LayoutParams vlp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
vlp.leftMargin = dp(20);
row.addView(value, vlp);
settingsRows.addView(row);
if (i == ROW_EDIT_TEST && !testRunning
&& testStateKey.equals(testEditKey()) && !testStateText.isEmpty()) {
TextView result = tv(testStateText, 16, TEXT);
result.setPadding(dp(20), dp(12), dp(20), dp(12));
result.setBackground(bg(PANEL2, dp(12), 0));
LinearLayout.LayoutParams resLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
resLp.bottomMargin = dp(8);
result.setLayoutParams(resLp);
settingsRows.addView(result);
}
}
scrollSettingsToChild(focusChildIdx);
}

/** Scroll only when the focused row is (nearly) out of view, and only as
 *  far as needed. Always re-centering made the list lurch on every key
 *  press and every re-render, with smooth-scroll animations chasing
 *  each other when keys repeated. */
void scrollSettingsToChild(final int childIdx) {
final int gen = ++settingsRenderGen;
settingsScroll.post(() -> {
if (gen != settingsRenderGen) return;
if (childIdx < 0 || childIdx >= settingsRows.getChildCount()) return;
int viewH = settingsScroll.getHeight();
if (viewH <= 0) return;
View row = settingsRows.getChildAt(childIdx);
int viewTop = settingsScroll.getScrollY();
int margin = dp(16);
if (row.getTop() < viewTop + margin) {
settingsScroll.smoothScrollTo(0, Math.max(0, row.getTop() - dp(56)));
} else if (row.getBottom() > viewTop + viewH - margin) {
settingsScroll.smoothScrollTo(0, row.getBottom() - viewH + margin);
}
});
}


/** Fun page: who generated what share of the explanations, how fast,
 *  how reliably. Bars are share of successful generations. */
void renderStatsPage() {
settingsRows.removeAllViews();
int totalOk = 0, totalFail = 0;
long weightedDur = 0;
for (CacheDb.Stat st : settingsStats) {
totalOk += st.okCount;
totalFail += st.failCount;
weightedDur += st.avgDurMs * st.okCount;
}
StringBuilder summary = new StringBuilder();
summary.append("一共生成 ").append(totalOk).append(" 句");
if (totalFail > 0) summary.append(" · 失败 ").append(totalFail).append(" 次");
if (totalOk > 0) {
summary.append(" · 平均 ")
.append(String.format(Locale.US, "%.1f 秒", weightedDur / 1000f / totalOk));
}
if (inReader && art != null) {
summary.append(" · 这本书 ").append(cache.generationOkForArt(art.id)).append(" 句");
}
TextView head = tv(summary.toString(), 16, ACCENT);
head.setTypeface(Typeface.DEFAULT_BOLD);
head.setPadding(dp(4), dp(2), 0, dp(12));
settingsRows.addView(head);
if (settingsStats.isEmpty()) {
TextView empty = tv("还没有生成记录，读几句再回来看看谁干的活最多。", 17, MUTED);
empty.setPadding(dp(20), dp(18), dp(20), dp(18));
empty.setBackground(bg(PANEL2, dp(12), ACCENT));
settingsRows.addView(empty);
return;
}
int[] barColors = {ACCENT, ACCENT2, Color.parseColor("#7EA8E8"),
Color.parseColor("#B49AE0"), Color.parseColor("#E88CA0"),
Color.parseColor("#E8D07E"), Color.parseColor("#8ED0A0")};
java.text.SimpleDateFormat fmt =
new java.text.SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);
int focusChildIdx = 1;
for (int i = 0; i < settingsStats.size(); i++) {
CacheDb.Stat st = settingsStats.get(i);
if (i == settingsFocus) focusChildIdx = settingsRows.getChildCount();
LinearLayout card = new LinearLayout(this);
card.setOrientation(LinearLayout.VERTICAL);
card.setPadding(dp(20), dp(14), dp(20), dp(14));
card.setBackground(bg(i == settingsFocus ? PANEL2 : PANEL, dp(12),
i == settingsFocus ? ACCENT : 0));
LinearLayout.LayoutParams clp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
clp.bottomMargin = dp(10);
card.setLayoutParams(clp);
LinearLayout top = new LinearLayout(this);
top.setOrientation(LinearLayout.HORIZONTAL);
top.setGravity(Gravity.CENTER_VERTICAL);
String providerShort = Config.displayName(st.provider);
String name = providerShort.isEmpty() ? st.model
: st.model.isEmpty() ? providerShort : providerShort + " · " + st.model;
TextView nameView = tv(name, 18, i == settingsFocus ? TEXT : MUTED);
nameView.setSingleLine(true);
nameView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
top.addView(nameView, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
int share = totalOk > 0 ? Math.round(st.okCount * 100f / totalOk) : 0;
TextView count = tv(st.okCount + " 次 · " + share + "%", 18, ACCENT);
count.setTypeface(Typeface.DEFAULT_BOLD);
top.addView(count);
card.addView(top);
// share bar
LinearLayout barBox = new LinearLayout(this);
barBox.setOrientation(LinearLayout.HORIZONTAL);
barBox.setBackground(bg(PANEL2, dp(999), 0));
LinearLayout.LayoutParams blp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(10), 0);
blp.topMargin = dp(10);
barBox.setLayoutParams(blp);
View fill = new View(this);
fill.setBackground(bg(barColors[i % barColors.length], dp(999), 0));
barBox.addView(fill, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, share)));
View rest = new View(this);
barBox.addView(rest, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0, 100 - share)));
card.addView(barBox);
int attempts = st.okCount + st.failCount;
int rate = attempts > 0 ? Math.round(st.okCount * 100f / attempts) : 100;
String chars = st.totalChars >= 10000
? String.format(Locale.US, "%.1f万字", st.totalChars / 10000f)
: st.totalChars + "字";
String detail = "平均 " + String.format(Locale.US, "%.1f 秒", st.avgDurMs / 1000f)
+ " · 成功率 " + rate + "%"
+ (st.failCount > 0 ? "（失败 " + st.failCount + "）" : "")
+ " · 共生成 " + chars
+ (st.lastTs > 0 ? " · 最近 " + fmt.format(new java.util.Date(st.lastTs)) : "");
TextView detailView = tv(detail, 15, MUTED);
detailView.setPadding(0, dp(8), 0, 0);
card.addView(detailView);
settingsRows.addView(card);
}
scrollSettingsToChild(focusChildIdx);
}

/** Identity of the edit target a test result belongs to; editing any of
 *  these fields invalidates the shown result. */
String testEditKey() {
return Config.providerName + "|" + Config.type + "|" + Config.baseUrl
+ "|" + Config.model + "|" + Config.apiKey.hashCode();
}

/** Test the edit target's connection. The state lives on the row itself
 *  (测试中… → ✓/✗ result, kept until the target changes) because a toast
 *  alone fades long before a slow provider times out; the toasts are the
 *  secondary signal and hold until the result replaces them. Parameters
 *  are snapshotted so moving focus mid-test cannot test the wrong
 *  provider, and it runs on its own thread, not the shared io queue. */
void startTestConnection() {
if (testRunning) { toast("还在测试，等结果出来"); return; }
testStateKey = testEditKey();
if (Config.baseUrl.trim().isEmpty()) {
testStateText = "✗ 先填 Base URL";
renderSettings();
return;
}
final String providerName = Config.displayName(Config.providerName), baseUrl = Config.baseUrl.trim();
final String model = Config.model, apiKey = Config.apiKey;
final boolean ollama = Config.isOllama();
testRunning = true;
testStateText = "测试中…";
renderSettings();
toast("正在测试 " + providerName + "…", 25000);
final long t0 = System.currentTimeMillis();
new Thread(() -> {
String result = OllamaClient.testConnection(baseUrl, apiKey, ollama, providerName, model);
long secs10 = (System.currentTimeMillis() - t0 + 50) / 100;
String full = result + " · 用时 " + (secs10 / 10) + "." + (secs10 % 10) + " 秒";
ui.post(() -> {
testRunning = false;
testStateText = full;
if (settingsOpen) renderSettings();
toast(full, 7000);
});
}, "test-connection").start();
}

void editSettingField(final int row) {
final android.widget.EditText input = new android.widget.EditText(this);
input.setSingleLine(true);
input.setTextSize(20);
if (row == ROW_EDIT_URL) input.setText(Config.baseUrl);
else if (row == ROW_EDIT_MODEL) input.setText(Config.model);
else if (row == 21) input.setText(nasHost);
else if (row == 22) input.setText(nasPath);
else if (row == 23) input.setText(nasUser);
else if (row == 24) {
input.setText(nasPass);
input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
} else if (row == ROW_EDIT_KEY) {
input.setText(Config.apiKey);
input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
}
input.setSelection(input.getText().length());
input.setHint(row == ROW_EDIT_URL ? "https://api.example.com/v1"
: row == ROW_EDIT_MODEL ? "填服务商给的模型名"
: row == ROW_EDIT_KEY ? "粘贴 API Key"
: row == 21 ? "192.168.6.3:5005"
: row == 22 ? "/books"
: row == 23 ? "NAS 用户名" : "NAS 密码");
new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
.setTitle(settingLabel(row))
.setView(input)
.setPositiveButton("确定", (d, w) -> {
String v = input.getText().toString().trim();
if (row == ROW_EDIT_URL) Config.baseUrl = v;
else if (row == ROW_EDIT_MODEL) Config.model = v;
else if (row == ROW_EDIT_KEY) Config.apiKey = v;
else if (row == 21) nasHost = v;
else if (row == 22) nasPath = v;
else if (row == 23) nasUser = v;
else if (row == 24) nasPass = v;
Config.save(prefs);
saveNasPrefs();
if (inReader) refreshAiWindow(false);
renderSettings();
})
.setNegativeButton("取消", null)
.show();
}

/** Rows where holding ←/→ is a numeric adjustment (font size, split, …)
 *  rather than a toggle or a cycle through options/models. */
boolean isAdjustRow() {
return settingsFocus == 14 || settingsFocus == 27 || settingsFocus == 17
|| settingsFocus == 18 || settingsFocus == ROW_EDIT_PRIORITY;
}

boolean handleSettingsKey(int code, int repeat) {
if (repeat > 0) {
// Held-key repeats fire many times a second. Toggles and cycles must
// act once per press: holding OK used to flap a model on/off (each
// flap reshuffled the pool list), holding ←/→ spun through models.
// Navigation/adjustment repeats are throttled so a backlog of queued
// repeats cannot keep scrolling after the key is released.
boolean nav = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
boolean adjust = (code == KeyEvent.KEYCODE_DPAD_LEFT
|| code == KeyEvent.KEYCODE_DPAD_RIGHT) && isAdjustRow();
if (!nav && !adjust) return true;
long now = System.currentTimeMillis();
if (now - lastSettingsRepeatAt < 110) return true;
lastSettingsRepeatAt = now;
}
switch (code) {
case KeyEvent.KEYCODE_DPAD_DOWN:
moveSettingsFocus(1); return true;
case KeyEvent.KEYCODE_DPAD_UP:
moveSettingsFocus(-1); return true;
case KeyEvent.KEYCODE_DPAD_LEFT:
case KeyEvent.KEYCODE_DPAD_RIGHT: {
int d = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
if (settingsInStats) {
// stats page: left/right do nothing
} else if (settingsFocus == 28) {
if (d > 0) enterStatsSettings();
} else if (settingsFocus == ROW_POOL_ENTRY) {
if (d > 0) enterPoolSettings();
} else if (settingsFocus == ROW_READING_ENTRY) {
if (d > 0) enterSubPage(1);
} else if (settingsFocus == ROW_NAS_ENTRY) {
if (d > 0) enterSubPage(2);
} else if (settingsFocus >= 0 && settingsFocus < Config.PRESETS.length) {
togglePresetEnabled(settingsFocus);
} else if (settingsFocus == ROW_EDIT_ENABLED) {
togglePresetEnabled(Config.presetIndex());
} else if (settingsFocus == ROW_EDIT_TYPE) {
Config.type = Config.isOllama() ? Config.TYPE_OPENAI : Config.TYPE_OLLAMA;
Config.save(prefs);
renderSettings();
} else if (settingsFocus == ROW_EDIT_PRIORITY) {
int[] levels = {Config.PRIORITY_HIGH, Config.PRIORITY_NORMAL,
Config.PRIORITY_LOW, Config.PRIORITY_ONLY_PREFETCH};
int li = 1;
for (int i = 0; i < levels.length; i++) if (levels[i] == Config.priority) li = i;
Config.priority = levels[(li + d + levels.length) % levels.length];
Config.save(prefs);
if (inReader) refreshAiWindow(false);
renderSettings();
} else if (settingsFocus == 13) {
aiPanelOn = !aiPanelOn;
saveReadingPrefs();
if (!aiPanelOn) { focusRight = false; if (aiFullscreen) { aiFullscreen = false; if (leftPane != null) leftPane.setVisibility(View.VISIBLE); if (dividerView != null) dividerView.setVisibility(View.VISIBLE); if (rightPane != null) rightPane.setPadding(dp(28), dp(10), 0, 0); } }
if (rightPane != null) rightPane.setVisibility(aiPanelOn ? View.VISIBLE : View.GONE);
renderFocus();
if (!aiPanelOn) cancelAllAi();
renderSettings();
} else if (settingsFocus == 14) {
// Original-text size only; the AI pane keeps its own size.
fontSize = Math.max(15, Math.min(34, fontSize + d * 2));
saveReadingPrefs();
paraText.setTextSize(fontSize + (readerFullscreen ? 3 : 0));
renderSettings();
} else if (settingsFocus == 27) {
aiFontSize = Math.max(12, Math.min(28, aiFontSize + d));
saveReadingPrefs();
rightText.setTextSize(aiFontSize + (aiFullscreen ? 3 : 0));
renderSettings();
} else if (settingsFocus == 15) {
String[] fonts = {"serif", "sans", "system"};
int fidx = 0;
for (int i = 0; i < fonts.length; i++) if (fonts[i].equals(fontFamily)) fidx = i;
fontFamily = fonts[(fidx + d + fonts.length) % fonts.length];
saveReadingPrefs();
paraText.setTypeface(readingTypeface());
if (inReader && art != null) renderPara(false); else renderShelf();
renderSettings();
} else if (settingsFocus == 16) {
lightTheme = !lightTheme;
saveReadingPrefs();
applyTheme();
rebuildUi();
} else if (settingsFocus == 17) {
lineSpacing = Math.max(1.25f, Math.min(2.0f, lineSpacing + d * 0.15f));
saveReadingPrefs();
paraText.setLineSpacing(0, lineSpacing);
rightText.setLineSpacing(0, lineSpacing);
renderSettings();
} else if (settingsFocus == 18) {
splitLeft = Math.max(46, Math.min(74, splitLeft + d * 2));
saveReadingPrefs();
if (leftPane != null && rightPane != null) {
((LinearLayout.LayoutParams) leftPane.getLayoutParams()).weight = splitLeft;
((LinearLayout.LayoutParams) rightPane.getLayoutParams()).weight = 100 - splitLeft;
leftPane.requestLayout();
rightPane.requestLayout();
}
renderSettings();
} else if (settingsFocus == 20) {
// In the reader this sets a per-book override (remembered for this
// book); on the shelf it sets the global mode. Auto clears the override.
String[] modes = {"auto", "en", "fr", "es", "de", "it", "ja", "zh"};
String cur = langMode;
if (inReader && art != null) {
String ov = prefs.getString(art.id + ":lang_override", "");
if (!ov.isEmpty()) cur = ov;
}
int idx = 0;
for (int i = 0; i < modes.length; i++) if (modes[i].equals(cur)) idx = i;
String next = modes[(idx + d + modes.length) % modes.length];
if (inReader && art != null) {
if ("auto".equals(next)) prefs.edit().remove(art.id + ":lang_override").apply();
else prefs.edit().putString(art.id + ":lang_override", next).apply();
cancelAllAi();
} else {
langMode = next;
saveReadingPrefs();
}
renderSettings();
} else if (settingsFocus == 19) {
int[] depths = {0, 2, 4, 6, 8};
int idx = 0;
for (int i = 0; i < depths.length; i++) if (depths[i] == prefetchDepth) idx = i;
prefetchDepth = depths[(idx + d + depths.length) % depths.length];
saveReadingPrefs();
if (prefetchDepth == 0) {
cancelPrefetchJobs();
} else if (inReader) {
refreshAiWindow(false);
}
renderSettings();
}
return true;
}
case KeyEvent.KEYCODE_DPAD_CENTER:
case KeyEvent.KEYCODE_ENTER:
if (settingsInStats) {
settingsStats = cache.generationStats();
renderSettings();
} else if (settingsFocus == 28) {
enterStatsSettings();
} else if (settingsFocus == ROW_POOL_ENTRY) {
enterPoolSettings();
} else if (settingsFocus == ROW_READING_ENTRY) {
enterSubPage(1);
} else if (settingsFocus == ROW_NAS_ENTRY) {
enterSubPage(2);
} else if (settingsFocus >= 0 && settingsFocus < Config.PRESETS.length) {
openPoolDetail(settingsFocus);
} else if (settingsFocus == ROW_EDIT_ENABLED) {
togglePresetEnabled(Config.presetIndex());
} else if (settingsFocus == ROW_EDIT_TYPE
|| settingsFocus == ROW_EDIT_PRIORITY
|| (settingsFocus >= 13 && settingsFocus <= 20) || settingsFocus == 27) {
handleSettingsKey(KeyEvent.KEYCODE_DPAD_RIGHT, 0);
} else if ((settingsFocus >= ROW_EDIT_URL && settingsFocus <= ROW_EDIT_KEY)
|| (settingsFocus >= 21 && settingsFocus <= 24)) {
editSettingField(settingsFocus);
} else if (settingsFocus == ROW_EDIT_TEST) {
startTestConnection();
} else if (settingsFocus == 25) {
saveNasPrefs();
scanNas(true);
}
return true;
case KeyEvent.KEYCODE_BACK:
case KeyEvent.KEYCODE_ESCAPE:
if (settingsInStats) exitStatsSettings();
else if (settingsInPoolDetail) exitPoolDetail();
else if (settingsInPool) exitPoolSettings();
else if (settingsSubPage != 0) exitSubPage();
else closeSettings(true);
return true;
case KeyEvent.KEYCODE_MENU:
closeSettings(true);
return true;
default:
return true;
}
}


// ---------- table of contents ----------
void buildChapters() {
tocNames.clear();
tocParas.clear();
String last = null;
for (int i = 0; i < art.paras.size(); i++) {
String s = art.paras.get(i).section;
if (s == null) s = "";
if (!s.equals(last)) {
if (!s.isEmpty()) { tocNames.add(s); tocParas.add(i); }
else if (i == 0) { tocNames.add("开头"); tocParas.add(0); }
last = s;
}
}
if (tocNames.isEmpty()) { tocNames.add(art.title); tocParas.add(0); }
}
void openToc() {
buildChapters();
tocFocus = 0;
for (int i = 0; i < tocParas.size(); i++) if (tocParas.get(i) <= para) tocFocus = i;
tocOpen = true;
tocWindowStart = -1;
tocView.setVisibility(View.VISIBLE);
renderToc();
}
void closeToc() {
tocOpen = false;
tocView.setVisibility(View.GONE);
}
void renderToc() {
int current = 0;
for (int i = 0; i < tocParas.size(); i++) if (tocParas.get(i) <= para) current = i;
final int WINDOW = 40;
boolean rebuild = tocWindowStart < 0
|| tocFocus < tocWindowStart || tocFocus >= tocWindowStart + WINDOW
|| tocRowViews.size() != Math.min(WINDOW, tocNames.size() - tocWindowStart);
if (rebuild) {
tocWindowStart = Math.max(0, Math.min(tocFocus - WINDOW / 3,
Math.max(0, tocNames.size() - WINDOW)));
tocRows.removeAllViews();
tocRowViews.clear();
tocRowNames.clear();
int end = Math.min(tocNames.size(), tocWindowStart + WINDOW);
for (int i = tocWindowStart; i < end; i++) {
LinearLayout row = new LinearLayout(this);
row.setGravity(Gravity.CENTER_VERTICAL);
row.setPadding(dp(18), dp(12), dp(18), dp(12));
LinearLayout.LayoutParams rlp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT, 0);
rlp.bottomMargin = dp(6);
row.setLayoutParams(rlp);
TextView name = tv(tocNames.get(i), 19, MUTED);
name.setSingleLine(true);
name.setEllipsize(android.text.TextUtils.TruncateAt.END);
row.addView(name, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
int pct = art.paras.isEmpty() ? 0 : tocParas.get(i) * 100 / art.paras.size();
row.addView(tv(pct + "%", 15, MUTED));
tocRows.addView(row);
tocRowViews.add(row);
tocRowNames.add(name);
}
}
// style update in place; no view creation on ordinary up/down
for (int j = 0; j < tocRowViews.size(); j++) {
int i = tocWindowStart + j;
tocRowViews.get(j).setBackground(bg(i == tocFocus ? PANEL2 : PANEL, dp(12),
i == tocFocus ? ACCENT : 0));
tocRowNames.get(j).setText((i == current ? "\u25cf " : "") + tocNames.get(i));
tocRowNames.get(j).setTextColor(i == current ? ACCENT : i == tocFocus ? TEXT : MUTED);
}
int focusRow = tocFocus - tocWindowStart;
tocScroll.post(() -> {
if (focusRow >= 0 && focusRow < tocRows.getChildCount()) {
View row = tocRows.getChildAt(focusRow);
int top = row.getTop();
int bottom = row.getBottom();
int viewTop = tocScroll.getScrollY();
int viewBottom = viewTop + tocScroll.getHeight();
if (top < viewTop) tocScroll.scrollTo(0, Math.max(0, top - dp(8)));
else if (bottom > viewBottom) tocScroll.scrollTo(0, bottom - tocScroll.getHeight() + dp(8));
}
});
}
boolean handleTocKey(int code, int repeat) {
int step = repeat >= 24 ? 20 : repeat >= 12 ? 5 : 1;
switch (code) {
case KeyEvent.KEYCODE_DPAD_DOWN:
tocFocus = Math.min(tocNames.size() - 1, tocFocus + step); renderToc(); return true;
case KeyEvent.KEYCODE_DPAD_UP:
tocFocus = Math.max(0, tocFocus - step); renderToc(); return true;
case KeyEvent.KEYCODE_DPAD_CENTER:
case KeyEvent.KEYCODE_ENTER:
para = tocParas.get(tocFocus);
sent = 0;
closeToc();
renderPara(true);
return true;
case KeyEvent.KEYCODE_DPAD_LEFT:
case KeyEvent.KEYCODE_BACK:
case KeyEvent.KEYCODE_ESCAPE:
closeToc();
return true;
default:
return true;
}
}

// ---------- remote ----------
void moveSent(int d) { moveSentSteps(d, 1); }
void moveSentSteps(int d, int steps) {
boolean moved = false;
for (int n = 0; n < steps; n++) {
Para p = art.paras.get(para);
if (d > 0) {
if (sent < p.sentences.size() - 1) sent++;
else if (para < art.paras.size() - 1) { para++; sent = 0;}
else break;
} else {
if (sent > 0) sent--;
else if (para > 0) { para--; sent = art.paras.get(para).sentences.size() - 1;}
else break;
}
moved = true;
}
if (!moved) { toast(d > 0 ? "这一篇读完了" : "已经是第一句了"); return; }
renderPara(true);
}

@Override public boolean dispatchKeyEvent(KeyEvent e) {
int code = e.getKeyCode();
if (e.getAction() == KeyEvent.ACTION_DOWN) pokeFooter();
if (settingsOpen && e.getAction() == KeyEvent.ACTION_DOWN) {
return handleSettingsKey(code, e.getRepeatCount());
}
if (settingsOpen && e.getAction() == KeyEvent.ACTION_UP) {
// swallow key-up too, otherwise left/right leak into the reader (e.g. opening TOC)
return true;
}
if (tocOpen && e.getAction() == KeyEvent.ACTION_DOWN) {
return handleTocKey(code, e.getRepeatCount());
}
if (tocOpen && e.getAction() == KeyEvent.ACTION_UP) {
return true;
}
if (e.getAction() == KeyEvent.ACTION_DOWN
&& (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS)) {
openSettings();
return true;
}
if (e.getAction() == KeyEvent.ACTION_DOWN) {
if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
if (e.getRepeatCount() == 0) {
okDownAt = System.currentTimeMillis();
okDownInReader = inReader;
okLongPressed = (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0;
} else if (e.getRepeatCount() >= 2) {
okLongPressed = true;
}
}
if (!inReader) {
if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
focusIdx = Math.min(articles.size() - 1, focusIdx + shelfCols); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_UP) {
focusIdx = Math.max(0, focusIdx - shelfCols); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
focusIdx = Math.min(articles.size() - 1, focusIdx + 1); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
focusIdx = Math.max(0, focusIdx - 1); renderShelf(); return true;
}
if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
return true; // handled on key-up: short = open, long = delete
}
return super.dispatchKeyEvent(e);
}
switch (code) {
case KeyEvent.KEYCODE_CHANNEL_DOWN:
case KeyEvent.KEYCODE_PAGE_DOWN:
rightManuallyScrolled = true;
rightScroll.smoothScrollBy(0, rightScroll.getHeight() * 3 / 4);
return true;
case KeyEvent.KEYCODE_CHANNEL_UP:
case KeyEvent.KEYCODE_PAGE_UP:
rightManuallyScrolled = true;
rightScroll.smoothScrollBy(0, -rightScroll.getHeight() * 3 / 4);
return true;
case KeyEvent.KEYCODE_DPAD_DOWN: if (aiPanelOn && (aiFullscreen || focusRight)) { rightManuallyScrolled = true; rightScroll.smoothScrollBy(0, rightScroll.getHeight() / 2); } else moveSentSteps(1, e.getRepeatCount() < 8 ? 1 : e.getRepeatCount() < 18 ? 2 : 4); return true;
case KeyEvent.KEYCODE_DPAD_UP: if (aiPanelOn && (aiFullscreen || focusRight)) { rightManuallyScrolled = true; rightScroll.smoothScrollBy(0, -rightScroll.getHeight() / 2); } else moveSentSteps(-1, e.getRepeatCount() < 8 ? 1 : e.getRepeatCount() < 18 ? 2 : 4); return true;
case KeyEvent.KEYCODE_DPAD_RIGHT: if (e.getRepeatCount() == 0) lrDownAt = System.currentTimeMillis(); return true;
case KeyEvent.KEYCODE_DPAD_LEFT: if (e.getRepeatCount() == 0) lrDownAt = System.currentTimeMillis(); return true;
case KeyEvent.KEYCODE_DPAD_CENTER:
case KeyEvent.KEYCODE_ENTER:
if (e.getRepeatCount() == 0) okDownAt = System.currentTimeMillis();
return true;
case KeyEvent.KEYCODE_BACK:
case KeyEvent.KEYCODE_ESCAPE:
if (aiFullscreen) { toggleAiFullscreen(); return true; }
if (readerFullscreen) { toggleReaderFullscreen(); return true; }
// Back unwinds one layer at a time: AI-pane focus returns to the
// reading pane (same as ←) instead of leaving the book; only Back
// from the reading pane exits to the shelf.
if (focusRight) { focusRight = false; renderFocus(); return true; }
generation++; cancelAllAi(); renderShelf(); return true;
case KeyEvent.KEYCODE_M:
toggleMark(); return true;
}
} else if (e.getAction() == KeyEvent.ACTION_UP && !inReader
&& (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
if (!articles.isEmpty() && !okDownInReader) {
if (okLongPressed || (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0 || System.currentTimeMillis() - okDownAt > 600) confirmDeleteArticle();
else openArticle();
}
return true;
} else if (e.getAction() == KeyEvent.ACTION_UP && inReader
&& (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
if (aiFullscreen) {
int nt = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
if (tab != nt) { setAiTab(nt); }
} else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
if (readerFullscreen) { /* stay in reading fullscreen */ }
else if (!focusRight && aiPanelOn) {
focusRight = true; renderFocus();
if (!shownAiHint) {
shownAiHint = true;
toast("↑↓ 滚动 · → 换页签 · OK 全屏 · 返回回正文", 4500);
}
}
else if (focusRight) { setAiTab(1 - tab); }
} else {
if (focusRight) { focusRight = false; renderFocus(); }
else openToc();
}
return true;
} else if (e.getAction() == KeyEvent.ACTION_UP && inReader
&& (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
if (!okDownInReader) { okDownInReader = false; return true; }
okDownInReader = false;
if (okLongPressed || (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0 || System.currentTimeMillis() - okDownAt > 600) {
// long-press: text focus marks the sentence, AI focus regenerates it
if (focusRight || aiFullscreen) regenerateExplain();
else toggleMark();
} else if (aiFullscreen) toggleAiFullscreen();
else if (readerFullscreen) toggleReaderFullscreen();
else if (focusRight) toggleAiFullscreen();
else toggleReaderFullscreen();
return true;
}
return super.dispatchKeyEvent(e);
}

void pokeFooter() {
if (footerBar == null) return;
footerBar.animate().cancel();
footerBar.setAlpha(1f);
}

void setAiTab(int nt) {
tab = nt;
prefs.edit().putInt("read_ai_tab", tab).apply();
rightManuallyScrolled = false;
renderTabs();
if (rightScroll != null) rightScroll.scrollTo(0, 0);
}

void renderFocus() {
if (leftPane == null || rightPane == null || footerHints == null) return;
if (aiClock != null) aiClock.setVisibility(aiFullscreen ? View.VISIBLE : View.GONE);
leftPane.setBackground(null);
rightPane.setBackground(null);
float leftAlpha = focusRight && !aiFullscreen ? 0.85f : 1f;
float rightAlpha = !focusRight && aiPanelOn && !aiFullscreen ? 0.90f : 1f;
if (Math.abs(leftPane.getAlpha() - leftAlpha) > 0.01f) leftPane.animate().alpha(leftAlpha).setDuration(150).start();
if (Math.abs(rightPane.getAlpha() - rightAlpha) > 0.01f) rightPane.animate().alpha(rightAlpha).setDuration(150).start();
boolean leftFocused = !focusRight && !aiFullscreen;
boolean rightFocused = (focusRight || aiFullscreen) && aiPanelOn && !readerFullscreen;
if (leftFocusBar != null) leftFocusBar.setBackgroundColor(leftFocused ? ACCENT : LINE);
if (rightFocusBar != null) rightFocusBar.setBackgroundColor(rightFocused ? ACCENT : LINE);
renderTabs();
updateClock();
pokeFooter();
}

void toggleAiFullscreen() {
if (!aiPanelOn) { toast("AI 拆解已隐藏，在设置里打开"); return; }
aiFullscreen = !aiFullscreen;
leftPane.setVisibility(aiFullscreen ? View.GONE : View.VISIBLE);
dividerView.setVisibility(aiFullscreen ? View.GONE : View.VISIBLE);
rightText.setTextSize(aiFontSize + (aiFullscreen ? 3 : 0));
if (aiFullscreen) {
int side = Math.max(dp(48), getResources().getDisplayMetrics().widthPixels * 14 / 100);
rightPane.setPadding(side, dp(10), side, 0);
} else {
rightPane.setPadding(dp(28), dp(10), 0, 0);
}
renderFocus();
}

void toggleReaderFullscreen() {
readerFullscreen = !readerFullscreen;
if (readerFullscreen) { generation++; cancelAllAi(); setLoading(false); }
rightPane.setVisibility(readerFullscreen ? View.GONE : (aiPanelOn ? View.VISIBLE : View.GONE));
dividerView.setVisibility(readerFullscreen ? View.GONE : View.VISIBLE);
if (readerFullscreen) {
int side = Math.max(dp(48), getResources().getDisplayMetrics().widthPixels * 14 / 100);
leftPane.setPadding(side, dp(10), side, 0);
} else {
leftPane.setPadding(0, dp(10), dp(28), 0);
}
renderPara(false);
renderFocus();
if (!readerFullscreen) scheduleExplain();
}

void toggleMark() {
boolean marked = cache.toggleMark(markKey(para, sent));
toast(marked ? "已标记难句" : "已取消标记");
renderPara(false);
}

void speak() {
if (tts == null) return;
String s = art.paras.get(para).sentences.get(sent);
tts.setSpeechRate(0.92f);
tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "sentence");
}

/** Skeleton lines while the AI generates. */
static class LoadingView extends View {
private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
private long startedAt = 0;
private boolean running = false;
String label = "正在拆解…";
LoadingView(android.content.Context ctx) { super(ctx); }
void start() { startedAt = System.currentTimeMillis(); running = true; invalidate(); }
void stop() { running = false; }
@Override protected void onDraw(android.graphics.Canvas canvas) {
super.onDraw(canvas);
if (!running) return;
float t = (System.currentTimeMillis() - startedAt) / 1000f;
float density = getResources().getDisplayMetrics().density;
paint.setColor(ACCENT);
paint.setTextSize(15 * density);
paint.setFakeBoldText(true);
int secs = (int) t;
canvas.drawText(secs >= 2 ? label + " " + secs + " 秒" : label, 0, 18 * density, paint);
float[] widths = {0.92f, 0.78f, 0.86f, 0.55f};
float y = 34 * density;
for (int i = 0; i < widths.length; i++) {
float pulse = 0.45f + 0.35f * (float) Math.sin((t * 2.2f - i * 0.55f) * Math.PI);
paint.setColor(PANEL2);
paint.setAlpha(Math.round(120 + 110 * Math.max(0f, pulse)));
float h = 11 * density;
canvas.drawRoundRect(0, y, getWidth() * widths[i], y + h, h / 2, h / 2, paint);
y += 19 * density;
}
paint.setAlpha(255);
postInvalidateDelayed(50);
}
}
}
