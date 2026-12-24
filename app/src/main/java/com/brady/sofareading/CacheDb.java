package com.brady.sofareading;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local cache of generated sentence explanations. The cache itself stays
 *  model-agnostic (any model's result is reused), but each entry records
 *  which provider/model generated it and how long it took, and every
 *  generation attempt is logged for the pool statistics page. */
public class CacheDb extends SQLiteOpenHelper {
    public CacheDb(Context ctx) { super(ctx, "sofa.db", null, 2); }

    public static class Entry {
        public final String body, provider, model;
        public final long durMs, ts;
        Entry(String body, String provider, String model, long durMs, long ts) {
            this.body = body;
            this.provider = provider == null ? "" : provider;
            this.model = model == null ? "" : model;
            this.durMs = durMs;
            this.ts = ts;
        }
    }

    public static class Stat {
        public String provider = "", model = "";
        public int okCount, failCount;
        public long avgDurMs, totalChars, lastTs;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE explanations (k TEXT PRIMARY KEY, body TEXT, ts INTEGER,"
                + " provider TEXT, model TEXT, dur_ms INTEGER)");
        db.execSQL("CREATE TABLE marks (k TEXT PRIMARY KEY, ts INTEGER)");
        createEvents(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        if (o < 2) {
            // Provenance columns; pre-v2 entries keep NULL = source unknown.
            for (String col : new String[]{"provider TEXT", "model TEXT", "dur_ms INTEGER"}) {
                try { db.execSQL("ALTER TABLE explanations ADD COLUMN " + col); }
                catch (Exception ignored) {}
            }
            createEvents(db);
        }
    }
    private void createEvents(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS gen_events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, provider TEXT,"
                + " model TEXT, ok INTEGER, dur_ms INTEGER, chars INTEGER,"
                + " art_id TEXT, lang TEXT, is_current INTEGER)");
    }

    public synchronized String get(String key) {
        Entry e = getEntry(key);
        return e == null ? null : e.body;
    }
    public synchronized Entry getEntry(String key) {
        try (Cursor c = getReadableDatabase().query("explanations",
                new String[]{"body", "provider", "model", "dur_ms", "ts"},
                "k=?", new String[]{key}, null, null, null)) {
            if (!c.moveToFirst()) return null;
            return new Entry(c.getString(0), c.getString(1), c.getString(2),
                    c.isNull(3) ? 0 : c.getLong(3), c.isNull(4) ? 0 : c.getLong(4));
        }
    }
    /** Find an entry for the same article whose key ends with suffix
     *  ("|v7-en|<len>-<hash>"). Lets cached explanations survive paragraph
     *  index shifts (e.g. headings becoming reading units). */
    public synchronized Entry getByArtAndSuffix(String artId, String suffix) {
        String prefix = artId + "|";
        try (Cursor cur = getReadableDatabase().query("explanations",
                new String[]{"body", "provider", "model", "dur_ms", "ts"},
                "substr(k,1,?)=? AND substr(k,-?)=?",
                new String[]{String.valueOf(prefix.length()), prefix,
                        String.valueOf(suffix.length()), suffix},
                null, null, "ts DESC", "1")) {
            if (!cur.moveToFirst()) return null;
            return new Entry(cur.getString(0), cur.getString(1), cur.getString(2),
                    cur.isNull(3) ? 0 : cur.getLong(3),
                    cur.isNull(4) ? 0 : cur.getLong(4));
        } catch (Exception e) { return null; }
    }
    /** Legacy entries were keyed per model; find the newest for a sentence prefix. */
    public synchronized String getByPrefix(String prefix) {
        try (Cursor cur = getReadableDatabase().query("explanations", new String[]{"body"},
                "substr(k,1,?)=? AND k LIKE '%|v4'",
                new String[]{String.valueOf(prefix.length()), prefix},
                null, null, "ts DESC", "1")) {
            return cur.moveToFirst() ? cur.getString(0) : null;
        }
    }
    public synchronized void put(String key, String body) {
        put(key, body, "", "", 0);
    }
    public synchronized void put(String key, String body,
                                 String provider, String model, long durMs) {
        ContentValues v = new ContentValues();
        v.put("k", key); v.put("body", body); v.put("ts", System.currentTimeMillis());
        v.put("provider", provider == null ? "" : provider);
        v.put("model", model == null ? "" : model);
        v.put("dur_ms", durMs);
        getWritableDatabase().insertWithOnConflict("explanations", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Log one generation attempt (success or failure, never cancellations). */
    public synchronized void recordEvent(String provider, String model, boolean ok,
                                         long durMs, int chars, String artId,
                                         String lang, boolean isCurrent) {
        ContentValues v = new ContentValues();
        v.put("ts", System.currentTimeMillis());
        v.put("provider", provider == null ? "" : provider);
        v.put("model", model == null ? "" : model);
        v.put("ok", ok ? 1 : 0);
        v.put("dur_ms", durMs);
        v.put("chars", chars);
        v.put("art_id", artId == null ? "" : artId);
        v.put("lang", lang == null ? "" : lang);
        v.put("is_current", isCurrent ? 1 : 0);
        getWritableDatabase().insert("gen_events", null, v);
    }

    /** Per provider+model generation stats, most successful first. */
    public synchronized List<Stat> generationStats() {
        List<Stat> out = new ArrayList<>();
        String sql = "SELECT provider, model,"
                + " SUM(ok), SUM(1-ok),"
                + " AVG(CASE WHEN ok=1 THEN dur_ms END),"
                + " SUM(CASE WHEN ok=1 THEN chars ELSE 0 END), MAX(ts)"
                + " FROM gen_events GROUP BY provider, model"
                + " ORDER BY SUM(ok) DESC, COUNT(*) DESC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, null)) {
            while (c.moveToNext()) {
                Stat st = new Stat();
                st.provider = c.isNull(0) ? "" : c.getString(0);
                st.model = c.isNull(1) ? "" : c.getString(1);
                st.okCount = c.isNull(2) ? 0 : c.getInt(2);
                st.failCount = c.isNull(3) ? 0 : c.getInt(3);
                st.avgDurMs = c.isNull(4) ? 0 : Math.round(c.getDouble(4));
                st.totalChars = c.isNull(5) ? 0 : c.getLong(5);
                st.lastTs = c.isNull(6) ? 0 : c.getLong(6);
                out.add(st);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized int generationOkTotal() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM gen_events WHERE ok=1", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Exception e) { return 0; }
    }

    public synchronized int generationOkForArt(String artId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM gen_events WHERE ok=1 AND art_id=?",
                new String[]{artId == null ? "" : artId})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Exception e) { return 0; }
    }
    public synchronized boolean toggleMark(String key) {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.query("marks", new String[]{"k"}, "k=?", new String[]{key}, null, null, null)) {
            if (c.moveToFirst()) { db.delete("marks", "k=?", new String[]{key}); return false; }
        }
        ContentValues v = new ContentValues();
        v.put("k", key); v.put("ts", System.currentTimeMillis());
        db.insert("marks", null, v);
        return true;
    }
    public synchronized int countMarks(String prefix) {
        try (Cursor c = getReadableDatabase().query("marks", new String[]{"COUNT(*)"},
                "k LIKE ?", new String[]{prefix + "%"}, null, null, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }
    /** Mark counts for every article in one query (shelf rendering). */
    public synchronized Map<String, Integer> countAllMarks() {
        Map<String, Integer> counts = new HashMap<>();
        try (Cursor c = getReadableDatabase().query("marks", new String[]{"k"},
                null, null, null, null, null)) {
            while (c.moveToNext()) {
                String k = c.getString(0);
                int bar = k == null ? -1 : k.indexOf('|');
                if (bar <= 0) continue;
                String id = k.substring(0, bar);
                Integer n = counts.get(id);
                counts.put(id, n == null ? 1 : n + 1);
            }
        }
        return counts;
    }
    public synchronized boolean isMarked(String key) {
        try (Cursor c = getReadableDatabase().query("marks", new String[]{"k"},
                "k=?", new String[]{key}, null, null, null)) {
            return c.moveToFirst();
        }
    }
}
