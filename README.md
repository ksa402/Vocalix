<div align="center">

# 🎙️ Vocalix AI
### Next-Gen Multilingual Audio Transcription & Intelligence Engine for Android
**Smart Speaker Diarization • Real-Time SSE Streaming • Multi-Model Auto-Failover • Biometric Privacy**

---

[![Platform](https://img.shields.io/badge/Platform-Android_8.0+_(API_26--34)-3DDC84?logo=android&logoColor=white)](https://android.com)
[![Language](https://img.shields.io/badge/Language-Java-ED8B00?logo=openjdk&logoColor=white)](https://java.com)
[![AI Engine](https://img.shields.io/badge/AI_Engine-Gemini_%7C_OpenAI_%7C_Claude_%7C_Groq-4285F4?logo=google&logoColor=white)](https://aistudio.google.com)
[![Design](https://img.shields.io/badge/UI-Material_3_%7C_AMOLED_Pitch_Black-000000)](https://material.io)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-Support-FFDD00?logo=buy-me-a-coffee&logoColor=black)](https://buymeacoffee.com/ksa402)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[**English**](#-overview) • [**العربية (Arabic)**](#-نظرة-عامة-عن-التطبيق)

---

</div>

## 📸 Screenshots Showcase / معاينة التطبيق

| Home Screen | Speaker Diarization | AI Executive Summary |
| :---: | :---: | :---: |
| <img src="screenshots/01_home_main.jpg" width="260"/> | <img src="screenshots/02_speaker_diarization.jpg" width="260"/> | <img src="screenshots/03_ai_summary.jpg" width="260"/> |

| Export & Actions | AI Engine & Auto-Failover | Settings & AMOLED | Biometrics & Backup |
| :---: | :---: | :---: | :---: |
| <img src="screenshots/04_actions_export.jpg" width="200"/> | <img src="screenshots/05_ai_engine_settings.jpg" width="200"/> | <img src="screenshots/06_general_settings.jpg" width="200"/> | <img src="screenshots/07_security_backup.jpg" width="200"/> |

---

## 🇬🇧 Overview

**Vocalix AI** is an ultra-fast, privacy-first native Android audio transcription and voice intelligence application. Using Google Gemini, OpenAI Whisper, or Groq Cloud, Vocalix turns voice recordings, lectures, meetings, and WhatsApp/Telegram audio notes into formatted text. Anthropic Claude can be used to summarize text. Audio and text are sent to the provider you choose for processing.

Designed with a modern **Material Design 3** philosophy and **AMOLED True-Black** theme, Vocalix provides a distraction-free experience with zero bloat and complete user control over API keys and local data.

### ✨ Key Features

- **⚡ Real-Time SSE Streaming Transcription:**
  With Gemini, text streams onto the screen as it is generated via Server-Sent Events (`streamGenerateContent?alt=sse`). No waiting for long recordings to finish before seeing results.

- **👥 Native Speaker Diarization:**
  Accurately detects and separates multiple speakers on individual conversational lines formatted in the speaker's native language (e.g., *Speaker 1 / Speaker 2*, *المتحدث 1 / المتحدث 2*).

- **🔄 Smart Multi-Model Auto-Failover:**
  In Auto mode, if a Gemini model hits a rate limit or quota cap (429) or is unavailable, Vocalix retries briefly and then moves on to the next model. The model list is read live from your account (Gemini `models.list`, OpenAI, Groq and Claude model endpoints), filtered to models that accept audio, refreshed automatically every few hours, and fastest high-quota models (Flash-Lite, Flash) are tried first.

- **📲 Universal Audio Ingestion & Instant Share Sheet:**
  - One-tap share directly from **WhatsApp**, **Telegram**, voice recorder apps, and file managers.
  - Built-in live audio recorder with waveform playback preview.
  - Support for all major audio formats (`OGG`, `OPUS`, `MP3`, `M4A`, `WAV`, `AAC`, `FLAC`, `AMR`).

- **💡 AI Executive Summary:**
  Automatically generates concise, actionable bullet points and key takeaways from any transcribed audio meeting or voice note.

- **🔒 Local-First Biometric Security:**
  All history and scripts are kept 100% locally on your device. Optionally lock the history tab behind your device screen lock (fingerprint, face, or PIN, depending on the device).

- **💾 Multi-Format Export & History Backup:**
  - Export transcripts and summaries directly to `PDF` and `TXT`.
  - Back up and restore your history as a JSON file to move it between devices. The backup file is not encrypted, so store it somewhere safe.

- **🌍 12+ Localized Languages:**
  Fully localized interface in Arabic, English, Spanish, French, German, Japanese, Korean, Portuguese, Russian, Turkish, Urdu, and Persian.

- **🔋 Screen-Off Processing:**
  Optional progress notification and a wake lock (up to 10 minutes) so a job can continue while the screen is off. The app does not run a foreground service, so Android may still stop it in the background.

---

## 🇸🇦 نظرة عامة عن التطبيق

**Vocalix AI** هو تطبيق أندرويد متطور واحترافي لتحويل الصوت إلى نص وتلخيص الملاحظات الصوتية والمحادثات عبر Google Gemini أو OpenAI Whisper أو Groq، مع إمكانية استخدام Claude للتلخيص. يُرسل الصوت والنص إلى المزوّد الذي تختاره لمعالجتهما.

تم تصميم التطبيق بواجهة **Material You (Material 3)** عصرية تدعم الوضع الداكن الحقيقي **(AMOLED Pitch Black)** بالكامل، ومصمم ليكون فائق السرعة، خفيف الحجم، ويحمي خصوصية المستخدم تماماً.

### 🌟 أبرز المميزات والقدرات

1. **⚡ البث والتدفق المباشر للنص (Real-time SSE Streaming):**
   عند استخدام Gemini تظهر الكلمات والفقرات على الشاشة أولاً بأول أثناء معالجة الصوت دون الحاجة للانتظار حتى ينتهي التسجيل.

2. **👥 تمييز وفصل المتحدثين (Speaker Diarization):**
   يتعرف الذكاء الاصطناعي على نبرات المتحدثين ويفصل كل شخص في سطر مستقل مع تسميته بلغته المنطوقة (*المتحدث 1: ...*، *المتحدث 2: ...*).

3. **🔄 التبديل الذكي التلقائي عند استهلاك الحصة (Smart Auto-Failover):**
   في الوضع التلقائي، إذا وصل أحد نماذج Gemini إلى حد الاستخدام (خطأ 429) أو كان غير متاح، ينتقل التطبيق إلى النموذج التالي في القائمة.

4. **📲 دعم المشاركة المباشرة من واتساب وتليجرام:**
   يمكنك تحديد أي رسالة صوتية (Voice Note) في واتساب أو تليجرام واختيار "مشاركة" ثم "تفريغ الصوت" ليبدأ فوراً.

5. **🎙️ مسجل صوتي مدمج ومعاينة سريعة:**
   تسجيل الصوت مباشرة من داخل التطبيق مع مشغل صوتي مصغر للتحقق قبل التفريغ.

6. **💡 تلخيص ذكي للمحتوى (Smart AI Summary):**
   استخراج ملخص تنفيذي ونقاط رئيسية سريعة فور اكتمال التفريغ لمساعدتك في فهم المحتوى فوراً.

7. **🔒 حماية السجل بقفل الجهاز:**
   بياناتك وسجلاتك محفوظة محلياً بالكامل على جهازك، مع إمكانية قفل السجل ببصمة الإصبع أو رمز قفل الشاشة.

8. **📤 خيارات تصدير ونسخ احتياطي شاملة:**
   تصدير النصوص والملخصات بصيغ `PDF` و `TXT` المنسقة، مع نسخ احتياطي واستعادة للسجل بملف JSON (غير مشفّر، فاحفظه في مكان آمن).

9. **🌍 دعم أكثر من 12 لغة عالمية:**
   واجهة تدعم العربية، الإنجليزية، الفرنسية، الإسبانية، الألمانية، التركية، وغيرها.

---

## 🛠️ Architecture & Tech Stack

- **Platform:** Native Android (Min SDK: 26 / Android 8.0 Oreo, Target SDK: 34 / Android 14)
- **Language:** Clean Java (Java 8 bytecode compatibility)
- **Networking:** Native `HttpURLConnection` with Server-Sent Events (SSE) streaming & zero heavy third-party networking bloat
- **Design System:** Material Design 3, Dynamic Dark / AMOLED Pitch Black, Custom Animated Switches & Wavy Progress Bars
- **AI Integrations:**
  - **Google Gemini:** Multimodal Audio Ingestion (`v1beta` / `v1` SSE streams)
  - **OpenAI:** Whisper API (`/v1/audio/transcriptions`)
  - **Anthropic Claude:** Messages API (`/v1/messages`) for analytical summarization
  - **Groq Cloud:** Ultra-low-latency Whisper-Large-v3
- **Local Storage:** Android `SharedPreferences` for settings and history, with an optional screen-lock prompt for the history tab

---

## 🚀 Building & Running

### Prerequisites
1. Android SDK (Platform 34 / Build-Tools 34+)
2. Python 3.8+ (for running the automated zero-dependency build script)
3. JDK 8 or newer

### Build using `build_app.py`
The project includes a lightweight, cross-platform build script that compiles resources with `aapt2`, compiles Java with `javac`, optimizes with `d8`, zip-aligns, and signs the APK:

```bash
# Clone the repository
git clone https://github.com/ksa402/Vocalix.git
cd Vocalix

# Build and generate Vocalix.apk
python build_app.py
```

The resulting signed APK will be output as `Vocalix.apk`.

---

## 🔑 Getting an API Key

Vocalix utilizes official developer APIs. You can obtain a **100% Free** Google Gemini API key:
1. Visit [Google AI Studio](https://aistudio.google.com/app/apikey).
2. Sign in with your Google Account and click **Create API Key**.
3. Open **Vocalix Settings**, paste your key, and tap **Test Key & Verify Models**.
4. Google's free tier has daily request limits; check Google AI Studio for the current values.

---

## 💖 Support the Project / ادعم المشروع

If you find **Vocalix** helpful and appreciate its continuous open-source improvements, consider buying me a coffee to support future updates and new features! ☕

إذا أعجبك التطبيق وتود المساهمة في استمرار تطويره وإضافة المزيد من النماذج والميزات الذكية بشكل مجاني دائماً، يمكنك دعم المطور عبر الرابط:

<div align="center">

<a href="https://buymeacoffee.com/ksa402" target="_blank">
  <img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" width="220">
</a>

<br/><br/>

[![Buy Me A Coffee](https://img.shields.io/badge/buymeacoffee.com%2Fksa402-FFDD00?style=for-the-badge&logo=buy-me-a-coffee&logoColor=black)](https://buymeacoffee.com/ksa402)

</div>

---

## 📄 License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

---

<div align="center">
Developed with ❤️ by <a href="https://github.com/ksa402">ksa402</a>
</div>
