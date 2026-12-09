package com.vocalix.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Vocalix AI client: audio transcription and summarization through
 * Google Gemini, OpenAI, Groq (transcription + summary) and Anthropic Claude (summary only).
 *
 * Model lists are never hard-coded: they are read from each provider's models endpoint,
 * filtered to the models that can actually do the job, cached per API key and refreshed
 * automatically when stale.
 */
public class VocalixAiClient {
    private static final String TAG = "VocalixAiClient";

    public static final String PROVIDER_GEMINI = "gemini";
    public static final String PROVIDER_OPENAI = "openai";
    public static final String PROVIDER_CLAUDE = "claude";
    public static final String PROVIDER_GROQ = "groq";

    public static final String MODEL_AUTO = "auto";

    private static final String GEMINI_BASE = "https://generativelanguage.googleapis.com";
    private static final String OPENAI_BASE = "https://api.openai.com/v1";
    private static final String GROQ_BASE = "https://api.groq.com/openai/v1";
    private static final String CLAUDE_BASE = "https://api.anthropic.com/v1";

    /** Model lists older than this are refreshed automatically. */
    private static final long MODEL_CACHE_TTL_MS = 6L * 60 * 60 * 1000;
    /** Inline requests are capped at 20 MB (base64 grows data by 4/3), so larger audio goes through the Files API. */
    private static final long GEMINI_INLINE_MAX_BYTES = 14L * 1024 * 1024;
    /** OpenAI and Groq (free tier) reject uploads above 25 MB. */
    private static final long OPENAI_UPLOAD_MAX_BYTES = 25L * 1024 * 1024;
    private static final int MAX_RETRIES = 2;
    private static final int MAX_AUTO_MODELS = 5;

    private static Context appContext;

    /** Output language for transcripts and summaries; null = the language actually spoken. */
    private static volatile String outputLanguage = null;
    /** Accurate mode: models think more and Flash is preferred over Flash-Lite. */
    private static volatile boolean accurateMode = true;

    /** Follow-along mode: the transcript carries [MM:SS] start times for each sentence. */
    private static volatile boolean timestampsMode = false;

    /** Set from the app settings before each transcription or summary. */
    public static void setPreferences(String outputLang, boolean accurate) {
        setPreferences(outputLang, accurate, timestampsMode);
    }

    public static void setPreferences(String outputLang, boolean accurate, boolean timestamps) {
        outputLanguage = (outputLang == null || outputLang.trim().isEmpty() || MODEL_AUTO.equalsIgnoreCase(outputLang.trim())) ? null : outputLang.trim();
        accurateMode = accurate;
        timestampsMode = timestamps;
    }

    /** Raw count of requests today and the learned daily limit (0 = unknown) for a model. */
    public static int[] getUsage(String provider, String apiKey, String model) {
        if (apiKey == null || apiKey.trim().isEmpty() || model == null) return new int[]{0, 0};
        JSONObject u = readUsage(provider, apiKey.trim());
        return new int[]{u.optJSONObject("used").optInt(model, 0), u.optJSONObject("limit").optInt(model, 0)};
    }

    /** {English name used in prompts, native name shown to the user}. */
    public static final String[][] OUTPUT_LANGUAGES = {
            {"Arabic", "العربية"}, {"English", "English"},
            {"Chinese (Simplified)", "中文 (简体)"}, {"Chinese (Traditional)", "中文 (繁體)"}, {"Cantonese", "粵語"},
            {"Japanese", "日本語"}, {"Korean", "한국어"},
            {"Hindi", "हिन्दी"}, {"Urdu", "اردو"}, {"Bengali", "বাংলা"}, {"Punjabi", "ਪੰਜਾਬੀ"},
            {"Tamil", "தமிழ்"}, {"Telugu", "తెలుగు"}, {"Marathi", "मराठी"}, {"Gujarati", "ગુજરાતી"},
            {"Kannada", "ಕನ್ನಡ"}, {"Malayalam", "മലയാളം"}, {"Nepali", "नेपाली"}, {"Sinhala", "සිංහල"},
            {"Spanish", "Español"}, {"Portuguese (Portugal)", "Português (Portugal)"}, {"Portuguese (Brazil)", "Português (Brasil)"},
            {"French", "Français"}, {"German", "Deutsch"}, {"Italian", "Italiano"}, {"Dutch", "Nederlands"},
            {"Russian", "Русский"}, {"Ukrainian", "Українська"}, {"Polish", "Polski"}, {"Czech", "Čeština"},
            {"Slovak", "Slovenčina"}, {"Hungarian", "Magyar"}, {"Romanian", "Română"}, {"Bulgarian", "Български"},
            {"Serbian", "Српски"}, {"Croatian", "Hrvatski"}, {"Greek", "Ελληνικά"},
            {"Swedish", "Svenska"}, {"Norwegian", "Norsk"}, {"Danish", "Dansk"}, {"Finnish", "Suomi"},
            {"Turkish", "Türkçe"}, {"Azerbaijani", "Azərbaycanca"}, {"Kazakh", "Қазақша"}, {"Uzbek", "Oʻzbekcha"},
            {"Persian", "فارسی"}, {"Pashto", "پښتو"}, {"Kurdish", "Kurdî"}, {"Hebrew", "עברית"},
            {"Indonesian", "Bahasa Indonesia"}, {"Malay", "Bahasa Melayu"}, {"Filipino (Tagalog)", "Filipino"},
            {"Thai", "ไทย"}, {"Vietnamese", "Tiếng Việt"}, {"Burmese", "မြန်မာ"}, {"Khmer", "ខ្មែរ"},
            {"Swahili", "Kiswahili"}, {"Amharic", "አማርኛ"}, {"Somali", "Soomaali"}, {"Hausa", "Hausa"},
            {"Yoruba", "Yorùbá"}, {"Afrikaans", "Afrikaans"}
    };

    public interface TranscribeCallback {
        void onPartialChunk(String partialText);
        void onSuccess(String fullText);
        void onError(String error);
        /** Optional: a short status line such as "preparing the recording" or "part 2 of 4 done". */
        default void onProgress(String status) { }
    }

    public interface SummarizeCallback {
        void onSuccess(String summary);
        void onError(String error);
    }

    public interface ModelListCallback {
        void onResult(boolean success, String message, List<String> models);
    }

    /** Call once (Application or first Activity) so model lists can be cached between runs. */
    public static void init(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    // ==========================================
    // Model discovery and cache
    // ==========================================

    private static SharedPreferences cachePrefs() {
        return appContext == null ? null : appContext.getSharedPreferences("vocalix_model_cache", Context.MODE_PRIVATE);
    }

    private static String keyHash(String apiKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(apiKey.trim().getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(apiKey.trim().hashCode());
        }
    }

    private static String cacheKey(String provider, String apiKey, String kind) {
        return provider.toLowerCase(Locale.US) + "_" + kind + "_" + keyHash(apiKey);
    }

    private static List<String> readCache(String provider, String apiKey, String kind, boolean requireFresh) {
        SharedPreferences p = cachePrefs();
        if (p == null || apiKey == null || apiKey.trim().isEmpty()) return null;
        String k = cacheKey(provider, apiKey, kind);
        String json = p.getString(k, null);
        if (json == null) return null;
        long ts = p.getLong(k + "_ts", 0);
        if (requireFresh && System.currentTimeMillis() - ts > MODEL_CACHE_TTL_MS) return null;
        try {
            JSONArray arr = new JSONArray(json);
            List<String> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeCache(String provider, String apiKey, String kind, List<String> models) {
        SharedPreferences p = cachePrefs();
        if (p == null || models == null || models.isEmpty()) return;
        String k = cacheKey(provider, apiKey, kind);
        p.edit().putString(k, new JSONArray(models).toString()).putLong(k + "_ts", System.currentTimeMillis()).apply();
    }

    /** Cached transcription-capable models for this provider and key (possibly stale), or an empty list. */
    public static List<String> getCachedModels(String provider, String apiKey) {
        List<String> l = readCache(provider, apiKey, "models", false);
        return l != null ? l : new ArrayList<String>();
    }

    /** True when the cached list is missing or older than the refresh interval. */
    public static boolean isModelCacheStale(String provider, String apiKey) {
        return readCache(provider, apiKey, "models", true) == null;
    }

    /**
     * Fetch the live model list from the provider, cache it and return it (on a background thread).
     * Fails, instead of silently falling back to an old list, when the key or network is not working.
     */
    public static void fetchAvailableModels(String provider, String apiKey, ModelListCallback callback) {
        checkModels(provider, apiKey, false, callback);
    }

    /**
     * Loads the live list, then health-checks each model with one tiny request so the list shows which
     * models really work on this key (locked, out of quota today or shut down are marked and skipped by Auto).
     * Statuses are cached: only models with no recent result are probed unless {@code forceProbe} is set.
     * The callback receives the models ordered working-first.
     */
    public static void checkModels(String provider, String apiKey, boolean forceProbe, ModelListCallback callback) {
        new Thread(() -> {
            if (apiKey == null || apiKey.trim().isEmpty()) {
                callback.onResult(false, "يرجى إدخال مفتاح API أولاً", Collections.<String>emptyList());
                return;
            }
            try {
                String key = apiKey.trim();
                List<String> models = loadModelsLive(provider, key);
                String name = providerDisplayName(provider);
                if (models.isEmpty()) {
                    callback.onResult(false, "المفتاح يعمل، لكن لا توجد في حساب " + name + " نماذج تدعم هذه المهمة.", models);
                    return;
                }
                if (PROVIDER_GEMINI.equalsIgnoreCase(provider)) probeGeminiModels(key, models, forceProbe);
                List<String> ordered = orderByHealth(provider, key, models);
                callback.onResult(true, "تم فحص مفتاح " + name + " بنجاح!\n" + healthSummary(provider, key, ordered), ordered);
            } catch (ApiException e) {
                callback.onResult(false, e.getMessage(), Collections.<String>emptyList());
            } catch (Exception e) {
                Log.e(TAG, "Error fetching models for " + provider, e);
                callback.onResult(false, networkMessage(e), Collections.<String>emptyList());
            }
        }).start();
    }

    /** Loads, filters, ranks and caches the models list. Throws ApiException with a readable message. */
    private static List<String> loadModelsLive(String provider, String apiKey) throws Exception {
        List<String> models;
        if (PROVIDER_OPENAI.equalsIgnoreCase(provider)) {
            List<String> all = listOpenAiStyleModels(OPENAI_BASE, apiKey, "OpenAI");
            models = filterOpenAiTranscribeModels(all);
            writeCache(provider, apiKey, "chat", rankOpenAiChatModels(all));
        } else if (PROVIDER_GROQ.equalsIgnoreCase(provider)) {
            List<String> all = listOpenAiStyleModels(GROQ_BASE, apiKey, "Groq");
            models = new ArrayList<>();
            for (String id : all) if (id.contains("whisper")) models.add(id);
            Collections.sort(models, (a, b) -> Integer.compare(groqWhisperRank(a), groqWhisperRank(b)));
            writeCache(provider, apiKey, "chat", rankGroqChatModels(all));
        } else if (PROVIDER_CLAUDE.equalsIgnoreCase(provider)) {
            models = listClaudeModels(apiKey);
        } else {
            models = listGeminiAudioModels(apiKey);
        }
        writeCache(provider, apiKey, "models", models);
        return models;
    }

    /** Cached list when fresh, otherwise a live refresh; falls back to a stale cache if the refresh fails. */
    private static List<String> modelsForUse(String provider, String apiKey) {
        List<String> fresh = readCache(provider, apiKey, "models", true);
        if (fresh != null && !fresh.isEmpty()) return fresh;
        try {
            return loadModelsLive(provider, apiKey);
        } catch (Exception e) {
            Log.w(TAG, "Model refresh failed: " + e.getMessage());
            List<String> stale = readCache(provider, apiKey, "models", false);
            return stale != null ? stale : new ArrayList<String>();
        }
    }

    // ==========================================
    // Model health (does the model really work on this key?)
    // ==========================================

    public static final String ST_OK = "ok";             // answered a real request
    public static final String ST_LOCKED = "locked";     // listed, but this key/tier has no quota for it (limit 0, permission)
    public static final String ST_EXHAUSTED = "exhausted"; // today's quota used up; back after the daily reset
    public static final String ST_BUSY = "busy";         // overloaded or per-minute limit; try again shortly
    public static final String ST_GONE = "gone";         // shut down or not available to this key
    public static final String ST_UNKNOWN = "unknown";   // answered with an unexpected error

    private static final long HOUR = 60L * 60 * 1000;

    private static synchronized JSONObject readHealth(String provider, String apiKey) {
        SharedPreferences p = cachePrefs();
        if (p == null) return new JSONObject();
        try {
            return new JSONObject(p.getString(cacheKey(provider, apiKey, "health"), "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Records what a model did; each status expires so the model is checked again later. */
    private static synchronized void setHealth(String provider, String apiKey, String model, String status) {
        SharedPreferences p = cachePrefs();
        if (p == null || model == null) return;
        long now = System.currentTimeMillis();
        long until;
        switch (status) {
            case ST_EXHAUSTED: until = nextPacificMidnight(); break; // Gemini quotas reset at midnight Pacific time
            case ST_BUSY: until = now + 10L * 60 * 1000; break;
            case ST_UNKNOWN: until = now + 6 * HOUR; break;
            default: until = now + 24 * HOUR; break;
        }
        try {
            JSONObject all = readHealth(provider, apiKey);
            all.put(model, new JSONObject().put("s", status).put("until", until));
            p.edit().putString(cacheKey(provider, apiKey, "health"), all.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static long nextPacificMidnight() {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/Los_Angeles"));
        c.add(java.util.Calendar.DAY_OF_YEAR, 1);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 5);
        c.set(java.util.Calendar.SECOND, 0);
        return c.getTimeInMillis();
    }

    /** Current known status of a model, or null when it has not been checked recently. */
    public static String getModelHealth(String provider, String apiKey, String model) {
        if (apiKey == null || apiKey.trim().isEmpty() || model == null) return null;
        JSONObject e = readHealth(provider, apiKey.trim()).optJSONObject(model);
        if (e == null || e.optLong("until", 0) < System.currentTimeMillis()) return null;
        return e.optString("s", null);
    }

    private static int healthRank(String status) {
        if (status == null) return 1;
        switch (status) {
            case ST_OK: return 0;
            case ST_UNKNOWN: return 1;
            case ST_BUSY: return 2;
            case ST_EXHAUSTED: return 3;
            case ST_LOCKED: return 4;
            default: return 5;
        }
    }

    /** Working models first, unchecked next, unusable ones last (kept only as a last resort). Stable within groups. */
    public static List<String> orderByHealth(String provider, String apiKey, List<String> models) {
        List<String> out = new ArrayList<>(models);
        if (apiKey == null || apiKey.trim().isEmpty()) return out;
        final Map<String, Integer> rank = new java.util.HashMap<>();
        for (String m : out) rank.put(m, healthRank(getModelHealth(provider, apiKey, m)));
        Collections.sort(out, (a, b) -> Integer.compare(rank.get(a), rank.get(b)));
        return out;
    }

    private static boolean isUsable(String status) {
        return status == null || ST_OK.equals(status) || ST_UNKNOWN.equals(status) || ST_BUSY.equals(status);
    }

    /** Short Arabic label for the model picker. */
    public static String healthLabel(String status) {
        if (status == null) return "❔ لم يُفحص بعد";
        switch (status) {
            case ST_OK: return "✅ يعمل";
            case ST_LOCKED: return "🔒 مقفل على مفتاحك (غير متاح في باقتك)";
            case ST_EXHAUSTED: return "⏳ انتهت حصة اليوم";
            case ST_BUSY: return "⚠️ مشغول مؤقتاً";
            case ST_GONE: return "❌ متوقف أو غير متاح";
            default: return "❔ استجابة غير متوقعة";
        }
    }

    private static String healthSummary(String provider, String apiKey, List<String> models) {
        int ok = 0, locked = 0, exhausted = 0, other = 0;
        for (String m : models) {
            String st = getModelHealth(provider, apiKey, m);
            if (ST_OK.equals(st)) ok++;
            else if (ST_LOCKED.equals(st) || ST_GONE.equals(st)) locked++;
            else if (ST_EXHAUSTED.equals(st)) exhausted++;
            else other++;
        }
        if (!PROVIDER_GEMINI.equalsIgnoreCase(provider)) return models.size() + " نموذج متاح لحسابك.";
        StringBuilder sb = new StringBuilder();
        sb.append(ok).append(" يعمل");
        if (exhausted > 0) sb.append("، ").append(exhausted).append(" انتهت حصته اليوم");
        if (locked > 0) sb.append("، ").append(locked).append(" مقفل أو متوقف");
        if (other > 0) sb.append("، ").append(other).append(" غير محسوم");
        return sb.toString();
    }

    // ==========================================
    // Daily usage per model
    // ==========================================
    // Gemini has no API that reports remaining quota, so requests are counted here per model per quota day
    // (quotas reset at midnight Pacific time), and the real daily limit is learned from Google's own 429 error
    // ("limit: N" on a PerDay quota). Groq returns its exact daily limit and remaining requests in headers.

    private static final Pattern DAILY_LIMIT = Pattern.compile("limit:\\s*(\\d+)");

    private static String quotaDay() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("America/Los_Angeles"));
        return f.format(new java.util.Date());
    }

    private static synchronized JSONObject readUsage(String provider, String apiKey) {
        SharedPreferences p = cachePrefs();
        JSONObject u = null;
        try {
            if (p != null) u = new JSONObject(p.getString(cacheKey(provider, apiKey, "usage"), "{}"));
        } catch (Exception ignored) {
        }
        if (u == null) u = new JSONObject();
        try {
            if (!quotaDay().equals(u.optString("day"))) {
                u = new JSONObject().put("day", quotaDay()).put("used", new JSONObject()).put("left", new JSONObject());
            }
            if (u.optJSONObject("used") == null) u.put("used", new JSONObject());
            if (u.optJSONObject("left") == null) u.put("left", new JSONObject());
            if (u.optJSONObject("limit") == null) u.put("limit", new JSONObject());
        } catch (Exception ignored) {
        }
        return u;
    }

    private static synchronized void writeUsage(String provider, String apiKey, JSONObject u) {
        SharedPreferences p = cachePrefs();
        if (p != null) p.edit().putString(cacheKey(provider, apiKey, "usage"), u.toString()).apply();
    }

    /** Counts one request that reached the model (it counts toward the daily quota). */
    private static synchronized void recordUse(String provider, String apiKey, String model) {
        if (model == null) return;
        try {
            JSONObject u = readUsage(provider, apiKey);
            JSONObject used = u.getJSONObject("used");
            used.put(model, used.optInt(model, 0) + 1);
            writeUsage(provider, apiKey, u);
        } catch (Exception ignored) {
        }
    }

    /** Learns the daily limit from a quota error; a daily-quota error also means today's quota is fully used. */
    private static synchronized void learnQuotaFromError(String provider, String apiKey, String model, HttpResult r) {
        if (r.code != 429 || model == null) return;
        String b = r.body.toLowerCase(Locale.US);
        boolean daily = b.contains("perday") || b.contains("per day") || b.contains("daily");
        if (!daily) return;
        try {
            JSONObject u = readUsage(provider, apiKey);
            Matcher m = DAILY_LIMIT.matcher(b);
            if (m.find()) {
                int limit = Integer.parseInt(m.group(1));
                if (limit > 0) {
                    u.getJSONObject("limit").put(model, limit);
                    JSONObject used = u.getJSONObject("used");
                    if (used.optInt(model, 0) < limit) used.put(model, limit);
                }
            }
            u.getJSONObject("left").put(model, 0);
            writeUsage(provider, apiKey, u);
        } catch (Exception ignored) {
        }
    }

    /** Exact numbers some providers send back (Groq: x-ratelimit-limit-requests / -remaining-requests are per day). */
    private static synchronized void learnQuotaFromHeaders(String provider, String apiKey, String model, HttpURLConnection conn) {
        if (!PROVIDER_GROQ.equalsIgnoreCase(provider) || conn == null || model == null) return;
        try {
            String lim = conn.getHeaderField("x-ratelimit-limit-requests");
            String rem = conn.getHeaderField("x-ratelimit-remaining-requests");
            if (lim == null || rem == null) return;
            int l = Integer.parseInt(lim.trim()), left = Integer.parseInt(rem.trim());
            JSONObject u = readUsage(provider, apiKey);
            u.getJSONObject("limit").put(model, l);
            u.getJSONObject("left").put(model, left);
            u.getJSONObject("used").put(model, Math.max(0, l - left));
            writeUsage(provider, apiKey, u);
        } catch (Exception ignored) {
        }
    }

    /** e.g. "اليوم: 12 من 20 (60%)" or "اليوم: 12 طلب" when the limit is not known yet; null if unused today. */
    public static String usageLabel(String provider, String apiKey, String model) {
        if (apiKey == null || apiKey.trim().isEmpty() || model == null) return null;
        JSONObject u = readUsage(provider, apiKey.trim());
        int used = u.optJSONObject("used").optInt(model, 0);
        int limit = u.optJSONObject("limit").optInt(model, 0);
        if (used == 0 && limit == 0) return null;
        if (limit > 0) {
            int pct = Math.min(100, Math.round(used * 100f / limit));
            return "اليوم: " + used + " من " + limit + " (" + pct + "%) — المتبقي " + Math.max(0, limit - used);
        }
        return "اليوم: " + used + " طلب (الحد اليومي يظهر عند أول وصول إليه)";
    }

    /** Multi-line summary of today's usage for every model used today. */
    public static String usageSummary(String provider, String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) return null;
        JSONObject used = readUsage(provider, apiKey.trim()).optJSONObject("used");
        if (used == null || used.length() == 0) return null;
        StringBuilder sb = new StringBuilder();
        java.util.Iterator<String> it = used.keys();
        while (it.hasNext()) {
            String m = it.next();
            String l = usageLabel(provider, apiKey, m);
            if (l == null) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append("• ").append(m).append(": ").append(l.replace("اليوم: ", ""));
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** Classifies a failed Gemini response into a model status. */
    private static String statusFromGeminiError(HttpResult r) {
        String b = r.body.toLowerCase(Locale.US);
        if (r.code == 429) {
            if (QUOTA_ZERO.matcher(b).find()) return ST_LOCKED;
            if (b.contains("perday") || b.contains("per day") || b.contains("daily")) return ST_EXHAUSTED;
            return ST_BUSY;
        }
        if (r.code == 404) return ST_GONE;
        if (r.code == 403) return ST_LOCKED;
        if (r.code >= 500) return ST_BUSY;
        if (b.contains("is not supported") || b.contains("no longer available") || b.contains("deprecated")) return ST_GONE;
        return ST_UNKNOWN;
    }

    private static final Pattern QUOTA_ZERO = Pattern.compile("limit:\\s*0(?![0-9.])|\"quotavalue\"\\s*:\\s*\"0\"");

    private static void probeGeminiModels(String apiKey, List<String> models, boolean force) {
        List<String> todo = new ArrayList<>();
        for (String m : models) {
            if (force || getModelHealth(PROVIDER_GEMINI, apiKey, m) == null) todo.add(m);
        }
        if (todo.isEmpty()) return;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(Math.min(4, todo.size()));
        for (final String m : todo) {
            pool.submit(() -> {
                String st = probeGeminiModel(m, apiKey);
                if (st != null) setHealth(PROVIDER_GEMINI, apiKey, m, st);
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** One tiny text request (a few tokens). Returns the model status, or null if the network failed. */
    private static String probeGeminiModel(String model, String apiKey) {
        JSONObject thinking;
        try { thinking = thinkingConfigFor(model, false); } catch (Exception e) { thinking = null; }
        for (int i = 0; i < 2; i++) {
            try {
                JSONObject root = new JSONObject();
                root.put("contents", new JSONArray().put(new JSONObject().put("role", "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", "Reply with: OK")))));
                JSONObject gen = new JSONObject().put("maxOutputTokens", 16);
                if (thinking != null) gen.put("thinkingConfig", thinking);
                root.put("generationConfig", gen);
                Map<String, String> h = geminiHeaders(apiKey);
                h.put("Content-Type", "application/json; charset=UTF-8");
                HttpResult r = http("POST", GEMINI_BASE + "/v1beta/models/" + model + ":generateContent", h,
                        root.toString().getBytes("UTF-8"), 10000, 20000);
                if (r.ok()) {
                    recordUse(PROVIDER_GEMINI, apiKey, model);
                    return ST_OK;
                }
                learnQuotaFromError(PROVIDER_GEMINI, apiKey, model, r);
                if (r.code == 400 && thinking != null && r.body.toLowerCase(Locale.US).contains("think")) {
                    thinking = null;
                    continue;
                }
                if (r.code == 400 && isFatalGeminiError(r.code, r.errorMessage())) return null; // bad key: not the model's fault
                return statusFromGeminiError(r);
            } catch (Exception e) {
                return null;
            }
        }
        return ST_UNKNOWN;
    }

    private static String providerDisplayName(String provider) {
        if (PROVIDER_OPENAI.equalsIgnoreCase(provider)) return "OpenAI";
        if (PROVIDER_CLAUDE.equalsIgnoreCase(provider)) return "Anthropic Claude";
        if (PROVIDER_GROQ.equalsIgnoreCase(provider)) return "Groq";
        return "Gemini";
    }

    // ---------- Gemini ----------

    private static final Pattern GEMINI_VERSION = Pattern.compile("gemini-(\\d+(?:\\.\\d+)?)");
    /** Families that accept generateContent but cannot take audio in and give a transcript back. */
    private static final String[] GEMINI_EXCLUDE = {
            "embed", "gemma", "tts", "image", "imagen", "veo", "lyria", "aqa", "robotics", "computer-use",
            "live", "native-audio", "banana", "learnlm", "translate", "deep-research", "nano"
    };

    private static List<String> listGeminiAudioModels(String apiKey) throws Exception {
        List<String> out = new ArrayList<>();
        JSONObject limits = new JSONObject();
        String pageToken = null;
        int guard = 0;
        do {
            String url = GEMINI_BASE + "/v1beta/models?pageSize=1000" + (pageToken != null ? "&pageToken=" + pageToken : "");
            HttpResult r = http("GET", url, geminiHeaders(apiKey), null, 15000, 20000);
            if (!r.ok()) throw new ApiException(r.code, geminiErrorMessage(r, null));
            JSONObject root = new JSONObject(r.body);
            JSONArray arr = root.optJSONArray("models");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    String name = m.optString("name", "").replace("models/", "");
                    if (!name.startsWith("gemini")) continue;
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    boolean canGenerate = false;
                    if (methods != null) {
                        for (int j = 0; j < methods.length(); j++) {
                            if ("generateContent".equals(methods.optString(j))) canGenerate = true;
                        }
                    }
                    if (!canGenerate || isExcludedGemini(name) || out.contains(name)) continue;
                    out.add(name);
                    if (m.optInt("outputTokenLimit", 0) > 0) limits.put(name, m.optInt("outputTokenLimit"));
                }
            }
            pageToken = root.optString("nextPageToken", "");
            if (pageToken.isEmpty()) pageToken = null;
        } while (pageToken != null && ++guard < 10);

        Collections.sort(out, GEMINI_RANK);
        SharedPreferences cp = cachePrefs();
        if (cp != null) cp.edit().putString(cacheKey(PROVIDER_GEMINI, apiKey, "outlimits"), limits.toString()).apply();
        return out;
    }

    private static boolean isExcludedGemini(String name) {
        String n = name.toLowerCase(Locale.US);
        for (String ex : GEMINI_EXCLUDE) if (n.contains(ex)) return true;
        return false;
    }

    private static double geminiVersion(String name) {
        Matcher m = GEMINI_VERSION.matcher(name);
        if (m.find()) {
            try { return Double.parseDouble(m.group(1)); } catch (Exception ignored) {}
        }
        return 0;
    }

    private static boolean isPreview(String name) {
        return name.contains("preview") || name.contains("exp") || name.matches(".*-\\d{2}-\\d{4}$");
    }

    /** Fast, high-quota models first: flash-lite, flash, transcribe, then pro; stable before preview; newest first. */
    private static int geminiFamilyRank(String name) {
        if (name.contains("flash-lite")) return 0;
        if (name.contains("flash")) return 1;
        if (name.contains("transcribe")) return 2;
        if (name.contains("pro")) return 4;
        return 3;
    }

    private static final Comparator<String> GEMINI_RANK = (a, b) -> {
        boolean la = a.endsWith("-latest"), lb = b.endsWith("-latest");
        if (la != lb) return la ? 1 : -1; // aliases after concrete versions
        boolean pa = isPreview(a), pb = isPreview(b);
        if (pa != pb) return pa ? 1 : -1;
        int fa = geminiFamilyRank(a), fb = geminiFamilyRank(b);
        if (fa != fb) return Integer.compare(fa, fb);
        int v = Double.compare(geminiVersion(b), geminiVersion(a));
        if (v != 0) return v;
        return a.compareTo(b);
    };

    private static Map<String, String> geminiHeaders(String apiKey) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-goog-api-key", apiKey);
        return h;
    }

    // ---------- OpenAI / Groq ----------

    private static List<String> listOpenAiStyleModels(String base, String apiKey, String name) throws Exception {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + apiKey);
        HttpResult r = http("GET", base + "/models", h, null, 15000, 20000);
        if (!r.ok()) throw new ApiException(r.code, openAiErrorMessage(name, r));
        JSONArray data = new JSONObject(r.body).optJSONArray("data");
        List<String> out = new ArrayList<>();
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject m = data.getJSONObject(i);
                if (m.has("active") && !m.optBoolean("active", true)) continue;
                String id = m.optString("id", "");
                if (!id.isEmpty() && !out.contains(id)) out.add(id);
            }
        }
        return out;
    }

    /** Only models the /audio/transcriptions endpoint accepts with a plain json response. */
    private static List<String> filterOpenAiTranscribeModels(List<String> all) {
        List<String> out = new ArrayList<>();
        for (String id : all) {
            if (id.equals("whisper-1") || (id.contains("transcribe") && !id.contains("diarize") && !id.contains("realtime"))) {
                out.add(id);
            }
        }
        Collections.sort(out, (a, b) -> {
            int ra = a.startsWith("whisper") ? 2 : (a.contains("mini") ? 1 : 0);
            int rb = b.startsWith("whisper") ? 2 : (b.contains("mini") ? 1 : 0);
            if (ra != rb) return Integer.compare(ra, rb);
            boolean da = a.matches(".*\\d{4}-\\d{2}-\\d{2}$"), db = b.matches(".*\\d{4}-\\d{2}-\\d{2}$");
            if (da != db) return da ? 1 : -1; // undated aliases first
            return b.compareTo(a);
        });
        return out;
    }

    private static List<String> rankOpenAiChatModels(List<String> all) {
        List<String> out = new ArrayList<>();
        for (String id : all) {
            if (!id.startsWith("gpt-")) continue;
            if (id.matches(".*(audio|realtime|transcribe|tts|image|search|codex|instruct|vision|preview).*")) continue;
            if (id.matches(".*\\d{4}-\\d{2}-\\d{2}$")) continue;
            out.add(id);
        }
        Collections.sort(out, (a, b) -> {
            int ra = a.contains("mini") ? 0 : (a.contains("nano") ? 1 : 2);
            int rb = b.contains("mini") ? 0 : (b.contains("nano") ? 1 : 2);
            if (ra != rb) return Integer.compare(ra, rb);
            return b.compareTo(a);
        });
        return out;
    }

    private static int groqWhisperRank(String id) {
        if (id.equals("whisper-large-v3")) return 0;
        if (id.contains("turbo")) return 1;
        return 2;
    }

    private static List<String> rankGroqChatModels(List<String> all) {
        List<String> out = new ArrayList<>();
        for (String id : all) {
            String l = id.toLowerCase(Locale.US);
            if (l.contains("whisper") || l.contains("guard") || l.contains("tts") || l.contains("playai")
                    || l.contains("orpheus") || l.contains("prompt") || l.contains("compound")) continue;
            out.add(id);
        }
        Collections.sort(out, (a, b) -> {
            int ra = a.contains("llama-3.3-70b") ? 0 : (a.contains("gpt-oss") ? 1 : (a.contains("llama") ? 2 : 3));
            int rb = b.contains("llama-3.3-70b") ? 0 : (b.contains("gpt-oss") ? 1 : (b.contains("llama") ? 2 : 3));
            if (ra != rb) return Integer.compare(ra, rb);
            return a.compareTo(b);
        });
        return out;
    }

    // ---------- Claude ----------

    private static List<String> listClaudeModels(String apiKey) throws Exception {
        List<String> out = new ArrayList<>();
        String after = null;
        int guard = 0;
        do {
            String url = CLAUDE_BASE + "/models?limit=1000" + (after != null ? "&after_id=" + after : "");
            HttpResult r = http("GET", url, claudeHeaders(apiKey), null, 15000, 20000);
            if (!r.ok()) throw new ApiException(r.code, claudeErrorMessage(r));
            JSONObject root = new JSONObject(r.body);
            JSONArray data = root.optJSONArray("data");
            if (data != null) {
                for (int i = 0; i < data.length(); i++) {
                    String id = data.getJSONObject(i).optString("id", "");
                    if (!id.isEmpty() && !out.contains(id)) out.add(id);
                }
            }
            after = root.optBoolean("has_more", false) ? root.optString("last_id", null) : null;
        } while (after != null && ++guard < 10);
        // Cheapest/fastest (haiku) first, keep the API's newest-first order inside each family.
        List<String> ranked = new ArrayList<>();
        for (String id : out) if (id.contains("haiku")) ranked.add(id);
        for (String id : out) if (!ranked.contains(id) && id.contains("sonnet")) ranked.add(id);
        for (String id : out) if (!ranked.contains(id)) ranked.add(id);
        return ranked;
    }

    private static Map<String, String> claudeHeaders(String apiKey) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-api-key", apiKey);
        h.put("anthropic-version", "2023-06-01");
        return h;
    }

    // ==========================================
    // Audio format helpers
    // ==========================================

    /**
     * Identify the audio container from its first bytes. Returns a MIME type Gemini/OpenAI understand,
     * or null when the format is unknown or not accepted (AMR, 3GP...) and the file must be converted to WAV first.
     */
    public static String sniffAudioMime(File f) {
        byte[] h = new byte[64];
        int n;
        try (FileInputStream in = new FileInputStream(f)) {
            n = in.read(h);
        } catch (Exception e) {
            return null;
        }
        if (n < 12) return null;
        if (h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S') return "audio/ogg";
        if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' && h[8] == 'W' && h[9] == 'A' && h[10] == 'V') return "audio/wav";
        if (h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') return "audio/flac";
        if (h[0] == 'F' && h[1] == 'O' && h[2] == 'R' && h[3] == 'M' && h[8] == 'A' && h[9] == 'I' && h[10] == 'F') return "audio/aiff";
        if ((h[0] & 0xFF) == 0x1A && (h[1] & 0xFF) == 0x45 && (h[2] & 0xFF) == 0xDF && (h[3] & 0xFF) == 0xA3) return "audio/webm";
        if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') return "audio/mp3";
        if (h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') {
            String brand = new String(h, 8, 4).toLowerCase(Locale.US);
            if (brand.startsWith("3g")) return null; // 3GPP usually carries AMR, which no provider accepts
            return "audio/m4a";
        }
        if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xF0) == 0xF0) {
            // ADTS AAC has layer bits 00; MPEG audio (mp3) does not.
            return ((h[1] & 0x06) == 0) ? "audio/aac" : "audio/mp3";
        }
        if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xE0) == 0xE0) return "audio/mp3";
        return null;
    }

    /** True if the file must be converted to WAV before it can be sent to this provider. */
    public static boolean needsWavConversion(File f, String provider) {
        String mime = sniffAudioMime(f);
        if (mime == null) return true;
        if (PROVIDER_OPENAI.equalsIgnoreCase(provider) || PROVIDER_GROQ.equalsIgnoreCase(provider)) {
            // The transcription endpoints accept flac, mp3, mp4/m4a, mpeg, mpga, ogg, wav, webm only.
            return mime.equals("audio/aac") || mime.equals("audio/aiff");
        }
        return false;
    }

    private static String extensionFor(String mime) {
        switch (mime) {
            case "audio/ogg": return "ogg";
            case "audio/wav": return "wav";
            case "audio/flac": return "flac";
            case "audio/webm": return "webm";
            case "audio/m4a": return "m4a";
            case "audio/aac": return "aac";
            case "audio/aiff": return "aiff";
            default: return "mp3";
        }
    }

    private static String normalizeMime(String declared) {
        if (declared == null) return null;
        String m = declared.toLowerCase(Locale.US);
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi).trim();
        switch (m) {
            case "audio/mpeg": case "audio/mpeg3": case "audio/x-mpeg-3": case "audio/x-mp3": return "audio/mp3";
            case "audio/x-wav": case "audio/wave": case "audio/vnd.wave": return "audio/wav";
            case "audio/opus": case "application/ogg": case "audio/x-ogg": return "audio/ogg";
            case "audio/mp4": case "audio/x-m4a": case "audio/m4a": case "video/mp4": case "audio/aacp": return "audio/m4a";
            case "audio/x-flac": return "audio/flac";
            case "audio/x-aac": return "audio/aac";
            case "audio/x-aiff": return "audio/aiff";
            case "audio/wav": case "audio/mp3": case "audio/ogg": case "audio/flac": case "audio/aac": case "audio/aiff": case "audio/webm":
                return m;
            default: return null;
        }
    }

    private static String effectiveMime(File f, String declared) {
        String sniffed = sniffAudioMime(f);
        if (sniffed != null) return sniffed;
        String n = normalizeMime(declared);
        return n != null ? n : "audio/ogg";
    }

    // ==========================================
    // Transcription
    // ==========================================

    public static void transcribe(File audioFile, String mimeType, String provider, String chosenModel, String apiKey, boolean splitSpeakers, TranscribeCallback cb) {
        new Thread(() -> {
            TranscribeCallback callback = cb;
            try {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    callback.onError("لم يتم إدخال مفتاح API. يرجى إدخال المفتاح من صفحة الإعدادات.");
                    return;
                }
                if (audioFile == null || !audioFile.exists() || audioFile.length() == 0) {
                    callback.onError("الملف الصوتي فارغ أو غير موجود.");
                    return;
                }
                String key = apiKey.trim();
                String p = (provider != null && !provider.isEmpty()) ? provider : PROVIDER_GEMINI;
                String mime = effectiveMime(audioFile, mimeType);
                final TranscribeCallback outer = callback;
                callback = new TranscribeCallback() {
                    @Override public void onPartialChunk(String t) { outer.onPartialChunk(localizeSpeakerLabels(t)); }
                    @Override public void onSuccess(String t) { outer.onSuccess(localizeSpeakerLabels(t)); }
                    @Override public void onError(String e) { outer.onError(e); }
                    @Override public void onProgress(String st) { outer.onProgress(st); }
                };

                if (PROVIDER_OPENAI.equalsIgnoreCase(p)) {
                    transcribeOpenAiStyle(audioFile, mime, OPENAI_BASE, p, chosenModel, key, splitSpeakers, callback);
                } else if (PROVIDER_GROQ.equalsIgnoreCase(p)) {
                    transcribeOpenAiStyle(audioFile, mime, GROQ_BASE, p, chosenModel, key, splitSpeakers, callback);
                } else if (PROVIDER_CLAUDE.equalsIgnoreCase(p)) {
                    callback.onError("Claude لا يدعم إدخال الصوت. اختر Gemini أو OpenAI أو Groq للتفريغ، ويمكن استخدام Claude للتلخيص فقط.");
                } else {
                    transcribeWithGemini(audioFile, mime, chosenModel, key, splitSpeakers, callback);
                }
            } catch (Exception e) {
                Log.e(TAG, "Transcribe error", e);
                callback.onError("حدث خطأ أثناء التفريغ: " + e.getMessage());
            }
        }).start();
    }

    private static final Pattern EN_SPEAKER = Pattern.compile(
            "(?m)^((?:\\[\\d{1,2}(?::\\d{2}){1,2}\\]\\s*)?[ \\t>_-]*)(?:\\*\\*)?\\s*(?:Speaker|SPEAKER|speaker)\\s*(\\d+)\\s*(?:\\*\\*)?\\s*[:\uFF1A]\\s*(?:\\*\\*)?\\s*");

    /**
     * Models sometimes label speakers in English ("Speaker 1:") even when the speech is Arabic.
     * When the transcript itself is written in Arabic script, the labels are rewritten in the same language.
     */
    public static String localizeSpeakerLabels(String text) {
        if (text == null || text.isEmpty() || !EN_SPEAKER.matcher(text).find()) return text;
        String body = EN_SPEAKER.matcher(text).replaceAll("");
        int arabic = 0, latin = 0;
        boolean urdu = false, persian = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if ((c >= 0x0600 && c <= 0x06FF) || (c >= 0x0750 && c <= 0x077F) || (c >= 0xFB50 && c <= 0xFEFF)) {
                arabic++;
                if (c == '\u06D2' || c == '\u0679' || c == '\u0688' || c == '\u0691' || c == '\u06BA') urdu = true;
                if (c == '\u067E' || c == '\u0686' || c == '\u0698' || c == '\u06AF' || c == '\u06CC') persian = true;
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                latin++;
            }
        }
        if (arabic == 0 || arabic < latin) return text;
        String label = urdu ? "مقرر" : ((persian && body.indexOf('\u0629') < 0) ? "گوینده" : "المتحدث");
        return EN_SPEAKER.matcher(text).replaceAll("$1" + label + " $2: ");
    }

    private static boolean isAuto(String model) {
        return model == null || model.trim().isEmpty() || MODEL_AUTO.equalsIgnoreCase(model.trim());
    }

    private static String transcriptionSystemPrompt(boolean splitSpeakers) {
        String lang = outputLanguage;
        StringBuilder sb = new StringBuilder();
        sb.append("You are Vocalix AI, an expert multilingual speech transcription")
                .append(splitSpeakers ? " and speaker diarization" : "").append(" engine.\n\nRULES:\n");
        if (lang == null) {
            sb.append("1. Transcribe the speech verbatim in the language actually spoken, keeping the dialect as spoken ")
                    .append("(for example Saudi, Gulf, Egyptian or Levantine Arabic). Never translate.\n");
        } else {
            sb.append("1. Write the ENTIRE output in ").append(lang).append(". Understand the speech in whatever language it is ")
                    .append("and translate it faithfully and naturally into ").append(lang).append(", sentence by sentence. ")
                    .append("Do not summarize or leave anything out. If the speech is already in ").append(lang)
                    .append(", transcribe it verbatim.\n");
        }
        if (accurateMode) {
            sb.append("2. Accuracy matters more than speed. Listen carefully and use the context of the whole conversation to resolve ")
                    .append("unclear or misheard words: choose the word that makes sense in context, fix obvious recognition errors, ")
                    .append("and write names, numbers and technical terms correctly. Never invent words that were not said; mark truly ")
                    .append("inaudible parts as [inaudible] written in the output language.\n");
        } else {
            sb.append("2. Use context to resolve unclear words. Never invent words that were not said.\n");
        }
        sb.append("3. Use correct punctuation and start a new paragraph when the topic changes.\n");
        if (timestampsMode) {
            sb.append("TIMESTAMPS: start EVERY sentence and every speaker turn with the time it starts in this audio, written as ")
                    .append("[MM:SS] (or [H:MM:SS] after one hour), placed before any speaker label, e.g. \"[00:07] Speaker 1: ...\". ")
                    .append("Times must match the audio exactly and increase through the transcript.\n");
        }
        if (splitSpeakers) {
            String labelLang = lang == null ? "the same language as the speech" : lang;
            sb.append("4. Identify every distinct speaker (2, 3, 4 or more). Each change of speaker starts a new paragraph with a label ")
                    .append("written in ").append(labelLang).append(" (never English labels for non-English output), e.g.\n")
                    .append("   Arabic: المتحدث 1: ... / المتحدث 2: ...\n")
                    .append("   English: Speaker 1: ... / Speaker 2: ...\n")
                    .append("   Use pitch, tone and turn-taking to tell speakers apart; never merge two speakers into one block.\n")
                    .append("   If only one person speaks, output the text without any label.\n");
        }
        sb.append(splitSpeakers ? "5" : "4").append(". Output only the transcript: no preamble, notes, timestamps, headings or metadata.");
        return sb.toString();
    }

    private static String transcriptionUserPrompt(boolean splitSpeakers) {
        String lang = outputLanguage;
        if (lang != null) {
            return "Transcribe this recording and write it in " + lang + (splitSpeakers ? " with speaker separation" : "")
                    + " as instructed. Start directly with the text.";
        }
        return splitSpeakers
                ? "Transcribe this recording with speaker separation as instructed. Start directly with the transcript."
                : "Transcribe this recording. Output the text only.";
    }

    /**
     * Thinking settings that each Gemini generation accepts: 2.5 Flash/Flash-Lite can switch thinking off,
     * Gemini 3+ only takes a level, and 2.5 Pro cannot change it at all.
     */
    private static JSONObject thinkingConfigFor(String model) throws Exception {
        return thinkingConfigFor(model, accurateMode);
    }

    /** Fast: least thinking the model allows. Accurate: some thinking to check words against context. */
    private static JSONObject thinkingConfigFor(String model, boolean accurate) throws Exception {
        double v = geminiVersion(model);
        String n = model.toLowerCase(Locale.US);
        JSONObject t = new JSONObject();
        if (v >= 3) {
            boolean noMinimal = v >= 3.8 || n.contains("pro") || v >= 4;
            if (!accurate) t.put("thinkingLevel", noMinimal ? "low" : "minimal");
            else t.put("thinkingLevel", n.contains("pro") || n.contains("lite") ? "low" : "medium");
            return t;
        }
        if (v >= 2.5 && n.contains("flash")) {
            t.put("thinkingBudget", accurate ? (n.contains("lite") ? 512 : 1024) : 0);
            return t;
        }
        return null;
    }

    private static JSONObject buildGeminiPayload(JSONObject audioPart, String systemText, String userText, double temperature, JSONObject thinking) throws Exception {
        JSONObject root = new JSONObject();
        JSONObject sys = new JSONObject();
        sys.put("parts", new JSONArray().put(new JSONObject().put("text", systemText)));
        root.put("systemInstruction", sys);

        JSONArray parts = new JSONArray();
        if (audioPart != null) parts.put(audioPart);
        parts.put(new JSONObject().put("text", userText));
        root.put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)));

        JSONObject gen = new JSONObject();
        gen.put("temperature", temperature);
        if (thinking != null) gen.put("thinkingConfig", thinking);
        root.put("generationConfig", gen);
        return root;
    }

    /** Models Auto mode tries, healthiest first; locked/exhausted/gone ones only if nothing else is left. */
    private static List<String> autoQueue(String provider, String apiKey, boolean textOnly) {
        return autoQueue(provider, apiKey, textOnly, 0);
    }

    /** Recordings longer than this go to Flash first: it stays accurate over long audio, Flash-Lite is faster for short clips. */
    private static final double LONG_AUDIO_SEC = 20 * 60;

    /**
     * Picks the order Auto mode tries models in:
     * 1. models that work on this key (health check and real results) before unchecked ones, unusable ones last;
     * 2. by recording length: Flash-Lite first for short clips (fastest, biggest free quota), Flash first for long ones;
     * 3. models whose output limit cannot hold a transcript of this length are skipped.
     */
    private static List<String> autoQueue(String provider, String apiKey, boolean textOnly, double audioSec) {
        List<String> base = orderByHealth(provider, apiKey, modelsForUse(provider, apiKey));
        if (PROVIDER_GEMINI.equalsIgnoreCase(provider) && audioSec > 0) {
            final boolean longAudio = audioSec > LONG_AUDIO_SEC;
            final List<String> idx = new ArrayList<>(base);
            final Map<String, Integer> hr = new java.util.HashMap<>();
            for (String m : base) hr.put(m, healthRank(getModelHealth(provider, apiKey, m)));
            Collections.sort(base, (a, b) -> {
                int h = Integer.compare(hr.get(a), hr.get(b));
                if (h != 0) return h;
                int f = Integer.compare(lengthFamilyRank(a, longAudio || accurateMode), lengthFamilyRank(b, longAudio || accurateMode));
                if (f != 0) return f;
                return Integer.compare(idx.indexOf(a), idx.indexOf(b));
            });
            // ~250 tokens per minute of dense speech, plus diarization labels and headroom.
            int needed = (int) (audioSec / 60.0 * 300) + 1000;
            JSONObject limits = new JSONObject();
            SharedPreferences cp = cachePrefs();
            try {
                if (cp != null) limits = new JSONObject(cp.getString(cacheKey(provider, apiKey, "outlimits"), "{}"));
            } catch (Exception ignored) {
            }
            List<String> fit = new ArrayList<>();
            for (String m : base) if (limits.optInt(m, Integer.MAX_VALUE) >= needed) fit.add(m);
            if (!fit.isEmpty()) base = fit;
            Log.i(TAG, "Auto order for " + Math.round(audioSec) + "s audio: " + base);
        }
        List<String> usable = new ArrayList<>(), rest = new ArrayList<>();
        for (String m : base) {
            if (textOnly && m.contains("transcribe")) continue;
            (isUsable(getModelHealth(provider, apiKey, m)) ? usable : rest).add(m);
        }
        List<String> q = new ArrayList<>();
        for (String m : (usable.isEmpty() ? rest : usable)) {
            if (q.size() >= MAX_AUTO_MODELS) break;
            q.add(m);
        }
        return q;
    }

    private static int lengthFamilyRank(String m, boolean longAudio) {
        int fam = geminiFamilyRank(m);           // 0 flash-lite, 1 flash, 2 transcribe, 3 other, 4 pro
        if (!longAudio) return fam;
        if (fam == 1) return 0;                  // flash first for long recordings
        if (fam == 0) return 1;
        return fam;
    }

    /** Audio length in seconds, from the file's metadata; estimated from size when unreadable. */
    public static double audioDurationSec(File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) return Long.parseLong(d) / 1000.0;
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
        return f.length() / 16000.0; // ~128 kbps
    }

    private static void transcribeWithGemini(File audioFile, String mime, String chosenModel, String apiKey, boolean splitSpeakers, TranscribeCallback callback) {
        boolean auto = isAuto(chosenModel);
        double durSec = audioDurationSec(audioFile);
        List<String> queue = new ArrayList<>();
        if (!auto) {
            queue.add(chosenModel.trim().replace("models/", ""));
        } else {
            queue.addAll(autoQueue(PROVIDER_GEMINI, apiKey, false, durSec));
            if (queue.isEmpty()) {
                // The list could not be loaded (offline or bad key): the stable alias still lets the request report the real error.
                queue.add("gemini-flash-lite-latest");
                queue.add("gemini-flash-latest");
            }
        }

        // Long recordings are transcribed in parts: in one request the model tends to stop early or run past the
        // time limit on long audio, and the transcript came back cut with no summary.
        if (durSec > CHUNK_THRESHOLD_SEC && appContext != null
                && transcribeGeminiInParts(audioFile, durSec, queue, auto, apiKey, splitSpeakers, callback)) {
            return;
        }

        // Large files go through the Files API once, then every model attempt reuses the uploaded file.
        JSONObject audioPart;
        String uploadedName = null;
        try {
            if (audioFile.length() > GEMINI_INLINE_MAX_BYTES) {
                String[] up = uploadToGeminiFiles(audioFile, mime, apiKey);
                uploadedName = up[0];
                audioPart = new JSONObject().put("fileData", new JSONObject().put("mimeType", mime).put("fileUri", up[1]));
            } else {
                byte[] bytes = readAll(audioFile);
                audioPart = new JSONObject().put("inlineData",
                        new JSONObject().put("mimeType", mime).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)));
            }
        } catch (ApiException e) {
            callback.onError(e.getMessage());
            return;
        } catch (OutOfMemoryError e) {
            callback.onError("الملف كبير جداً على ذاكرة الجهاز.");
            return;
        } catch (Exception e) {
            callback.onError(networkMessage(e));
            return;
        }

        try {
            String lastError = null;
            // Small files should answer fast: the wait for the next streamed chunk grows with the file size.
            double mb = audioFile.length() / (1024.0 * 1024.0);
            int readTimeout = (int) Math.max(30000, Math.min(300000, 30000 + mb * 15000));
            for (int qi = 0; qi < queue.size(); qi++) {
                String model = queue.get(qi);
                // In Auto mode a busy or rate-limited model is skipped at once for the next one instead of
                // waiting for it; only the last candidate (or a model the user picked) is retried with backoff.
                int retries = (!auto || qi == queue.size() - 1) ? MAX_RETRIES : 0;
                long t0 = System.currentTimeMillis();
                Attempt a = geminiStreamWithRetries(model, audioPart, splitSpeakers, null, apiKey, callback, retries, readTimeout);
                Log.i(TAG, model + " took " + (System.currentTimeMillis() - t0) + " ms" + (a.text != null ? "" : " (failed)"));
                if (a.text != null) {
                    callback.onSuccess(a.text);
                    return;
                }
                lastError = a.error;
                if (a.fatal || !auto) break;
                Log.w(TAG, "Model " + model + " failed, trying next: " + a.error);
            }
            callback.onError(lastError != null ? lastError : "تعذر التفريغ عبر Gemini.");
        } finally {
            if (uploadedName != null) deleteGeminiFile(uploadedName, apiKey);
        }
    }

    private static int outputLimit(String apiKey, String model) {
        SharedPreferences cp = cachePrefs();
        if (cp == null) return 0;
        try {
            return new JSONObject(cp.getString(cacheKey(PROVIDER_GEMINI, apiKey, "outlimits"), "{}")).optInt(model, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- Long recordings: transcribe in parts ----------

    /** Recordings longer than this are split into parts. */
    private static final double CHUNK_THRESHOLD_SEC = 10 * 60;
    /** Part length. 16 kHz mono 16-bit WAV: 7 min = 13.4 MB, under the 20 MB inline request limit after base64. */
    private static final int PART_SEC = 7 * 60;
    /** Each cut is moved to the quietest moment in the last seconds before it, so no word is split. */
    private static final int CUT_SEARCH_SEC = 20;
    private static final int PCM_RATE = AudioDecoder.TARGET_SAMPLE_RATE;

    /** Parts transcribed at the same time (well inside the free tier's requests-per-minute). */
    private static final int PARALLEL_PARTS = 3;

    /**
     * Decodes the recording to 16 kHz mono, cuts it at pauses into ~7-minute parts, compresses each part to AAC
     * (about the size of the original, so the upload stays small) and transcribes up to three parts at the same
     * time, so a long call takes about as long as one part. Text appears in order as the parts stream in.
     * A part that fails leaves a note in its place and the rest of the transcript (and the summary) still comes.
     * Returns false (caller falls back to one request) if the audio cannot be decoded on this device.
     */
    private static boolean transcribeGeminiInParts(File audioFile, double durSec, List<String> queue, boolean auto,
                                                   String apiKey, boolean splitSpeakers, TranscribeCallback callback) {
        File dir = appContext.getCacheDir();
        File pcm = new File(dir, "vx_parts.pcm");
        final List<File> temp = new ArrayList<>();
        java.util.concurrent.ExecutorService pool = null;
        try {
            callback.onProgress("جاري تجهيز المقطع الطويل...");
            long t0 = System.currentTimeMillis();
            try {
                AudioDecoder.decodeFileToPcm(audioFile, pcm);
            } catch (Exception e) {
                Log.w(TAG, "Cannot decode for parts, sending whole file: " + e.getMessage());
                return false;
            }
            long totalSamples = pcm.length() / 2;
            if (totalSamples < PCM_RATE * 60L) return false;
            final List<long[]> parts = planParts(pcm, totalSamples);
            final int n = parts.size();
            Log.i(TAG, "Long audio " + Math.round(durSec) + "s split into " + n + " parts, decoded in "
                    + (System.currentTimeMillis() - t0) + " ms");
            callback.onProgress("جاري تفريغ " + n + " أجزاء معاً...");

            final String[] live = new String[n];
            final String[] result = new String[n];
            final String[] errors = new String[n];
            final boolean[] fatal = {false};
            final int[] finished = {0};
            final Object lock = new Object();

            pool = java.util.concurrent.Executors.newFixedThreadPool(Math.min(PARALLEL_PARTS, n));
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                final int pi = i;
                futures.add(pool.submit(() -> {
                    try {
                        if (fatal[0]) return;
                        long start = parts.get(pi)[0], end = parts.get(pi)[1];
                        JSONObject audioPart = encodePart(pcm, start, end, new File(dir, "vx_part_" + pi), temp);
                        String context = partContext(pi, n, start, end);
                        TranscribeCallback partCb = new TranscribeCallback() {
                            @Override public void onPartialChunk(String t) {
                                synchronized (lock) {
                                    live[pi] = timestampsMode ? TimedText.shift(t, start / PCM_RATE) : t;
                                    callback.onPartialChunk(joinParts(live));
                                }
                            }
                            @Override public void onSuccess(String t) { }
                            @Override public void onError(String e) { }
                        };
                        String lastError = null;
                        for (int k = 0; k < queue.size() && !fatal[0]; k++) {
                            String model = queue.get(k);
                            int retries = (!auto || k == queue.size() - 1) ? MAX_RETRIES : 0;
                            Attempt a = geminiStreamWithRetries(model, audioPart, splitSpeakers, context, apiKey, partCb, retries, 180000);
                            if (a.text != null) {
                                String partText = timestampsMode ? TimedText.shift(a.text, start / PCM_RATE) : a.text;
                                synchronized (lock) {
                                    result[pi] = partText;
                                    live[pi] = partText;
                                }
                                return;
                            }
                            lastError = a.error;
                            if (a.fatal) fatal[0] = true;
                            if (a.fatal || !auto) break;
                        }
                        errors[pi] = lastError != null ? lastError : "تعذر تفريغ هذا الجزء.";
                    } catch (Throwable t) {
                        errors[pi] = t.getMessage();
                    } finally {
                        synchronized (lock) {
                            finished[0]++;
                            if (finished[0] < n) callback.onProgress("تم تفريغ " + finished[0] + " من " + n + " أجزاء...");
                        }
                    }
                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                try { f.get(); } catch (Exception ignored) { }
            }
            Log.i(TAG, "Parts finished in " + (System.currentTimeMillis() - t0) + " ms");

            StringBuilder out = new StringBuilder();
            int ok = 0;
            String firstError = null;
            for (int i = 0; i < n; i++) {
                if (out.length() > 0) out.append("\n\n");
                if (result[i] != null) {
                    out.append(result[i].trim());
                    ok++;
                } else {
                    if (firstError == null) firstError = errors[i];
                    out.append("⚠️ تعذر تفريغ الجزء من الدقيقة ").append(parts.get(i)[0] / PCM_RATE / 60)
                            .append(" إلى ").append((parts.get(i)[1] + PCM_RATE - 1) / PCM_RATE / 60)
                            .append(": ").append(errors[i]);
                }
            }
            if (ok == 0) callback.onError(firstError != null ? firstError : "تعذر التفريغ عبر Gemini.");
            else callback.onSuccess(out.toString().trim());
            return true;
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "Out of memory while splitting", e);
            return false;
        } catch (Exception e) {
            Log.w(TAG, "Part transcription failed", e);
            return false;
        } finally {
            if (pool != null) pool.shutdownNow();
            pcm.delete();
            for (File f : temp) f.delete();
        }
    }

    private static String joinParts(String[] live) {
        StringBuilder sb = new StringBuilder();
        for (String t : live) {
            if (t == null || t.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(t.trim());
        }
        return sb.toString();
    }

    /** Compresses one part to AAC (m4a); falls back to WAV if this device has no usable encoder. */
    private static JSONObject encodePart(File pcm, long start, long end, File base, List<File> temp) throws Exception {
        File m4a = new File(base.getPath() + ".m4a");
        synchronized (temp) { temp.add(m4a); }
        String mime = "audio/m4a";
        File f = m4a;
        try {
            AudioDecoder.encodePcmToM4a(pcm, start, end, m4a);
        } catch (Exception e) {
            Log.w(TAG, "AAC encode failed, using WAV: " + e.getMessage());
            f = new File(base.getPath() + ".wav");
            synchronized (temp) { temp.add(f); }
            writeWavSlice(pcm, start, end, f);
            mime = "audio/wav";
        }
        return new JSONObject().put("inlineData", new JSONObject()
                .put("mimeType", mime)
                .put("data", Base64.encodeToString(readAll(f), Base64.NO_WRAP)));
    }

    private static String partContext(int pi, int count, long start, long end) {
        StringBuilder sb = new StringBuilder();
        sb.append("This audio is part ").append(pi + 1).append(" of ").append(count)
                .append(" of one longer recording (minute ").append(start / PCM_RATE / 60)
                .append(" to ").append((end + PCM_RATE - 1) / PCM_RATE / 60)
                .append("). Transcribe this part completely, from its first word to its very end, without summarizing.");
        if (pi > 0) sb.append(" The conversation started in earlier parts: keep numbering speakers by voice, starting with the main speakers as Speaker 1 and Speaker 2.");
        return sb.toString();
    }

    /** Splits [0,total) into parts of about PART_SEC, each cut moved to the quietest 50 ms before the target point. */
    private static List<long[]> planParts(File pcm, long total) throws IOException {
        List<long[]> out = new ArrayList<>();
        long part = (long) PART_SEC * PCM_RATE;
        long start = 0;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(pcm, "r")) {
            while (start < total) {
                long target = start + part;
                // Avoid a tiny last part: let the final part run up to 1.5x the normal length.
                if (target + part / 2 >= total) {
                    out.add(new long[]{start, total});
                    break;
                }
                long end = quietestPoint(raf, target - (long) CUT_SEARCH_SEC * PCM_RATE, target);
                out.add(new long[]{start, end});
                start = end;
            }
        }
        return out;
    }

    private static long quietestPoint(java.io.RandomAccessFile raf, long from, long to) throws IOException {
        int win = PCM_RATE / 20; // 50 ms
        byte[] buf = new byte[(int) (to - from) * 2];
        raf.seek(from * 2);
        raf.readFully(buf);
        ByteBuffer le = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        long best = to;
        double bestEnergy = Double.MAX_VALUE;
        int samples = buf.length / 2;
        for (int w = 0; w + win <= samples; w += win) {
            double e = 0;
            for (int i = w; i < w + win; i++) {
                int v = le.getShort(i * 2);
                e += (double) v * v;
            }
            if (e < bestEnergy) {
                bestEnergy = e;
                best = from + w + win / 2;
            }
        }
        return best;
    }

    private static void writeWavSlice(File pcm, long startSample, long endSample, File wav) throws IOException {
        long bytes = (endSample - startSample) * 2;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(pcm, "r");
             OutputStream os = new java.io.BufferedOutputStream(new java.io.FileOutputStream(wav), 1 << 16)) {
            os.write(AudioDecoder.wavHeader(bytes, PCM_RATE, 1));
            raf.seek(startSample * 2);
            byte[] buf = new byte[1 << 16];
            long left = bytes;
            while (left > 0) {
                int r = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (r < 0) break;
                os.write(buf, 0, r);
                left -= r;
            }
        }
    }

    private static final class Attempt {
        String text;
        String error;
        boolean fatal; // key/permission/location problems: other models will fail the same way
    }

    private static Attempt geminiStreamWithRetries(String model, JSONObject audioPart, boolean splitSpeakers, String extraUserText, String apiKey, TranscribeCallback callback, int maxRetries, int readTimeout) {
        Attempt res = new Attempt();
        JSONObject thinking;
        try {
            thinking = thinkingConfigFor(model);
        } catch (Exception e) {
            thinking = null;
        }
        boolean droppedThinking = false;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            HttpURLConnection conn = null;
            try {
                String userText = transcriptionUserPrompt(splitSpeakers) + (extraUserText != null ? "\n\n" + extraUserText : "");
                JSONObject payload = buildGeminiPayload(audioPart, transcriptionSystemPrompt(splitSpeakers), userText, 0.1, thinking);
                // Ask for the model's full output allowance so long transcripts are not cut at a lower default.
                int outLimit = outputLimit(apiKey, model);
                if (outLimit > 0) payload.getJSONObject("generationConfig").put("maxOutputTokens", outLimit);
                byte[] body = payload.toString().getBytes("UTF-8");

                conn = open("POST", GEMINI_BASE + "/v1beta/models/" + model + ":streamGenerateContent?alt=sse",
                        geminiHeaders(apiKey), 20000, readTimeout);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Accept", "text/event-stream");
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }

                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    StreamOutcome so = readGeminiSse(conn.getInputStream(), callback);
                    setHealth(PROVIDER_GEMINI, apiKey, model, ST_OK);
                    recordUse(PROVIDER_GEMINI, apiKey, model);
                    if (!so.text.isEmpty()) {
                        res.text = so.truncated
                                ? so.text + "\n\n⚠️ توقف النموذج " + model + " عند حده الأقصى للنص، وقد يكون آخر التفريغ ناقصاً. قسّم الملف أو اختر نموذجاً أكبر."
                                : so.text;
                        return res;
                    }
                    res.error = so.blockReason != null
                            ? "رفض النموذج " + model + " معالجة الصوت (" + so.blockReason + ")."
                            : "لم يرجع النموذج " + model + " أي نص. قد يكون الملف بلا كلام واضح.";
                    return res;
                }

                HttpResult r = readError(conn, code);
                String msg = r.errorMessage();
                Log.e(TAG, "Gemini " + code + " on " + model + ": " + msg);

                // A model that rejects the thinking setting still works without it.
                if (code == 400 && thinking != null && !droppedThinking && msg.toLowerCase(Locale.US).contains("think")) {
                    thinking = null;
                    droppedThinking = true;
                    attempt--;
                    continue;
                }
                if (isRetryable(code, r.body) && attempt < maxRetries) {
                    sleepQuietly(retryDelayMs(r, attempt));
                    continue;
                }
                res.error = geminiErrorMessage(r, model);
                res.fatal = isFatalGeminiError(code, msg);
                if (!res.fatal) setHealth(PROVIDER_GEMINI, apiKey, model, statusFromGeminiError(r));
                learnQuotaFromError(PROVIDER_GEMINI, apiKey, model, r);
                return res;
            } catch (SocketTimeoutException | UnknownHostException e) {
                if (attempt < maxRetries && !(e instanceof UnknownHostException)) {
                    sleepQuietly(2000L * (attempt + 1));
                    continue;
                }
                res.error = networkMessage(e);
                res.fatal = e instanceof UnknownHostException;
                if (e instanceof SocketTimeoutException) setHealth(PROVIDER_GEMINI, apiKey, model, ST_BUSY);
                return res;
            } catch (IOException e) {
                if (attempt < maxRetries) {
                    sleepQuietly(2000L * (attempt + 1));
                    continue;
                }
                res.error = networkMessage(e);
                return res;
            } catch (Exception e) {
                res.error = "خطأ (" + model + "): " + e.getMessage();
                return res;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (res.error == null) res.error = "تعذر التفريغ عبر " + model + ".";
        return res;
    }

    private static final class StreamOutcome {
        String text = "";
        String blockReason;
        boolean truncated;
    }

    private static StreamOutcome readGeminiSse(InputStream in, TranscribeCallback callback) throws IOException {
        StreamOutcome out = new StreamOutcome();
        StringBuilder acc = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.startsWith("data:")) continue;
                String json = line.substring(5).trim();
                if (json.isEmpty() || "[DONE]".equalsIgnoreCase(json)) continue;
                try {
                    JSONObject obj = new JSONObject(json);
                    JSONObject fb = obj.optJSONObject("promptFeedback");
                    if (fb != null && fb.has("blockReason")) out.blockReason = fb.optString("blockReason");
                    JSONArray cands = obj.optJSONArray("candidates");
                    if (cands == null || cands.length() == 0) continue;
                    JSONObject cand = cands.getJSONObject(0);
                    String finish = cand.optString("finishReason", "");
                    if (finish.equals("MAX_TOKENS")) out.truncated = true;
                    if (finish.equals("SAFETY") || finish.equals("RECITATION") || finish.equals("PROHIBITED_CONTENT") || finish.equals("BLOCKLIST")) {
                        out.blockReason = finish;
                    }
                    JSONObject content = cand.optJSONObject("content");
                    JSONArray parts = content != null ? content.optJSONArray("parts") : null;
                    if (parts == null) continue;
                    boolean added = false;
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject p = parts.optJSONObject(i);
                        if (p == null || p.optBoolean("thought", false)) continue; // skip thought summaries
                        String chunk = p.optString("text", "");
                        if (!chunk.isEmpty()) {
                            acc.append(chunk);
                            added = true;
                        }
                    }
                    if (added) callback.onPartialChunk(acc.toString());
                } catch (Exception ignored) {
                }
            }
        }
        out.text = acc.toString().trim();
        return out;
    }

    // ---------- Gemini Files API ----------

    /** Resumable upload; returns {name, uri} once the file is ACTIVE. */
    private static String[] uploadToGeminiFiles(File f, String mime, String apiKey) throws Exception {
        Map<String, String> h = geminiHeaders(apiKey);
        h.put("X-Goog-Upload-Protocol", "resumable");
        h.put("X-Goog-Upload-Command", "start");
        h.put("X-Goog-Upload-Header-Content-Length", String.valueOf(f.length()));
        h.put("X-Goog-Upload-Header-Content-Type", mime);
        h.put("Content-Type", "application/json");
        byte[] meta = new JSONObject().put("file", new JSONObject().put("display_name", "vocalix-audio")).toString().getBytes("UTF-8");
        HttpResult start = http("POST", GEMINI_BASE + "/upload/v1beta/files", h, meta, 20000, 30000);
        if (!start.ok()) throw new ApiException(start.code, geminiErrorMessage(start, null));
        String uploadUrl = start.header("x-goog-upload-url");
        if (uploadUrl == null) throw new ApiException(500, "تعذر بدء رفع الملف إلى Google.");

        HttpURLConnection conn = null;
        HttpResult done;
        try {
            conn = open("POST", uploadUrl, geminiHeaders(apiKey), 20000, 600000);
            conn.setRequestProperty("X-Goog-Upload-Offset", "0");
            conn.setRequestProperty("X-Goog-Upload-Command", "upload, finalize");
            conn.setFixedLengthStreamingMode(f.length());
            try (OutputStream os = conn.getOutputStream(); FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) != -1) os.write(buf, 0, r);
            }
            int code = conn.getResponseCode();
            done = (code >= 200 && code < 300) ? new HttpResult(code, readStream(conn.getInputStream()), null) : readError(conn, code);
        } finally {
            if (conn != null) conn.disconnect();
        }
        if (!done.ok()) throw new ApiException(done.code, geminiErrorMessage(done, null));

        JSONObject file = new JSONObject(done.body).getJSONObject("file");
        String name = file.getString("name");
        String uri = file.getString("uri");
        String state = file.optString("state", "ACTIVE");
        long deadline = System.currentTimeMillis() + 120000;
        while ("PROCESSING".equals(state) && System.currentTimeMillis() < deadline) {
            sleepQuietly(2000);
            HttpResult g = http("GET", GEMINI_BASE + "/v1beta/" + name, geminiHeaders(apiKey), null, 15000, 20000);
            if (g.ok()) state = new JSONObject(g.body).optString("state", "ACTIVE");
        }
        if ("FAILED".equals(state)) throw new ApiException(400, "لم تتمكن Google من معالجة الملف الصوتي (صيغة غير مدعومة أو ملف تالف).");
        if ("PROCESSING".equals(state)) throw new ApiException(504, "استغرقت Google وقتاً طويلاً في معالجة الملف. حاول مرة أخرى.");
        return new String[]{name, uri};
    }

    private static void deleteGeminiFile(String name, String apiKey) {
        try {
            http("DELETE", GEMINI_BASE + "/v1beta/" + name, geminiHeaders(apiKey), null, 10000, 10000);
        } catch (Exception ignored) {
        }
    }

    // ---------- OpenAI / Groq transcription ----------

    private static void transcribeOpenAiStyle(File audioFile, String mime, String base, String provider, String chosenModel, String apiKey, boolean splitSpeakers, TranscribeCallback callback) {
        String name = PROVIDER_GROQ.equalsIgnoreCase(provider) ? "Groq" : "OpenAI";
        if (audioFile.length() > OPENAI_UPLOAD_MAX_BYTES) {
            callback.onError("حجم الملف (" + (audioFile.length() / (1024 * 1024)) + " MB) أكبر من حد " + name + " (25 MB). استخدم Gemini للملفات الكبيرة.");
            return;
        }
        String model;
        if (!isAuto(chosenModel)) {
            model = chosenModel.trim();
        } else {
            List<String> models = modelsForUse(provider, apiKey);
            model = !models.isEmpty() ? models.get(0) : (PROVIDER_GROQ.equalsIgnoreCase(provider) ? "whisper-large-v3" : "whisper-1");
        }

        String lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            HttpURLConnection conn = null;
            try {
                String boundary = "----Vocalix" + System.nanoTime();
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                writeField(head, boundary, "model", model);
                boolean segments = timestampsMode && model.startsWith("whisper");
                writeField(head, boundary, "response_format", segments ? "verbose_json" : "json");
                if (splitSpeakers && model.startsWith("whisper")) {
                    // Whisper cannot diarize; a short styled prompt nudges it to keep turns on separate lines.
                    writeField(head, boundary, "prompt", "المتحدث 1: السلام عليكم.\nالمتحدث 2: وعليكم السلام.");
                }
                String fileName = "audio." + extensionFor(mime);
                head.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                        + "Content-Type: " + mime + "\r\n\r\n").getBytes("UTF-8"));
                byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes("UTF-8");
                byte[] headBytes = head.toByteArray();

                Map<String, String> h = new LinkedHashMap<>();
                h.put("Authorization", "Bearer " + apiKey);
                conn = open("POST", base + "/audio/transcriptions", h, 20000, 300000);
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                conn.setFixedLengthStreamingMode(headBytes.length + audioFile.length() + tail.length);
                try (OutputStream os = conn.getOutputStream(); FileInputStream in = new FileInputStream(audioFile)) {
                    os.write(headBytes);
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) != -1) os.write(buf, 0, r);
                    os.write(tail);
                }

                int code = conn.getResponseCode();
                learnQuotaFromHeaders(provider, apiKey, model, conn);
                if (code >= 200 && code < 300) {
                    if (!PROVIDER_GROQ.equalsIgnoreCase(provider)) recordUse(provider, apiKey, model);
                    JSONObject resJson = new JSONObject(readStream(conn.getInputStream()));
                    String text = resJson.optString("text", "").trim();
                    JSONArray segs = resJson.optJSONArray("segments");
                    if (segs != null && segs.length() > 0) {
                        StringBuilder timed = new StringBuilder();
                        for (int si = 0; si < segs.length(); si++) {
                            JSONObject sg = segs.getJSONObject(si);
                            String st = sg.optString("text", "").trim();
                            if (st.isEmpty()) continue;
                            timed.append(TimedText.format((long) sg.optDouble("start", 0))).append(' ').append(st).append('\n');
                        }
                        if (timed.length() > 0) text = timed.toString().trim();
                    }
                    if (text.isEmpty()) callback.onError("لم يتم استخراج أي نص من الملف الصوتي.");
                    else if (outputLanguage == null) callback.onSuccess(text);
                    else callback.onSuccess(translateWithChat(text, base, provider, name, apiKey));
                    return;
                }
                HttpResult r = readError(conn, code);
                if (isRetryable(code, r.body) && attempt < MAX_RETRIES) {
                    sleepQuietly(retryDelayMs(r, attempt));
                    continue;
                }
                callback.onError(openAiErrorMessage(name, r) + " [" + model + "]");
                return;
            } catch (UnknownHostException e) {
                callback.onError(networkMessage(e));
                return;
            } catch (IOException e) {
                lastError = networkMessage(e);
                if (attempt < MAX_RETRIES) sleepQuietly(2000L * (attempt + 1));
            } catch (Exception e) {
                callback.onError("خطأ في الاتصال بـ " + name + ": " + e.getMessage());
                return;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        callback.onError(lastError != null ? lastError : "تعذر الاتصال بـ " + name + ".");
    }

    /** Whisper only transcribes; the provider's chat model then translates into the chosen output language. */
    private static String translateWithChat(String text, String base, String provider, String name, String apiKey) {
        final String[] out = {null};
        final String[] err = {null};
        String system = "Translate the user's transcript into " + outputLanguage + ". Translate faithfully and naturally, "
                + "sentence by sentence, without summarizing or adding anything. Keep speaker labels, translated into "
                + outputLanguage + ". Keep every [MM:SS] time marker exactly where it is. Output only the translation.";
        summarizeOpenAiStyle(text, base, provider, name, PROVIDER_GROQ.equalsIgnoreCase(provider) ? "llama-3.3-70b-versatile" : "gpt-4o-mini",
                apiKey, system, new SummarizeCallback() {
                    @Override public void onSuccess(String s) { out[0] = s; }
                    @Override public void onError(String e) { err[0] = e; }
                });
        if (out[0] != null && !out[0].trim().isEmpty()) return out[0].trim();
        return text + "\n\n⚠️ تعذرت الترجمة إلى " + outputLanguage + ": " + err[0];
    }

    private static void writeField(ByteArrayOutputStream os, String boundary, String name, String value) throws IOException {
        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes("UTF-8"));
    }

    // ==========================================
    // Summarization
    // ==========================================

    private static String summarySystem() {
        String lang = outputLanguage;
        return "You are a professional transcript summarizer.\n"
                + (lang == null ? "Write the summary EXCLUSIVELY in the same language and script as the transcript.\n"
                : "Write the summary EXCLUSIVELY in " + lang + ", whatever the language of the transcript.\n")
                + "Use concise bullet points (\"- \") with the key points, decisions and action items; use **bold** only for "
                + "short headings or key terms. No greetings or preamble.";
    }

    public static void summarizeText(String textToSummarize, String provider, String model, String apiKey, SummarizeCallback callback) {
        new Thread(() -> {
            try {
                if (textToSummarize == null || textToSummarize.trim().isEmpty()) {
                    callback.onError("لا يوجد نص لتلخيصه.");
                    return;
                }
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    callback.onError("لم يتم إدخال مفتاح API.");
                    return;
                }
                String key = apiKey.trim();
                String p = (provider != null && !provider.isEmpty()) ? provider : PROVIDER_GEMINI;
                if (PROVIDER_CLAUDE.equalsIgnoreCase(p)) {
                    summarizeWithClaude(textToSummarize, model, key, callback);
                } else if (PROVIDER_OPENAI.equalsIgnoreCase(p)) {
                    summarizeOpenAiStyle(textToSummarize, OPENAI_BASE, p, "OpenAI", "gpt-4o-mini", key, callback);
                } else if (PROVIDER_GROQ.equalsIgnoreCase(p)) {
                    summarizeOpenAiStyle(textToSummarize, GROQ_BASE, p, "Groq", "llama-3.3-70b-versatile", key, callback);
                } else {
                    summarizeWithGemini(textToSummarize, model, key, callback);
                }
            } catch (Exception e) {
                callback.onError("خطأ: " + e.getMessage());
            }
        }).start();
    }

    private static void summarizeWithGemini(String text, String model, String apiKey, SummarizeCallback callback) {
        List<String> queue = new ArrayList<>();
        boolean auto = isAuto(model) || model.contains("transcribe");
        if (!auto) queue.add(model.trim().replace("models/", ""));
        else {
            queue.addAll(autoQueue(PROVIDER_GEMINI, apiKey, true));
            if (queue.isEmpty()) queue.add("gemini-flash-lite-latest");
        }

        String lastError = null;
        for (int qi = 0; qi < queue.size(); qi++) {
            String m = queue.get(qi);
            int maxRetries = (!auto || qi == queue.size() - 1) ? MAX_RETRIES : 0;
            JSONObject thinking;
            try { thinking = thinkingConfigFor(m); } catch (Exception e) { thinking = null; }
            boolean dropped = false;
            for (int attempt = 0; attempt <= maxRetries; attempt++) {
                try {
                    byte[] body = buildGeminiPayload(null, summarySystem(), "Summarize this transcript:\n\n" + text, 0.2, thinking)
                            .toString().getBytes("UTF-8");
                    Map<String, String> h = geminiHeaders(apiKey);
                    h.put("Content-Type", "application/json; charset=UTF-8");
                    HttpResult r = http("POST", GEMINI_BASE + "/v1beta/models/" + m + ":generateContent", h, body, 15000, 120000);
                    if (r.ok()) {
                        setHealth(PROVIDER_GEMINI, apiKey, m, ST_OK);
                        recordUse(PROVIDER_GEMINI, apiKey, m);
                        String out = geminiTextFromResponse(new JSONObject(r.body));
                        if (!out.isEmpty()) {
                            callback.onSuccess(out);
                            return;
                        }
                        lastError = "لم يرجع النموذج " + m + " أي ملخص.";
                        break;
                    }
                    String msg = r.errorMessage();
                    if (r.code == 400 && thinking != null && !dropped && msg.toLowerCase(Locale.US).contains("think")) {
                        thinking = null;
                        dropped = true;
                        attempt--;
                        continue;
                    }
                    if (isRetryable(r.code, r.body) && attempt < maxRetries) {
                        sleepQuietly(retryDelayMs(r, attempt));
                        continue;
                    }
                    lastError = geminiErrorMessage(r, m);
                    if (!isFatalGeminiError(r.code, msg)) setHealth(PROVIDER_GEMINI, apiKey, m, statusFromGeminiError(r));
                    learnQuotaFromError(PROVIDER_GEMINI, apiKey, m, r);
                    if (isFatalGeminiError(r.code, msg)) {
                        callback.onError(lastError);
                        return;
                    }
                    break;
                } catch (IOException e) {
                    lastError = networkMessage(e);
                    if (attempt < maxRetries) sleepQuietly(2000L * (attempt + 1));
                } catch (Exception e) {
                    lastError = e.getMessage();
                    break;
                }
            }
            if (!auto) break;
        }
        callback.onError(lastError != null ? lastError : "تعذر توليد الملخص.");
    }

    private static String geminiTextFromResponse(JSONObject resp) {
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return "";
        JSONObject content = cands.optJSONObject(0).optJSONObject("content");
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        if (parts == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p != null && !p.optBoolean("thought", false)) sb.append(p.optString("text", ""));
        }
        return sb.toString().trim();
    }

    private static void summarizeOpenAiStyle(String text, String base, String provider, String name, String fallbackModel, String apiKey, SummarizeCallback callback) {
        summarizeOpenAiStyle(text, base, provider, name, fallbackModel, apiKey, summarySystem(), callback);
    }

    private static void summarizeOpenAiStyle(String text, String base, String provider, String name, String fallbackModel, String apiKey, String systemPrompt, SummarizeCallback callback) {
        // The chosen model is a speech-to-text model, so summaries use the provider's best available chat model.
        List<String> chat = readCache(provider, apiKey, "chat", true);
        if (chat == null) {
            try {
                loadModelsLive(provider, apiKey);
            } catch (Exception ignored) {
            }
            chat = readCache(provider, apiKey, "chat", false);
        }
        String model = (chat != null && !chat.isEmpty()) ? chat.get(0) : fallbackModel;

        String lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                JSONObject root = new JSONObject();
                root.put("model", model);
                JSONArray msgs = new JSONArray();
                msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
                msgs.put(new JSONObject().put("role", "user").put("content", text));
                root.put("messages", msgs);
                Map<String, String> h = new LinkedHashMap<>();
                h.put("Authorization", "Bearer " + apiKey);
                h.put("Content-Type", "application/json; charset=UTF-8");
                HttpResult r = http("POST", base + "/chat/completions", h, root.toString().getBytes("UTF-8"), 15000, 120000);
                if (r.ok()) {
                    JSONArray choices = new JSONObject(r.body).optJSONArray("choices");
                    String out = (choices != null && choices.length() > 0)
                            ? choices.getJSONObject(0).getJSONObject("message").optString("content", "").trim() : "";
                    if (!out.isEmpty()) {
                        callback.onSuccess(out);
                        return;
                    }
                    callback.onError("لم يرجع " + name + " أي ملخص.");
                    return;
                }
                if (isRetryable(r.code, r.body) && attempt < MAX_RETRIES) {
                    sleepQuietly(retryDelayMs(r, attempt));
                    continue;
                }
                callback.onError(openAiErrorMessage(name, r) + " [" + model + "]");
                return;
            } catch (IOException e) {
                lastError = networkMessage(e);
                if (attempt < MAX_RETRIES) sleepQuietly(2000L * (attempt + 1));
            } catch (Exception e) {
                callback.onError("خطأ: " + e.getMessage());
                return;
            }
        }
        callback.onError(lastError != null ? lastError : "تعذر التلخيص عبر " + name + ".");
    }

    private static void summarizeWithClaude(String text, String model, String apiKey, SummarizeCallback callback) {
        String m = model;
        if (isAuto(m)) {
            List<String> models = modelsForUse(PROVIDER_CLAUDE, apiKey);
            m = !models.isEmpty() ? models.get(0) : "claude-haiku-4-5";
        }
        String lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                JSONObject root = new JSONObject();
                root.put("model", m);
                root.put("max_tokens", 2048);
                root.put("system", summarySystem());
                root.put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", text)));
                Map<String, String> h = claudeHeaders(apiKey);
                h.put("Content-Type", "application/json; charset=UTF-8");
                HttpResult r = http("POST", CLAUDE_BASE + "/messages", h, root.toString().getBytes("UTF-8"), 15000, 120000);
                if (r.ok()) {
                    JSONArray content = new JSONObject(r.body).optJSONArray("content");
                    StringBuilder sb = new StringBuilder();
                    if (content != null) {
                        for (int i = 0; i < content.length(); i++) {
                            JSONObject b = content.getJSONObject(i);
                            if ("text".equals(b.optString("type"))) sb.append(b.optString("text", ""));
                        }
                    }
                    String out = sb.toString().trim();
                    if (out.isEmpty()) callback.onError("لم يرجع Claude أي ملخص.");
                    else callback.onSuccess(out);
                    return;
                }
                if ((r.code == 429 || r.code == 529 || r.code >= 500) && attempt < MAX_RETRIES) {
                    sleepQuietly(retryDelayMs(r, attempt));
                    continue;
                }
                callback.onError(claudeErrorMessage(r) + " [" + m + "]");
                return;
            } catch (IOException e) {
                lastError = networkMessage(e);
                if (attempt < MAX_RETRIES) sleepQuietly(2000L * (attempt + 1));
            } catch (Exception e) {
                callback.onError("خطأ: " + e.getMessage());
                return;
            }
        }
        callback.onError(lastError != null ? lastError : "تعذر التلخيص عبر Claude.");
    }

    // ==========================================
    // Errors and retries
    // ==========================================

    private static class ApiException extends Exception {
        final int code;
        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static boolean isRetryable(int code, String msg) {
        if (code == 500 || code == 502 || code == 503 || code == 504 || code == 529) return true;
        if (code == 429) {
            // Daily quota will not come back within seconds; per-minute limits will.
            String l = msg == null ? "" : msg.toLowerCase(Locale.US);
            return !(l.contains("per day") || l.contains("perday") || l.contains("daily") || l.contains("insufficient_quota")
                    || QUOTA_ZERO.matcher(l).find());
        }
        return false;
    }

    private static final Pattern RETRY_DELAY = Pattern.compile("\"retryDelay\"\\s*:\\s*\"(\\d+(?:\\.\\d+)?)s\"");

    private static long retryDelayMs(HttpResult r, int attempt) {
        long base = 2000L * (1L << attempt);
        try {
            String ra = r.header("retry-after");
            if (ra != null) base = (long) (Double.parseDouble(ra.trim()) * 1000);
        } catch (Exception ignored) {
        }
        Matcher m = RETRY_DELAY.matcher(r.body == null ? "" : r.body);
        if (m.find()) {
            try { base = (long) (Double.parseDouble(m.group(1)) * 1000) + 500; } catch (Exception ignored) {}
        }
        return Math.max(1000, Math.min(base, 30000));
    }

    private static boolean isFatalGeminiError(int code, String msg) {
        String l = msg == null ? "" : msg.toLowerCase(Locale.US);
        return l.contains("api key") || l.contains("api_key") || l.contains("location is not supported")
                || l.contains("permission") || code == 401 || code == 403;
    }

    private static String geminiErrorMessage(HttpResult r, String model) {
        String msg = r.errorMessage();
        String l = msg.toLowerCase(Locale.US);
        String tag = model != null ? " (" + model + ")" : "";
        if (l.contains("api key not valid") || l.contains("api_key_invalid") || l.contains("api key expired"))
            return "مفتاح Gemini غير صالح أو منتهي. أنشئ مفتاحاً جديداً من Google AI Studio وألصقه في الإعدادات.";
        if (l.contains("location is not supported"))
            return "Gemini API غير متاح في موقعك الحالي. جرّب شبكة أخرى أو مزوداً آخر.";
        if (r.code == 403 || l.contains("permission"))
            return "المفتاح لا يملك صلاحية استخدام Gemini API" + tag + ". فعّل Generative Language API لمشروع المفتاح.";
        String full = r.body.toLowerCase(Locale.US);
        if (r.code == 429 && QUOTA_ZERO.matcher(full).find())
            return "النموذج" + tag + " مقفل على مفتاحك (حصته صفر في باقتك المجانية). اختر نموذجاً آخر أو الوضع التلقائي.";
        if (r.code == 429)
            return (full.contains("per day") || full.contains("perday") || full.contains("daily"))
                    ? "انتهت الحصة اليومية المجانية للنموذج" + tag + ". اختر الوضع التلقائي أو نموذجاً آخر، أو انتظر حتى تتجدد الحصة."
                    : "تم تجاوز حد الطلبات للنموذج" + tag + ". انتظر دقيقة ثم أعد المحاولة.";
        if (r.code == 404 || l.contains("not found") || l.contains("is not supported for"))
            return "النموذج" + tag + " غير متاح لمفتاحك أو تم إيقافه. حدّث قائمة النماذج من الإعدادات أو اختر الوضع التلقائي.";
        if (r.code == 413 || l.contains("request payload size"))
            return "الملف أكبر من الحد المسموح به لدى Google" + tag + ".";
        if (r.code == 503 || r.code == 500 || r.code == 504)
            return "خوادم Google مشغولة حالياً" + tag + ". أعد المحاولة بعد قليل.";
        if (l.contains("audio") && (l.contains("unsupported") || l.contains("mime")))
            return "النموذج" + tag + " لا يقبل هذا الملف الصوتي: " + msg;
        return "خطأ من Google" + tag + " [" + r.code + "]: " + msg;
    }

    private static String openAiErrorMessage(String name, HttpResult r) {
        String msg = r.errorMessage();
        if (r.code == 401) return "مفتاح " + name + " غير صالح. تحقق من المفتاح في الإعدادات.";
        if (r.code == 429) {
            String l = msg.toLowerCase(Locale.US);
            if (l.contains("insufficient_quota") || l.contains("exceeded your current quota") || l.contains("billing"))
                return "رصيد حساب " + name + " غير كافٍ. أضف رصيداً أو استخدم مزوداً آخر.";
            return "تم تجاوز حد الطلبات لدى " + name + ". انتظر قليلاً ثم أعد المحاولة.";
        }
        if (r.code == 404) return "النموذج غير متاح في حساب " + name + ". حدّث قائمة النماذج أو اختر الوضع التلقائي.";
        if (r.code == 413) return "الملف أكبر من الحد المسموح لدى " + name + " (25 MB).";
        if (r.code >= 500) return "خوادم " + name + " مشغولة حالياً. أعد المحاولة بعد قليل.";
        return "خطأ من " + name + " [" + r.code + "]: " + msg;
    }

    private static String claudeErrorMessage(HttpResult r) {
        if (r.code == 401) return "مفتاح Claude غير صالح. تحقق من المفتاح في الإعدادات.";
        if (r.code == 404) return "نموذج Claude غير متاح. حدّث قائمة النماذج أو اختر الوضع التلقائي.";
        if (r.code == 429) return "تم تجاوز حد الطلبات لدى Claude. انتظر قليلاً ثم أعد المحاولة.";
        if (r.code == 529 || r.code >= 500) return "خوادم Claude مشغولة حالياً. أعد المحاولة بعد قليل.";
        return "خطأ من Claude [" + r.code + "]: " + r.errorMessage();
    }

    private static String networkMessage(Exception e) {
        if (e instanceof UnknownHostException) return "لا يوجد اتصال بالإنترنت. تحقق من الشبكة ثم أعد المحاولة.";
        if (e instanceof SocketTimeoutException) return "انتهت مهلة الاتصال بالخادم. تحقق من الشبكة ثم أعد المحاولة.";
        return "خطأ في الاتصال: " + e.getMessage();
    }

    // ==========================================
    // HTTP helpers
    // ==========================================

    private static final class HttpResult {
        final int code;
        final String body;
        final Map<String, List<String>> headers;

        HttpResult(int code, String body, Map<String, List<String>> headers) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.headers = headers;
        }

        boolean ok() {
            return code >= 200 && code < 300;
        }

        String header(String name) {
            if (headers == null) return null;
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return null;
        }

        /** The provider's human-readable error message, or the raw body. */
        String errorMessage() {
            try {
                JSONObject j = new JSONObject(body);
                Object err = j.opt("error");
                if (err instanceof JSONObject) {
                    String m = ((JSONObject) err).optString("message", "");
                    if (!m.isEmpty()) return m;
                } else if (err instanceof String) {
                    return (String) err;
                }
            } catch (Exception ignored) {
            }
            String b = body.trim();
            return b.length() > 300 ? b.substring(0, 300) : (b.isEmpty() ? "HTTP " + code : b);
        }
    }

    private static HttpURLConnection open(String method, String url, Map<String, String> headers, int connectTimeout, int readTimeout) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setUseCaches(false);
        if (!"GET".equals(method) && !"DELETE".equals(method)) conn.setDoOutput(true);
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) conn.setRequestProperty(e.getKey(), e.getValue());
        return conn;
    }

    private static HttpResult http(String method, String url, Map<String, String> headers, byte[] body, int connectTimeout, int readTimeout) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = open(method, url, headers, connectTimeout, readTimeout);
            if (body != null) {
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return new HttpResult(code, readStream(conn.getInputStream()), conn.getHeaderFields());
            }
            return readError(conn, code);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpResult readError(HttpURLConnection conn, int code) {
        String body = "";
        try {
            InputStream es = conn.getErrorStream();
            if (es != null) body = readStream(es);
        } catch (Exception ignored) {
        }
        return new HttpResult(code, body, conn.getHeaderFields());
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        try (InputStream is = in) {
            while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), Integer.MAX_VALUE));
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
            return bos.toByteArray();
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
