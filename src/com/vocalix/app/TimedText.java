package com.vocalix.app;

import android.text.SpannableStringBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transcript text that may carry time markers such as "[01:23]" or "[1:02:03]" before sentences.
 * The markers are removed from what the user sees; their positions become segments, so playback can
 * highlight the sentence being spoken and a tap on a sentence can seek the audio to it.
 */
public final class TimedText {
    /** Text to display (Markdown rendered, markers removed). */
    public final CharSequence text;
    /** Start offset in {@link #text} of each segment, ascending. */
    public final int[] offsets;
    /** Start time of each segment in milliseconds. */
    public final long[] timesMs;

    static final Pattern MARK = Pattern.compile("\\[(?:(\\d{1,2}):)?(\\d{1,3}):(\\d{2})(?:[.,]\\d+)?\\]\\s?");

    private TimedText(CharSequence text, int[] offsets, long[] timesMs) {
        this.text = text;
        this.offsets = offsets;
        this.timesMs = timesMs;
    }

    public static TimedText build(String raw) {
        SpannableStringBuilder sb = new SpannableStringBuilder(MarkdownText.render(raw == null ? "" : raw));
        Matcher m = MARK.matcher(sb.toString());
        List<int[]> spans = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        while (m.find()) {
            long h = m.group(1) != null ? Long.parseLong(m.group(1)) : 0;
            long min = Long.parseLong(m.group(2));
            long sec = Long.parseLong(m.group(3));
            spans.add(new int[]{m.start(), m.end()});
            times.add(((h * 60 + min) * 60 + sec) * 1000);
        }
        int[] offsets = new int[spans.size()];
        long[] t = new long[spans.size()];
        int removed = 0;
        for (int i = 0; i < spans.size(); i++) {
            int s = spans.get(i)[0] - removed, e = spans.get(i)[1] - removed;
            sb.delete(s, e);
            removed += e - s;
            offsets[i] = s;
            t[i] = times.get(i);
        }
        return new TimedText(sb, offsets, t);
    }

    /** Raw text without time markers (for summaries, search, export). */
    public static String strip(String raw) {
        return raw == null ? "" : MARK.matcher(raw).replaceAll("");
    }

    public boolean hasTimes() {
        return offsets.length > 0;
    }

    /** Segment index containing a character offset, or -1. */
    public int segmentAtOffset(int offset) {
        int idx = -1;
        for (int i = 0; i < offsets.length; i++) {
            if (offsets[i] <= offset) idx = i;
            else break;
        }
        return idx;
    }

    /** Segment being spoken at a playback position, or -1 before the first one. */
    public int segmentAtTime(long ms) {
        int idx = -1;
        for (int i = 0; i < timesMs.length; i++) {
            if (timesMs[i] <= ms) idx = i;
        }
        return idx;
    }

    /** Character range [start, end) of a segment in {@link #text}. */
    public int[] segmentRange(int i) {
        int start = offsets[i];
        int end = i + 1 < offsets.length ? offsets[i + 1] : text.length();
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        return new int[]{start, end};
    }

    /** Adds {@code offsetSec} to every marker (used to join parts of a long recording). */
    public static String shift(String raw, long offsetSec) {
        if (raw == null || offsetSec <= 0) return raw;
        Matcher m = MARK.matcher(raw);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            long h = m.group(1) != null ? Long.parseLong(m.group(1)) : 0;
            long total = (h * 60 + Long.parseLong(m.group(2))) * 60 + Long.parseLong(m.group(3)) + offsetSec;
            m.appendReplacement(out, Matcher.quoteReplacement(format(total) + " "));
        }
        m.appendTail(out);
        return out.toString();
    }

    public static String format(long totalSec) {
        long h = totalSec / 3600, mi = (totalSec % 3600) / 60, s = totalSec % 60;
        return h > 0 ? String.format(Locale.US, "[%d:%02d:%02d]", h, mi, s) : String.format(Locale.US, "[%02d:%02d]", mi, s);
    }
}
