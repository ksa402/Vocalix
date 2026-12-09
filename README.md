<div align="center">

# 🎙️ Vocalix AI
### Next-Gen Multilingual Audio Transcription & Intelligence Engine for Android
**Accurate Transcription • Translate to 60+ Languages • Speaker Diarization • Live Model Health Checks • Long Recordings • Biometric Privacy**

---

[![Platform](https://img.shields.io/badge/Platform-Android_8.0+_(API_26--34)-3DDC84?logo=android&logoColor=white)](https://android.com)
[![Language](https://img.shields.io/badge/Language-Java-ED8B00?logo=openjdk&logoColor=white)](https://java.com)
[![AI Engine](https://img.shields.io/badge/AI_Engine-Gemini_%7C_OpenAI_%7C_Groq-4285F4?logo=google&logoColor=white)](https://aistudio.google.com)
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

## 📥 Download / التحميل

Get the latest APK from the [**Releases page**](https://github.com/ksa402/Vocalix/releases/latest) (`Vocalix.apk`). Each release is signed with the same key, so it installs as an update over the previous version.

حمّل أحدث نسخة من [**صفحة الإصدارات**](https://github.com/ksa402/Vocalix/releases/latest) (`Vocalix.apk`). كل الإصدارات موقّعة بنفس المفتاح، فتُثبَّت تحديثاً فوق النسخة السابقة.

---

## 🇬🇧 Overview

**Vocalix AI** is a fast, privacy-first native Android app that turns voice notes, calls, lectures and meetings into clean, formatted text with an AI summary. It works with **Google Gemini**, **OpenAI** and **Groq**, the providers whose APIs accept audio, for both transcription and summaries. Audio and text are sent only to the provider you choose; history stays on your device.

Designed with **Material Design 3** and an **AMOLED true-black** theme, with no bloat and full control over your API keys and data.

### ✨ Key Features

- **🎯 Accurate or Fast transcription:**
  A *Transcription quality* setting. **Accurate** (default) lets the model think more, prefers Gemini Flash over Flash-Lite, and tells it to resolve misheard words from the conversation's context, write names and numbers correctly and keep the dialect as spoken. **Fast** answers quicker with less checking.

- **🌍 Output language (transcribe + translate):**
  Keep **Auto** to get the text in the language actually spoken, or pick one of **60+ languages** (Arabic, English, Chinese Simplified/Traditional, Cantonese, Japanese, Korean, Hindi, Urdu, Bengali, Punjabi, Spanish, Portuguese and Brazilian Portuguese, French, German, Turkish, Persian, Indonesian and many more). Any recording then comes back, transcript and summary, in that language.

- **🧠 Live model list with health checks:**
  Models are read from your own account (Gemini `models.list`, OpenAI, Groq), filtered to models that accept audio, and refreshed automatically. Each Gemini model is checked with a tiny request and marked ✅ working, 🔒 locked on your key, ⏳ out of quota today, ⚠️ busy or ❌ shut down, with a **Check models now** button. Models the provider removes are dropped and Auto mode takes over.

- **🔄 Smart Auto mode:**
  Picks the best working model for each recording: Flash-Lite for short clips in Fast mode, Flash for long recordings or Accurate mode, skipping models whose output limit is too small. A busy or rate-limited model is skipped at once for the next one, with retries on 429/5xx only where they help.

- **⏱️ Long recordings, complete:**
  Recordings over 10 minutes are cut at silent moments into ~7-minute parts, compressed to AAC and transcribed **three at a time**, then joined into one transcript. A long call takes about as long as one part, and a failed part never loses the rest.

- **⚡ Real-time streaming:**
  With Gemini, text appears as it is generated (`streamGenerateContent?alt=sse`). The screen stays where you are; it does not scroll on its own.

- **👥 Speaker diarization:**
  Every speaker on a separate line, labelled in the output language (*المتحدث 1 / المتحدث 2*, *Speaker 1 / Speaker 2*). English labels on Arabic text are corrected automatically.

- **💡 AI summary on top:**
  Concise bullet points with key points, decisions and action items, shown **above** the transcript on the home screen and in history. **Bold**, bullets and headings are rendered properly, and copying or exporting gives clean text without asterisks.

- **📊 Daily usage per model:**
  Requests per model per day, with the real daily limit and percentage once Google reports it (Groq reports it exactly). Shown quietly in Settings, under the model picker.

- **📲 Any audio or video, from anywhere:**
  Share straight from **WhatsApp**, **Telegram**, recorders or file managers, or record inside the app. `OGG/OPUS`, `MP3`, `M4A/AAC`, `WAV`, `FLAC`, `WEBM`, `AIFF`; formats no provider accepts (`AMR`, `3GP`) are converted to WAV on the device. Large files go through the Gemini Files API.
  **Videos too** (`MP4`, `MOV`, `MKV`, `WEBM`, `3GP`, `AVI` ...): only the sound is taken out on the phone (copied without re-encoding when possible) and sent; the picture never leaves your device.

- **🔒 Local-first privacy:**
  History is stored only on your device, optionally locked behind the device screen lock (fingerprint, face or PIN). The API key is sent in a request header, never in the URL.

- **💾 Export & backup:**
  Export transcripts and summaries to `PDF` and `TXT`. Back up and restore history as a JSON file (not encrypted, so keep it somewhere safe).

- **🌐 13 interface languages:**
  Arabic, English, Spanish, French, German, Portuguese, Russian, Turkish, Persian, Urdu, Chinese, Japanese and Korean.

- **🔋 Screen-off processing:**
  Optional progress notification and a wake lock (up to 10 minutes) so a job can continue while the screen is off. The app does not run a foreground service, so Android may still stop it in the background.

> ℹ️ *Transcription and translation are done by AI, so they may not be 100% accurate. Results depend on the model used and on how clear the audio is (background noise, overlapping voices, recording quality).*

---

## 🇸🇦 نظرة عامة عن التطبيق

**Vocalix AI** تطبيق أندرويد سريع يحافظ على خصوصيتك، يحوّل الرسائل الصوتية والمكالمات والمحاضرات والاجتماعات إلى نص منسّق مع ملخص ذكي. يعمل مع **Google Gemini** و**OpenAI** و**Groq**، وهي المزودات التي تستقبل الصوت، للتفريغ والتلخيص معاً. يُرسَل الصوت والنص فقط إلى المزوّد الذي تختاره، ويبقى السجل على جهازك.

واجهة **Material 3** مع وضع داكن حقيقي **(AMOLED)**، بدون إضافات مزعجة، وتحكم كامل بمفاتيحك وبياناتك.

### 🌟 أبرز المميزات

1. **🎯 تفريغ دقيق أو سريع:**
   خيار «دقة التفريغ» في الإعدادات. **دقيق** (الافتراضي): النموذج يفكر أكثر، ويفضّل Flash على Flash-Lite، ويصحح الكلمات اللي سمعها غلط حسب سياق الكلام، ويكتب الأسماء والأرقام صح، ويحافظ على اللهجة. **سريع**: نتيجة أسرع بتدقيق أقل.

2. **🌍 لغة النص الناتج (تفريغ + ترجمة):**
   خلّه على **تلقائي** ليطلع النص بلغة الكلام نفسها، أو اختر واحدة من **أكثر من 60 لغة** (العربية، الإنجليزية، الصينية المبسطة والتقليدية، الكانتونية، اليابانية، الكورية، الهندية، الأردية، البنغالية، البنجابية، الإسبانية، البرتغالية والبرازيلية، الفرنسية، الألمانية، التركية، الفارسية، الإندونيسية وغيرها)، وأي مقطع يرجع نصه وملخصه بهذه اللغة.

3. **🧠 قائمة نماذج حيّة مع فحص لكل نموذج:**
   النماذج تُجلب من حسابك مباشرة وتُعرض فقط التي تقبل الصوت، وتتحدث تلقائياً. كل نموذج Gemini يُفحص بطلب صغير ويظهر بجانبه: ✅ يعمل، 🔒 مقفل على مفتاحك، ⏳ انتهت حصة اليوم، ⚠️ مشغول، ❌ متوقف، مع زر **فحص النماذج الآن**. النموذج الذي يحذفه المزود يختفي ويتحول الاختيار للوضع التلقائي.

4. **🔄 وضع تلقائي ذكي:**
   يختار أفضل نموذج يعمل لكل مقطع: Flash-Lite للمقاطع القصيرة في الوضع السريع، وFlash للتسجيلات الطويلة أو الوضع الدقيق، ويتجاوز النماذج التي لا يكفي حدها لطول النص. إذا كان النموذج مشغولاً أو وصل حده ينتقل فوراً للتالي.

5. **⏱️ التسجيلات الطويلة تُفرَّغ كاملة:**
   التسجيل الأطول من 10 دقائق يُقسَّم عند لحظات الصمت إلى أجزاء (حوالي 7 دقائق)، تُضغط وتُفرَّغ **3 أجزاء معاً** ثم تُدمج في نص واحد. المكالمة الطويلة تأخذ تقريباً وقت جزء واحد، وفشل جزء لا يضيّع الباقي.

6. **⚡ النص يظهر مباشرة:**
   مع Gemini تظهر الكلمات أولاً بأول أثناء المعالجة، والشاشة تبقى في مكانها ولا تنزل وحدها.

7. **👥 فصل المتحدثين:**
   كل متحدث في سطر مستقل بتسمية بلغة النص (*المتحدث 1: ...*، *المتحدث 2: ...*)، وتُصحَّح تلقائياً أي تسمية إنجليزية تظهر في نص عربي.

8. **💡 ملخص ذكي فوق النص:**
   نقاط مختصرة بالأفكار الرئيسية والقرارات والمهام، يظهر **فوق** النص المفرغ في الرئيسية والسجل. الخط العريض والنقاط والعناوين تظهر منسقة، والنسخ والتصدير بدون نجوم.

9. **📊 استهلاكك اليومي لكل نموذج:**
   عدد طلباتك اليوم لكل نموذج، والحد اليومي الحقيقي ونسبته متى ما أعلنته Google (ومن Groq بدقة)، ويظهر بهدوء في الإعدادات تحت اختيار النموذج.

10. **📲 أي ملف صوتي أو فيديو ومن أي مكان:**
    شارك مباشرة من واتساب وتليجرام ومسجلات الصوت ومدير الملفات، أو سجّل من داخل التطبيق. يدعم `OGG/OPUS` و`MP3` و`M4A/AAC` و`WAV` و`FLAC` و`WEBM` و`AIFF`، والصيغ التي لا يقبلها المزودون (`AMR` و`3GP`) تُحوَّل على الجهاز تلقائياً.
    **والفيديو أيضاً** (`MP4` و`MOV` و`MKV` و`WEBM` و`3GP` و`AVI` وغيرها): يُستخرج الصوت فقط على جوالك (بدون إعادة ترميز متى أمكن) ويُرسل وحده، والصورة لا تغادر جهازك أبداً.

11. **🔒 خصوصية وحماية:**
    السجل محفوظ على جهازك فقط، ويمكن قفله ببصمة الإصبع أو قفل الشاشة. مفتاح API يُرسل في ترويسة الطلب وليس في الرابط.

12. **📤 تصدير ونسخ احتياطي:**
    تصدير النص والملخص بصيغ `PDF` و`TXT`، ونسخ احتياطي واستعادة للسجل بملف JSON (غير مشفّر، فاحفظه في مكان آمن).

13. **🌐 الواجهة بـ 13 لغة:**
    العربية، الإنجليزية، الإسبانية، الفرنسية، الألمانية، البرتغالية، الروسية، التركية، الفارسية، الأردية، الصينية، اليابانية، الكورية.

> ℹ️ *التفريغ والترجمة يتمان بالذكاء الاصطناعي، لذا قد لا تكون النتيجة دقيقة 100%. تعتمد الدقة على النموذج المستخدم ووضوح الصوت وجودته (الضوضاء، تداخل الأصوات، جودة التسجيل).*

---

## 🛠️ Architecture & Tech Stack

- **Platform:** Native Android (Min SDK 26 / Android 8.0, Target SDK 34 / Android 14)
- **Language:** Java (Java 8 source level), no third-party libraries
- **Networking:** `HttpURLConnection` with SSE streaming, header-based API keys, retries with backoff that honour `retryDelay` / `Retry-After`
- **Audio:** `MediaExtractor` / `MediaCodec` decoding to 16 kHz mono, silence-aware splitting, AAC encoding with `MediaMuxer` for long recordings
- **Design System:** Material Design 3, Dark / AMOLED Pitch Black, custom animated switches and wavy progress bars
- **AI Integrations:**
  - **Google Gemini:** `generateContent` / `streamGenerateContent` (SSE) with inline audio or the Files API (resumable upload), per-generation thinking settings, `models.list` with paging
  - **OpenAI:** `/v1/audio/transcriptions` (Whisper and `*-transcribe` models), chat models for summaries and translation
  - **Groq:** Whisper Large v3 / Turbo transcription, chat models for summaries and translation
- **Local Storage:** `SharedPreferences` for settings, history, model lists, model health and daily usage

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
3. Open **Vocalix Settings**, paste your key, and tap **Test Key & Verify Models**: every model is checked and marked working, locked, or out of quota.
4. Google's free tier has daily request limits that differ per model. Vocalix shows your usage per model in Settings, and Auto mode moves to another model when one runs out.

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
