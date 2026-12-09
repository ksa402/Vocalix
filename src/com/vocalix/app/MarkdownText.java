package com.vocalix.app;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shows the light Markdown that AI models write (**bold**, *italic*, # headings, "* " bullets)
 * as real formatting instead of raw asterisks. {@link #plain} gives the same text without markers,
 * character for character equal to the rendered text, for copying, sharing, export and search.
 */
public final class MarkdownText {
    private MarkdownText() {
    }

    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[*+\\-•]\\s+(.*)$");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*|__(.+?)__");
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*(?![\\s*])(.+?)(?<![\\s*])\\*(?![*\\w])");

    public static CharSequence render(String text) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        if (text == null || text.isEmpty()) return out;
        String[] lines = text.split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            boolean heading = false;
            Matcher h = HEADING.matcher(line);
            if (h.matches()) {
                line = h.group(1);
                heading = true;
            } else {
                Matcher b = BULLET.matcher(line);
                if (b.matches() && !b.group(2).trim().isEmpty() && !line.trim().startsWith("**")) {
                    line = b.group(1) + "• " + b.group(2);
                }
            }
            int lineStart = out.length();
            appendInline(out, line);
            if (heading && out.length() > lineStart) {
                out.setSpan(new StyleSpan(Typeface.BOLD), lineStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new RelativeSizeSpan(1.08f), lineStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (li < lines.length - 1) out.append('\n');
        }
        return out;
    }

    /** The rendered text without any formatting markers. */
    public static String plain(String text) {
        return text == null ? "" : render(text).toString();
    }

    private static void appendInline(SpannableStringBuilder out, String line) {
        Matcher m = BOLD.matcher(line);
        int pos = 0;
        while (m.find()) {
            appendItalic(out, line.substring(pos, m.start()));
            String inner = m.group(1) != null ? m.group(1) : m.group(2);
            int s = out.length();
            appendItalic(out, inner);
            out.setSpan(new StyleSpan(Typeface.BOLD), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            pos = m.end();
        }
        appendItalic(out, line.substring(pos));
    }

    private static void appendItalic(SpannableStringBuilder out, String part) {
        Matcher m = ITALIC.matcher(part);
        int pos = 0;
        while (m.find()) {
            out.append(part, pos, m.start());
            int s = out.length();
            out.append(m.group(1));
            out.setSpan(new StyleSpan(Typeface.ITALIC), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            pos = m.end();
        }
        out.append(part, pos, part.length());
    }
}
