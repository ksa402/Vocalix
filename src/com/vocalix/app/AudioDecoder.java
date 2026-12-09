package com.vocalix.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decodes any audio Android can read into 16 kHz mono 16-bit PCM (and WAV), the format every
 * speech provider accepts.
 */
public class AudioDecoder {
    private static final String TAG = "AudioDecoder";
    public static final int TARGET_SAMPLE_RATE = 16000;
    public static final int TARGET_CHANNELS = 1; // Mono

    public interface DecodeCallback {
        void onProgress(String message);
        void onSuccess(File pcmFile, File wavFile, long durationMs);
        void onError(String error);
    }

    public static void copyUriToFile(Context context, Uri uri, File dest) throws Exception {
        try (InputStream is = context.getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(dest)) {
            if (is == null) throw new Exception("Cannot open audio stream from URI");
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) != -1) {
                fos.write(buf, 0, len);
            }
            fos.flush();
        }
    }

    public static void decodeToPcmAndWav(Context context, Uri audioUri, File pcmOut, File wavOut, DecodeCallback callback) {
        new Thread(() -> {
            MediaExtractor extractor = new MediaExtractor();
            try {
                callback.onProgress("جاري فحص المسار الصوتي...");
                extractor.setDataSource(context, audioUri, null);
                long durationMs = decode(extractor, pcmOut, callback);
                callback.onProgress("جاري حفظ الملف الصوتي المعالج...");
                convertPcmToWav(pcmOut, wavOut, TARGET_SAMPLE_RATE, TARGET_CHANNELS);
                callback.onSuccess(pcmOut, wavOut, durationMs);
            } catch (Exception e) {
                Log.e(TAG, "Decode error", e);
                callback.onError("خطأ في فك تشفير الصوت: " + e.getMessage());
            } finally {
                extractor.release();
            }
        }).start();
    }

    /** Synchronous: decodes a file to 16 kHz mono 16-bit little-endian PCM. Returns the duration in ms. */
    public static long decodeFileToPcm(File in, File pcmOut) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(in.getAbsolutePath());
            return decode(extractor, pcmOut, null);
        } finally {
            extractor.release();
        }
    }

    private static long decode(MediaExtractor extractor, File pcmOut, DecodeCallback callback) throws Exception {
        int track = -1;
        MediaFormat inputFormat = null;
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat f = extractor.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) {
                track = i;
                inputFormat = f;
                break;
            }
        }
        if (track < 0) throw new Exception("لم يتم العثور على مسار صوتي صالح في الملف");

        extractor.selectTrack(track);
        String mime = inputFormat.getString(MediaFormat.KEY_MIME);
        long durationUs = inputFormat.containsKey(MediaFormat.KEY_DURATION) ? inputFormat.getLong(MediaFormat.KEY_DURATION) : 0;
        if (callback != null) callback.onProgress("جاري فك تشفير الصوت (" + mime + ")...");

        // Output properties can differ from the container's: they are re-read on INFO_OUTPUT_FORMAT_CHANGED.
        int sampleRate = inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int channels = inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
        boolean floatPcm = false;

        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(pcmOut), 1 << 16)) {
            codec.configure(inputFormat, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            double pos = 0; // fractional read position for resampling, carried across buffers
            short last = 0;

            while (!outputDone) {
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(0);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        int size = buf != null ? extractor.readSampleData(buf, 0) : -1;
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }

                // Only block briefly once all input is queued; otherwise keep feeding the decoder.
                int outIdx = codec.dequeueOutputBuffer(info, inputDone ? 10000 : 1000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT;
                    continue;
                }
                if (outIdx < 0) continue;

                ByteBuffer ob = codec.getOutputBuffer(outIdx);
                if (ob != null && info.size > 0) {
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ByteBuffer le = ob.slice().order(ByteOrder.LITTLE_ENDIAN);
                    int bytesPerSample = floatPcm ? 4 : 2;
                    int frames = info.size / (bytesPerSample * Math.max(1, channels));
                    short[] mono = new short[frames];
                    for (int f = 0; f < frames; f++) {
                        float sum = 0;
                        for (int c = 0; c < channels; c++) {
                            int idx = (f * channels + c) * bytesPerSample;
                            sum += floatPcm ? le.getFloat(idx) * 32767f : le.getShort(idx);
                        }
                        float v = sum / channels;
                        mono[f] = (short) Math.max(-32768, Math.min(32767, v));
                    }

                    double ratio = (double) sampleRate / TARGET_SAMPLE_RATE;
                    byte[] outBytes = new byte[(int) (frames / ratio + 2) * 2];
                    int ob2 = 0;
                    while (pos < frames) {
                        int i0 = (int) pos;
                        short s0 = i0 == 0 && pos < 0 ? last : mono[i0];
                        short s1 = i0 + 1 < frames ? mono[i0 + 1] : s0;
                        double frac = pos - i0;
                        short s = (short) (s0 + frac * (s1 - s0));
                        if (ob2 + 1 < outBytes.length) {
                            outBytes[ob2++] = (byte) (s & 0xFF);
                            outBytes[ob2++] = (byte) ((s >> 8) & 0xFF);
                        }
                        pos += ratio;
                    }
                    pos -= frames;
                    if (frames > 0) last = mono[frames - 1];
                    out.write(outBytes, 0, ob2);
                }
                codec.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
            }
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
        }
        long ms = durationUs / 1000;
        if (ms <= 0) ms = pcmOut.length() * 1000L / (TARGET_SAMPLE_RATE * 2L);
        return ms;
    }

    /**
     * Encodes samples [startSample, endSample) of a 16 kHz mono PCM file to AAC-LC in an .m4a file
     * (32 kbps: about 1.7 MB for 7 minutes, against 13 MB as WAV).
     */
    public static void encodePcmToM4a(File pcm, long startSample, long endSample, File out) throws Exception {
        MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, TARGET_SAMPLE_RATE, 1);
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 32000);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        MediaCodec enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        android.media.MediaMuxer mux = null;
        boolean muxStarted = false;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(pcm, "r")) {
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            mux = new android.media.MediaMuxer(out.getPath(), android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int track = -1;
            raf.seek(startSample * 2);
            long remaining = (endSample - startSample) * 2;
            long fedBytes = 0;
            boolean inputDone = false;
            byte[] tmp = new byte[16384];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                if (!inputDone) {
                    int in = enc.dequeueInputBuffer(0);
                    if (in >= 0) {
                        ByteBuffer buf = enc.getInputBuffer(in);
                        int want = (int) Math.min(Math.min(buf.capacity(), tmp.length), remaining) & ~1;
                        int got = want > 0 ? raf.read(tmp, 0, want) : -1;
                        long ptsUs = fedBytes / 2 * 1000000L / TARGET_SAMPLE_RATE;
                        if (got <= 0) {
                            enc.queueInputBuffer(in, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            buf.clear();
                            buf.put(tmp, 0, got);
                            enc.queueInputBuffer(in, 0, got, ptsUs, 0);
                            fedBytes += got;
                            remaining -= got;
                        }
                    }
                }
                int outIdx = enc.dequeueOutputBuffer(info, inputDone ? 10000 : 1000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(enc.getOutputFormat());
                    mux.start();
                    muxStarted = true;
                    continue;
                }
                if (outIdx < 0) continue;
                ByteBuffer ob = enc.getOutputBuffer(outIdx);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (ob != null && info.size > 0 && muxStarted) {
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    mux.writeSampleData(track, ob, info);
                }
                enc.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        } finally {
            try { enc.stop(); } catch (Exception ignored) { }
            enc.release();
            if (mux != null) {
                try { if (muxStarted) mux.stop(); } catch (Exception ignored) { }
                mux.release();
            }
        }
        if (!muxStarted || out.length() < 1024) throw new Exception("AAC encoder produced no audio");
    }

    /** True if the file has a video track (any container Android can read). */
    public static boolean hasVideoTrack(File f) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) return true;
            }
        } catch (Exception ignored) {
        } finally {
            ex.release();
        }
        return false;
    }

    /**
     * Takes only the sound out of a video, on the device. AAC audio (MP4/MOV/3GP from phones, WhatsApp,
     * Telegram) is copied as is into an .m4a, Opus/Vorbis (WebM/MKV) into a .webm, both without re-encoding;
     * any other codec is decoded and compressed to AAC. Returns the audio file, or throws if there is no sound.
     */
    public static File extractAudioFromVideo(File video, File outDir) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(video.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) throw new Exception("الفيديو لا يحتوي على صوت");
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int container = -1;
            String ext = null;
            if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime)) {
                container = android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
                ext = "m4a";
            } else if (MediaFormat.MIMETYPE_AUDIO_OPUS.equals(mime) || MediaFormat.MIMETYPE_AUDIO_VORBIS.equals(mime)) {
                container = android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM;
                ext = "webm";
            }
            if (container >= 0) {
                File out = new File(outDir, "video_audio." + ext);
                try {
                    remux(ex, track, fmt, out, container);
                    if (out.length() > 1024) return out;
                } catch (Exception e) {
                    Log.w(TAG, "Remux failed, re-encoding: " + e.getMessage());
                }
            }
        } finally {
            ex.release();
        }
        // Other codecs: decode the sound and compress it to AAC.
        File pcm = new File(outDir, "video_audio.pcm");
        File out = new File(outDir, "video_audio.m4a");
        try {
            decodeFileToPcm(video, pcm);
            if (pcm.length() < 3200) throw new Exception("الفيديو لا يحتوي على صوت مسموع");
            encodePcmToM4a(pcm, 0, pcm.length() / 2, out);
            return out;
        } finally {
            pcm.delete();
        }
    }

    private static void remux(MediaExtractor ex, int track, MediaFormat fmt, File out, int container) throws Exception {
        ex.selectTrack(track);
        android.media.MediaMuxer mux = new android.media.MediaMuxer(out.getPath(), container);
        boolean started = false;
        try {
            int t = mux.addTrack(fmt);
            mux.start();
            started = true;
            int cap = fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 1 << 20;
            ByteBuffer buf = ByteBuffer.allocate(Math.max(cap, 64 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                buf.clear();
                int size = ex.readSampleData(buf, 0);
                if (size < 0) break;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = ex.getSampleTime();
                info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                mux.writeSampleData(t, buf, info);
                ex.advance();
            }
        } finally {
            try { if (started) mux.stop(); } catch (Exception ignored) { }
            mux.release();
        }
    }

    public static void convertPcmToWav(File pcmFile, File wavFile, int sampleRate, int channels) throws Exception {
        try (FileOutputStream wavFos = new FileOutputStream(wavFile);
             FileInputStream pcmFis = new FileInputStream(pcmFile)) {
            wavFos.write(wavHeader(pcmFile.length(), sampleRate, channels));
            byte[] buf = new byte[65536];
            int len;
            while ((len = pcmFis.read(buf)) != -1) {
                wavFos.write(buf, 0, len);
            }
            wavFos.flush();
        }
    }

    /** 44-byte RIFF/WAVE header for 16-bit PCM. */
    public static byte[] wavHeader(long pcmSize, int sampleRate, int channels) {
        long totalDataLen = pcmSize + 36;
        long byteRate = (long) sampleRate * channels * 2;
        byte[] h = new byte[44];
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        putLe32(h, 4, totalDataLen);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        h[16] = 16; // fmt chunk size
        h[20] = 1;  // PCM
        h[22] = (byte) channels;
        putLe32(h, 24, sampleRate);
        putLe32(h, 28, byteRate);
        h[32] = (byte) (channels * 2);
        h[34] = 16; // bits per sample
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        putLe32(h, 40, pcmSize);
        return h;
    }

    private static void putLe32(byte[] b, int off, long v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }
}
