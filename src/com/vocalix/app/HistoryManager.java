package com.vocalix.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class HistoryManager {
    private static final String PREFS_NAME = "vocalix_history_prefs";
    private static final String KEY_HISTORY_ENABLED = "history_enabled";
    private static final String KEY_HISTORY_ITEMS = "history_items_json";

    public static class HistoryEntry {
        public String id;
        public long timestamp;
        public String dateFormatted;
        public String text;
        public String summary;
        /** Saved recording for playback, or null. */
        public String audioPath;

        public HistoryEntry(String id, long timestamp, String dateFormatted, String text, String summary) {
            this.id = id;
            this.timestamp = timestamp;
            this.dateFormatted = dateFormatted;
            this.text = text;
            this.summary = summary;
        }

        public JSONObject toJson() {
            try {
                JSONObject obj = new JSONObject();
                obj.put("id", id);
                obj.put("timestamp", timestamp);
                obj.put("dateFormatted", dateFormatted);
                obj.put("text", text);
                obj.put("summary", summary != null ? summary : "");
                if (audioPath != null) obj.put("audio", audioPath);
                return obj;
            } catch (Exception e) {
                return null;
            }
        }

        public static HistoryEntry fromJson(JSONObject obj) {
            if (obj == null) return null;
            HistoryEntry e = new HistoryEntry(
                    obj.optString("id", String.valueOf(System.currentTimeMillis())),
                    obj.optLong("timestamp", System.currentTimeMillis()),
                    obj.optString("dateFormatted", ""),
                    obj.optString("text", ""),
                    obj.optString("summary", "")
            );
            String a = obj.optString("audio", "");
            e.audioPath = a.isEmpty() ? null : a;
            return e;
        }
        public String getFormattedDate12h() {
            if (timestamp > 0) {
                return new SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.getDefault()).format(new Date(timestamp));
            }
            return dateFormatted != null ? dateFormatted : "";
        }
    }

    public static boolean isHistoryEnabled(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_HISTORY_ENABLED, true);
    }

    public static void setHistoryEnabled(Context context, boolean enabled) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putBoolean(KEY_HISTORY_ENABLED, enabled).apply();
    }

    public static void saveTranscript(Context context, String text, String summary) {
        saveTranscript(context, text, summary, null);
    }

    /**
     * Saves a transcript; when {@code audio} is given, the recording is copied into the app's private storage
     * so it can be played back from history. Returns the saved copy, or null.
     */
    public static File saveTranscript(Context context, String text, String summary, File audio) {
        if (!isHistoryEnabled(context) || text == null || text.trim().isEmpty()) {
            return null;
        }

        List<HistoryEntry> entries = getHistoryEntries(context);
        long now = System.currentTimeMillis();
        String dateStr = new SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.getDefault()).format(new Date(now));
        String id = "entry_" + now;

        HistoryEntry newEntry = new HistoryEntry(id, now, dateStr, text.trim(), summary != null ? summary.trim() : "");
        File saved = null;
        if (audio != null && audio.exists() && audio.length() > 0) {
            try {
                File dir = new File(context.getFilesDir(), "recordings");
                if (!dir.exists()) dir.mkdirs();
                String mime = VocalixAiClient.sniffAudioMime(audio);
                String ext = mime == null ? "audio" : mime.substring(mime.indexOf('/') + 1);
                saved = new File(dir, id + "." + ext);
                copyFile(audio, saved);
                newEntry.audioPath = saved.getAbsolutePath();
            } catch (Exception e) {
                saved = null;
            }
        }
        entries.add(0, newEntry); // Most recent first

        // Limit to 100 entries to save space
        if (entries.size() > 100) {
            for (HistoryEntry old : entries.subList(100, entries.size())) deleteAudio(old);
            entries = new ArrayList<>(entries.subList(0, 100));
        }

        saveAllEntries(context, entries);
        return saved;
    }

    private static void copyFile(File from, File to) throws java.io.IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(from);
             java.io.OutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        }
    }

    private static void deleteAudio(HistoryEntry e) {
        if (e != null && e.audioPath != null) new File(e.audioPath).delete();
    }

    public static void updateSummary(Context context, String text, String summary) {
        if (!isHistoryEnabled(context) || text == null || text.trim().isEmpty()) {
            return;
        }
        List<HistoryEntry> entries = getHistoryEntries(context);
        if (!entries.isEmpty() && entries.get(0).text.equals(text.trim())) {
            entries.get(0).summary = summary != null ? summary.trim() : "";
            saveAllEntries(context, entries);
        }
    }

    public static List<HistoryEntry> getHistoryEntries(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String jsonStr = sp.getString(KEY_HISTORY_ITEMS, "[]");
        List<HistoryEntry> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(jsonStr);
            for (int i = 0; i < arr.length(); i++) {
                HistoryEntry entry = HistoryEntry.fromJson(arr.getJSONObject(i));
                if (entry != null) {
                    list.add(entry);
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void deleteEntry(Context context, String id) {
        List<HistoryEntry> entries = getHistoryEntries(context);
        List<HistoryEntry> updated = new ArrayList<>();
        for (HistoryEntry e : entries) {
            if (!e.id.equals(id)) {
                updated.add(e);
            } else {
                deleteAudio(e);
            }
        }
        saveAllEntries(context, updated);
    }

    public static void clearAll(Context context) {
        for (HistoryEntry e : getHistoryEntries(context)) deleteAudio(e);
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_HISTORY_ITEMS, "[]").apply();
    }

    public static void clearAllHistory(Context context) {
        clearAll(context);
    }

    public static void saveAllEntriesDirect(Context context, List<HistoryEntry> list) {
        saveAllEntries(context, list);
    }

    private static void saveAllEntries(Context context, List<HistoryEntry> list) {
        JSONArray arr = new JSONArray();
        for (HistoryEntry e : list) {
            JSONObject obj = e.toJson();
            if (obj != null) {
                arr.put(obj);
            }
        }
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_HISTORY_ITEMS, arr.toString()).apply();
    }
}

