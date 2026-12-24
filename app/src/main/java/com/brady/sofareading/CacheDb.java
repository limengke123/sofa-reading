package com.brady.sofareading;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.HashMap;
import java.util.Map;

/** Local cache of generated sentence explanations, keyed by article/para/sentence/model. */
public class CacheDb extends SQLiteOpenHelper {
    public CacheDb(Context ctx) { super(ctx, "sofa.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE explanations (k TEXT PRIMARY KEY, body TEXT, ts INTEGER)");
        db.execSQL("CREATE TABLE marks (k TEXT PRIMARY KEY, ts INTEGER)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {}

    public synchronized String get(String key) {
        try (Cursor c = getReadableDatabase().query("explanations", new String[]{"body"},
                "k=?", new String[]{key}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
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
        ContentValues v = new ContentValues();
        v.put("k", key); v.put("body", body); v.put("ts", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("explanations", null, v, SQLiteDatabase.CONFLICT_REPLACE);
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
