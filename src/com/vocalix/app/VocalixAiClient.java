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

    public interface TranscribeCallback {
        void onPartialChunk(String partialText);
        void onSuccess(String fullText);
        void onError(String error);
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
        new Thread(() -> {
            if (apiKey == null || apiKey.trim().isEmpty()) {
                callback.onResult(false, "يرجى إدخال مفتاح API أولاً", Collections.<String>emptyList());
                return;
            }
            try {
                List<String> models = loadModelsLive(provider, apiKey.trim());
                String name = providerDisplayName(provider);
                if (models.isEmpty()) {
                    callback.onResult(false, "المفتاح يعمل، لكن لا توجد في حساب " + name + " نماذج تدعم هذه المهمة.", models);
                } else {
                    callback.onResult(true, "تم فحص مفتاح " + name + " بنجاح! (" + models.size() + " نموذج متوفر)", models);
                }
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
                }
            }
            pageToken = root.optString("nextPageToken", "");
            if (pageToken.isEmpty()) pageToken = null;
        } while (pageToken != null && ++guard < 10);

        Collections.sort(out, GEMINI_RANK);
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

    public static void transcribe(File audioFile, String mimeType, String provider, String chosenModel, String apiKey, boolean splitSpeakers, TranscribeCallback callback) {
        new Thread(() -> {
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

    private static boolean isAuto(String model) {
        return model == null || model.trim().isEmpty() || MODEL_AUTO.equalsIgnoreCase(model.trim());
    }

    private static String transcriptionSystemPrompt(boolean splitSpeakers) {
        if (splitSpeakers) {
            return "You are Vocalix AI, an expert multilingual audio transcription and speaker diarization engine.\n\n" +
                    "RULES:\n" +
                    "1. Transcribe the audio verbatim in the language actually spoken, with correct punctuation. Never translate.\n" +
                    "2. Identify every distinct speaker (2, 3, 4 or more). Each change of speaker starts a new paragraph with a label in the audio's language, e.g.\n" +
                    "   Arabic: المتحدث 1: ... / المتحدث 2: ...\n" +
                    "   English: Speaker 1: ... / Speaker 2: ...\n" +
                    "3. Use pitch, tone and turn-taking to tell speakers apart; never merge two speakers into one block.\n" +
                    "4. If only one person speaks, output the text without any label.\n" +
                    "5. Output only the transcript: no preamble, notes, timestamps or metadata.";
        }
        return "You are Vocalix AI, an expert multilingual speech transcription system. Transcribe the audio verbatim " +
                "in the language actually spoken, with correct punctuation. Never translate. Output only the transcript, without commentary.";
    }

    private static String transcriptionUserPrompt(boolean splitSpeakers) {
        return splitSpeakers
                ? "Transcribe this recording with speaker separation as instructed. Start directly with the transcript."
                : "Transcribe this recording. Output the text only.";
    }

    /**
     * Thinking settings that each Gemini generation accepts: 2.5 Flash/Flash-Lite can switch thinking off,
     * Gemini 3+ only takes a level, and 2.5 Pro cannot change it at all.
     */
    private static JSONObject thinkingConfigFor(String model) throws Exception {
        double v = geminiVersion(model);
        String n = model.toLowerCase(Locale.US);
        JSONObject t = new JSONObject();
        if (v >= 3) {
            boolean noMinimal = v >= 3.8 || n.contains("pro") || v >= 4;
            t.put("thinkingLevel", noMinimal ? "low" : "minimal");
            return t;
        }
        if (v >= 2.5 && n.contains("flash")) {
            t.put("thinkingBudget", 0);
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

    private static void transcribeWithGemini(File audioFile, String mime, String chosenModel, String apiKey, boolean splitSpeakers, TranscribeCallback callback) {
        boolean auto = isAuto(chosenModel);
        List<String> queue = new ArrayList<>();
        if (!auto) {
            queue.add(chosenModel.trim().replace("models/", ""));
        } else {
            for (String m : modelsForUse(PROVIDER_GEMINI, apiKey)) {
                if (queue.size() >= MAX_AUTO_MODELS) break;
                queue.add(m);
            }
            if (queue.isEmpty()) {
                // The list could not be loaded (offline or bad key): the stable alias still lets the request report the real error.
                queue.add("gemini-flash-lite-latest");
                queue.add("gemini-flash-latest");
            }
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
            for (String model : queue) {
                Attempt a = geminiStreamWithRetries(model, audioPart, splitSpeakers, apiKey, callback);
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

    private static final class Attempt {
        String text;
        String error;
        boolean fatal; // key/permission/location problems: other models will fail the same way
    }

    private static Attempt geminiStreamWithRetries(String model, JSONObject audioPart, boolean splitSpeakers, String apiKey, TranscribeCallback callback) {
        Attempt res = new Attempt();
        JSONObject thinking;
        try {
            thinking = thinkingConfigFor(model);
        } catch (Exception e) {
            thinking = null;
        }
        boolean droppedThinking = false;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            HttpURLConnection conn = null;
            try {
                byte[] body = buildGeminiPayload(audioPart, transcriptionSystemPrompt(splitSpeakers),
                        transcriptionUserPrompt(splitSpeakers), 0.1, thinking).toString().getBytes("UTF-8");

                conn = open("POST", GEMINI_BASE + "/v1beta/models/" + model + ":streamGenerateContent?alt=sse",
                        geminiHeaders(apiKey), 20000, 300000);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Accept", "text/event-stream");
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }

                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    StreamOutcome so = readGeminiSse(conn.getInputStream(), callback);
                    if (!so.text.isEmpty()) {
                        res.text = so.text;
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
                if (isRetryable(code, msg) && attempt < MAX_RETRIES) {
                    sleepQuietly(retryDelayMs(r, attempt));
                    continue;
                }
                res.error = geminiErrorMessage(r, model);
                res.fatal = isFatalGeminiError(code, msg);
                return res;
            } catch (SocketTimeoutException | UnknownHostException e) {
                if (attempt < MAX_RETRIES && !(e instanceof UnknownHostException)) {
                    sleepQuietly(2000L * (attempt + 1));
                    continue;
                }
                res.error = networkMessage(e);
                res.fatal = e instanceof UnknownHostException;
                return res;
            } catch (IOException e) {
                if (attempt < MAX_RETRIES) {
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
                writeField(head, boundary, "response_format", "json");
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
                if (code >= 200 && code < 300) {
                    String text = new JSONObject(readStream(conn.getInputStream())).optString("text", "").trim();
                    if (text.isEmpty()) callback.onError("لم يتم استخراج أي نص من الملف الصوتي.");
                    else callback.onSuccess(text);
                    return;
                }
                HttpResult r = readError(conn, code);
                if (isRetryable(code, r.errorMessage()) && attempt < MAX_RETRIES) {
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

    private static void writeField(ByteArrayOutputStream os, String boundary, String name, String value) throws IOException {
        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes("UTF-8"));
    }

    // ==========================================
    // Summarization
    // ==========================================

    private static final String SUMMARY_SYSTEM = "You are a professional transcript summarizer.\n" +
            "Write the summary EXCLUSIVELY in the same language and script as the transcript.\n" +
            "Use concise bullet points with the key points, decisions and action items. No greetings or preamble.";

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
            for (String m : modelsForUse(PROVIDER_GEMINI, apiKey)) {
                if (m.contains("transcribe")) continue;
                if (queue.size() >= MAX_AUTO_MODELS) break;
                queue.add(m);
            }
            if (queue.isEmpty()) queue.add("gemini-flash-lite-latest");
        }

        String lastError = null;
        for (String m : queue) {
            JSONObject thinking;
            try { thinking = thinkingConfigFor(m); } catch (Exception e) { thinking = null; }
            boolean dropped = false;
            for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
                try {
                    byte[] body = buildGeminiPayload(null, SUMMARY_SYSTEM, "Summarize this transcript:\n\n" + text, 0.2, thinking)
                            .toString().getBytes("UTF-8");
                    Map<String, String> h = geminiHeaders(apiKey);
                    h.put("Content-Type", "application/json; charset=UTF-8");
                    HttpResult r = http("POST", GEMINI_BASE + "/v1beta/models/" + m + ":generateContent", h, body, 15000, 120000);
                    if (r.ok()) {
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
                    if (isRetryable(r.code, msg) && attempt < MAX_RETRIES) {
                        sleepQuietly(retryDelayMs(r, attempt));
                        continue;
                    }
                    lastError = geminiErrorMessage(r, m);
                    if (isFatalGeminiError(r.code, msg)) {
                        callback.onError(lastError);
                        return;
                    }
                    break;
                } catch (IOException e) {
                    lastError = networkMessage(e);
                    if (attempt < MAX_RETRIES) sleepQuietly(2000L * (attempt + 1));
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
                msgs.put(new JSONObject().put("role", "system").put("content", SUMMARY_SYSTEM));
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
                if (isRetryable(r.code, r.errorMessage()) && attempt < MAX_RETRIES) {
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
                root.put("system", SUMMARY_SYSTEM);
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
            return !(l.contains("per day") || l.contains("perday") || l.contains("daily") || l.contains("billing") || l.contains("insufficient_quota") || l.contains("exceeded your current quota"));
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
        if (r.code == 429)
            return (l.contains("per day") || l.contains("perday") || l.contains("daily"))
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
