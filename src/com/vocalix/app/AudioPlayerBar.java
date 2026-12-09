package com.vocalix.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * Player for the recording behind a transcript, in two forms:
 * <ul>
 *   <li>a card above the text: title and speed, a full-width seek bar with both times under it, and centred
 *   controls (previous sentence, back 5 s, play/pause, forward 5 s, next sentence);</li>
 *   <li>a floating mini bar above the bottom navigation while the card is scrolled out of view.</li>
 * </ul>
 * Transport controls and the seek bar always run left to right, as media controls do in RTL apps too.
 * With a {@link TimedText} attached, the sentence being spoken is highlighted and a tap on a sentence seeks to it.
 */
public class AudioPlayerBar {
    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.75f};

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int colorPrimary, colorOnPrimary, colorText, colorTextSecondary;

    // Main card
    private final LinearLayout root;
    private final SeekBar seek;
    private final TextView tvPos, tvDur, tvSpeed;
    private final ImageView btnPlay;
    private final View btnPrevSeg, btnNextSeg;

    // Floating mini bar
    private LinearLayout mini;
    private ProgressBar miniProgress;
    private ImageView miniPlay;
    private TextView miniTime;
    private TextView miniSpeed;
    private View miniPrevSeg, miniNextSeg;
    private View miniBottomAnchor;
    private android.widget.ScrollView pageScroll;
    private int pageScrollBasePad = -1;
    /** Last time the user touched the page; following pauses for a moment after that. */
    private long lastUserScroll = 0;
    private static final long FOLLOW_PAUSE_MS = 4000;
    private final android.view.ViewTreeObserver.OnScrollChangedListener scrollListener = this::updateMiniVisibility;
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::updateMiniVisibility;

    private MediaPlayer player;
    private File source;
    private boolean prepared;
    private boolean userSeeking;
    private int speedIndex = 0;

    private TextView textView;
    private TimedText timed;
    private int highlighted = -1;
    private final BackgroundColorSpan highlight;

    public AudioPlayerBar(Context context) {
        this.context = context;
        colorPrimary = context.getColor(R.color.color_primary);
        colorOnPrimary = context.getColor(R.color.color_on_primary);
        colorText = context.getColor(R.color.text_primary);
        colorTextSecondary = context.getColor(R.color.text_secondary);
        highlight = new BackgroundColorSpan((colorPrimary & 0x00FFFFFF) | 0x38000000);

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(10));
        root.setBackground(cardBackground(20, false));
        LinearLayout.LayoutParams rootLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootLp.bottomMargin = dp(12);
        root.setLayoutParams(rootLp);
        root.setVisibility(View.GONE);

        // Header: title, speed chip
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText(R.string.player_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setTextColor(colorTextSecondary);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvSpeed = speedChip();
        header.addView(tvSpeed, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(header);

        // Seek bar, full width, left to right
        seek = new SeekBar(context);
        seek.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        seek.setProgressTintList(ColorStateList.valueOf(colorPrimary));
        seek.setThumbTintList(ColorStateList.valueOf(colorPrimary));
        seek.setPadding(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        seekLp.topMargin = dp(6);
        root.addView(seek, seekLp);

        // Times under the bar: elapsed at the start, total at the end
        LinearLayout times = ltrRow();
        tvPos = smallText("0:00");
        tvDur = smallText("0:00");
        tvDur.setGravity(Gravity.END);
        times.addView(tvPos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(tvDur, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.setPadding(dp(4), 0, dp(4), 0);
        root.addView(times);

        // Controls, centred
        LinearLayout controls = ltrRow();
        controls.setGravity(Gravity.CENTER);
        btnPrevSeg = iconButton(R.drawable.ic_skip_prev, 44, 24, "Previous sentence", v -> jumpSegment(-1));
        View back5 = skipButton(false, 48, v -> skip(-5000));
        btnPlay = playButton(56);
        View fwd5 = skipButton(true, 48, v -> skip(5000));
        btnNextSeg = iconButton(R.drawable.ic_skip_next, 44, 24, "Next sentence", v -> jumpSegment(1));
        controls.addView(btnPrevSeg);
        controls.addView(back5);
        controls.addView(btnPlay);
        controls.addView(fwd5);
        controls.addView(btnNextSeg);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(4);
        root.addView(controls, cLp);
        setGap(back5, 10);
        setGap(fwd5, 10);
        setGap(btnPlay, 6);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) tvPos.setText(time(p));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                seekTo(s.getProgress(), false);
            }
        });
        updateSegmentButtons();
    }

    public View getView() {
        return root;
    }

    public boolean isLoaded() {
        return prepared && player != null;
    }

    /** Places the card just above {@code anchor} in the anchor's parent. */
    public void attachAbove(View anchor) {
        if (root.getParent() != null || anchor == null || !(anchor.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) anchor.getParent();
        parent.addView(root, parent.indexOfChild(anchor));
    }

    /** Loads a recording; hides the player if the file is missing or unplayable. */
    public void setSource(File file) {
        if (file != null && file.equals(source) && prepared) {
            root.setVisibility(View.VISIBLE);
            updateMiniVisibility();
            return;
        }
        releasePlayer();
        source = file;
        if (file == null || !file.exists() || file.length() == 0) {
            root.setVisibility(View.GONE);
            updateMiniVisibility();
            return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                setPlayingIcon(false);
                handler.removeCallbacks(tick);
                showPosition(player.getDuration());
            });
            player.prepare();
            prepared = true;
            seek.setMax(player.getDuration());
            if (miniProgress != null) miniProgress.setMax(player.getDuration());
            showPosition(0);
            root.setVisibility(View.VISIBLE);
        } catch (Exception e) {
            releasePlayer();
            root.setVisibility(View.GONE);
        }
        updateMiniVisibility();
    }

    /** Connects the transcript: highlight while playing, tap a sentence to seek. */
    public void setTimedText(TextView tv, TimedText tt) {
        clearHighlight();
        textView = tv;
        timed = tt;
        highlighted = -1;
        updateSegmentButtons();
        if (tv == null) return;
        final float[] down = new float[2];
        tv.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                down[0] = ev.getX();
                down[1] = ev.getY();
            } else if (ev.getAction() == MotionEvent.ACTION_UP && prepared && timed != null && timed.hasTimes()
                    && Math.abs(ev.getX() - down[0]) < dp(10) && Math.abs(ev.getY() - down[1]) < dp(10)) {
                int off = ((TextView) v).getOffsetForPosition(ev.getX(), ev.getY());
                int seg = timed.segmentAtOffset(off);
                if (seg >= 0) seekTo((int) timed.timesMs[seg], true);
            }
            return false; // keep normal text selection and editing
        });
        updateHighlight(prepared && player != null ? player.getCurrentPosition() : -1, false);
    }

    public void pause() {
        if (player != null && prepared && player.isPlaying()) player.pause();
        setPlayingIcon(false);
        handler.removeCallbacks(tick);
    }

    public void release() {
        clearHighlight();
        releasePlayer();
        source = null;
        root.setVisibility(View.GONE);
        updateMiniVisibility();
    }

    // ------------------------------------------------------------------
    // Floating mini bar
    // ------------------------------------------------------------------

    /**
     * Adds the floating mini bar at the bottom of the screen, just above {@code bottomAnchor} (the bottom
     * navigation), or at the very bottom when null. It shows only while the card is out of view.
     */
    public void enableMiniBar(Activity activity, View bottomAnchor) {
        if (mini != null) return;
        miniBottomAnchor = bottomAnchor;

        mini = new LinearLayout(context);
        mini.setOrientation(LinearLayout.VERTICAL);
        mini.setBackground(cardBackground(22, true));
        mini.setElevation(dp(8));
        mini.setClipToOutline(true);
        mini.setClickable(true); // taps on the bar must not reach the page below
        mini.setVisibility(View.GONE);

        miniProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setProgressTintList(ColorStateList.valueOf(colorPrimary));
        miniProgress.setProgressBackgroundTintList(ColorStateList.valueOf((colorPrimary & 0x00FFFFFF) | 0x26000000));
        miniProgress.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        mini.addView(miniProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        LinearLayout row = ltrRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        miniPlay = playButton(42);
        miniTime = smallText("0:00");
        miniTime.setPadding(dp(10), 0, dp(4), 0);
        miniSpeed = speedChip();
        miniPrevSeg = iconButton(R.drawable.ic_skip_prev, 40, 22, "Previous sentence", v -> jumpSegment(-1));
        View back = skipButton(false, 42, v -> skip(-5000));
        View fwd = skipButton(true, 42, v -> skip(5000));
        miniNextSeg = iconButton(R.drawable.ic_skip_next, 40, 22, "Next sentence", v -> jumpSegment(1));
        row.addView(miniPlay);
        row.addView(miniTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(miniSpeed, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(miniPrevSeg);
        row.addView(back);
        row.addView(fwd);
        row.addView(miniNextSeg);
        mini.addView(row);
        updateSpeedLabels();

        FrameLayout content = activity.findViewById(android.R.id.content);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        lp.bottomMargin = dp(10);
        content.addView(mini, lp);

        root.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        root.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        if (prepared && player != null) {
            miniProgress.setMax(player.getDuration());
            showPosition(player.getCurrentPosition());
        }
        updateSegmentButtons();
        updateMiniVisibility();
        setPlayingIcon(prepared && player != null && player.isPlaying());
    }

    /** Visible only while a recording is loaded, its page is showing, and the card is off screen. */
    private void updateMiniVisibility() {
        if (mini == null) return;
        boolean loaded = prepared && root.getVisibility() == View.VISIBLE;
        View page = (View) root.getParent();
        boolean pageShown = page != null && page.isShown();
        Rect r = new Rect();
        boolean cardOnScreen = root.isShown() && root.getGlobalVisibleRect(r) && r.height() >= root.getHeight() / 2;
        boolean show = loaded && pageShown && !cardOnScreen;
        if (show && mini.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mini.getLayoutParams();
            int want = (miniBottomAnchor != null && miniBottomAnchor.isShown() ? miniBottomAnchor.getHeight() : 0) + dp(10);
            if (lp.bottomMargin != want) {
                lp.bottomMargin = want;
                mini.setLayoutParams(lp);
            }
        }
        int vis = show ? View.VISIBLE : View.GONE;
        if (mini.getVisibility() != vis) mini.setVisibility(vis);
        reservePageSpace(show);
    }

    /** While the mini bar is up, the page gets extra bottom space so its last buttons are not covered. */
    private android.widget.ScrollView findPageScroll() {
        if (pageScroll == null) {
            View v = root;
            while (v != null && !(v instanceof android.widget.ScrollView)) {
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
            if (v == null) return null;
            pageScroll = (android.widget.ScrollView) v;
            View child = pageScroll.getChildCount() > 0 ? pageScroll.getChildAt(0) : null;
            if (child != null) pageScrollBasePad = child.getPaddingBottom();
            pageScroll.setOnTouchListener((sv, ev) -> {
                lastUserScroll = System.currentTimeMillis();
                return false;
            });
        }
        return pageScroll;
    }

    private void reservePageSpace(boolean show) {
        if (findPageScroll() == null) return;
        View child = pageScroll.getChildCount() > 0 ? pageScroll.getChildAt(0) : null;
        if (child == null || pageScrollBasePad < 0) return;
        int want = pageScrollBasePad + (show ? dp(80) : 0);
        if (child.getPaddingBottom() != want) {
            child.setPadding(child.getPaddingLeft(), child.getPaddingTop(), child.getPaddingRight(), want);
        }
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    private void togglePlay() {
        if (player == null || !prepared) return;
        if (player.isPlaying()) {
            pause();
        } else {
            if (player.getCurrentPosition() >= player.getDuration() - 200) player.seekTo(0);
            player.start();
            applySpeed();
            setPlayingIcon(true);
            handler.post(tick);
        }
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        updateSpeedLabels();
        if (player != null && prepared && player.isPlaying()) applySpeed();
    }

    private void updateSpeedLabels() {
        float sp = SPEEDS[speedIndex];
        String label = (sp == (int) sp ? String.valueOf((int) sp) : String.valueOf(sp)) + "×";
        tvSpeed.setText(label);
        if (miniSpeed != null) miniSpeed.setText(label);
    }

    /** Speed is applied only while playing: setting it on a paused player would start playback. */
    private void applySpeed() {
        try {
            PlaybackParams pp = player.getPlaybackParams();
            pp.setSpeed(SPEEDS[speedIndex]);
            player.setPlaybackParams(pp);
        } catch (Exception ignored) {
        }
    }

    private void skip(int deltaMs) {
        if (player == null || !prepared) return;
        seekTo(player.getCurrentPosition() + deltaMs, false);
    }

    /** Next / previous sentence; "previous" first returns to the start of the current one if well into it. */
    private void jumpSegment(int dir) {
        if (player == null || !prepared || timed == null || !timed.hasTimes()) return;
        long pos = player.getCurrentPosition();
        int seg = timed.segmentAtTime(pos);
        int target;
        if (dir > 0) {
            target = Math.min(seg + 1, timed.timesMs.length - 1);
        } else {
            target = seg >= 0 && pos - timed.timesMs[seg] > 2000 ? seg : Math.max(0, seg - 1);
        }
        if (target < 0) return;
        seekTo((int) timed.timesMs[target], true);
    }

    private void seekTo(int ms, boolean play) {
        if (player == null || !prepared) return;
        int target = Math.max(0, Math.min(ms, player.getDuration()));
        player.seekTo(target);
        showPosition(target);
        if (play && !player.isPlaying()) {
            player.start();
            applySpeed();
            setPlayingIcon(true);
            handler.post(tick);
        }
        updateHighlight(target, true);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (player == null || !prepared) return;
            int pos = player.getCurrentPosition();
            if (!userSeeking) showPosition(pos);
            updateHighlight(pos, player.isPlaying());
            if (player.isPlaying()) handler.postDelayed(this, 200);
        }
    };

    private void showPosition(int pos) {
        int dur = player != null && prepared ? player.getDuration() : 0;
        seek.setProgress(pos);
        tvPos.setText(time(pos));
        tvDur.setText(time(dur));
        if (miniProgress != null) miniProgress.setProgress(pos);
        if (miniTime != null) miniTime.setText(time(pos) + " / " + time(dur));
    }

    private void setPlayingIcon(boolean playing) {
        int res = playing ? R.drawable.ic_pause : R.drawable.ic_play;
        btnPlay.setImageResource(res);
        btnPlay.setContentDescription(playing ? "Pause" : "Play");
        if (miniPlay != null) {
            miniPlay.setImageResource(res);
            miniPlay.setContentDescription(playing ? "Pause" : "Play");
        }
    }

    private void updateSegmentButtons() {
        int vis = timed != null && timed.hasTimes() ? View.VISIBLE : View.GONE;
        btnPrevSeg.setVisibility(vis);
        btnNextSeg.setVisibility(vis);
        if (miniPrevSeg != null) miniPrevSeg.setVisibility(vis);
        if (miniNextSeg != null) miniNextSeg.setVisibility(vis);
    }

    // ------------------------------------------------------------------
    // Follow-along highlight
    // ------------------------------------------------------------------

    private void updateHighlight(long posMs, boolean follow) {
        if (textView == null || timed == null || !timed.hasTimes() || posMs < 0) return;
        int seg = timed.segmentAtTime(posMs);
        if (seg == highlighted) return;
        CharSequence cs = textView.getText();
        if (!(cs instanceof Spannable)) return;
        Spannable sp = (Spannable) cs;
        sp.removeSpan(highlight);
        highlighted = seg;
        if (seg < 0) return;
        int[] r = timed.segmentRange(seg);
        if (r[1] > sp.length() || r[0] >= r[1]) return;
        sp.setSpan(highlight, r[0], r[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (follow) bringIntoView(r[0]);
    }

    /**
     * Keeps the sentence being spoken in the middle of the screen with a smooth scroll. If the user has just
     * scrolled the page themselves, following waits a few seconds so it never fights them.
     */
    private void bringIntoView(int offset) {
        Layout layout = textView.getLayout();
        if (layout == null) return;
        if (System.currentTimeMillis() - lastUserScroll < FOLLOW_PAUSE_MS) return;
        int line = layout.getLineForOffset(offset);
        int top = layout.getLineTop(line) + textView.getTotalPaddingTop();
        int bottom = layout.getLineBottom(line) + textView.getTotalPaddingTop();
        android.widget.ScrollView sv = findPageScroll();
        if (sv == null || sv.getChildCount() == 0) {
            textView.requestRectangleOnScreen(new Rect(0, top, textView.getWidth(), bottom), false);
            return;
        }
        Rect r = new Rect(0, top, textView.getWidth(), bottom);
        sv.offsetDescendantRectToMyCoords(textView, r);
        int maxScroll = Math.max(0, sv.getChildAt(0).getHeight() - sv.getHeight());
        int target = Math.max(0, Math.min(maxScroll, r.centerY() - sv.getHeight() / 2));
        if (Math.abs(target - sv.getScrollY()) > dp(8)) sv.smoothScrollTo(0, target);
    }

    private void clearHighlight() {
        if (textView != null && textView.getText() instanceof Spannable) {
            ((Spannable) textView.getText()).removeSpan(highlight);
        }
        highlighted = -1;
    }

    private void releasePlayer() {
        handler.removeCallbacks(tick);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) { }
        }
        player = null;
        prepared = false;
        setPlayingIcon(false);
    }

    // ------------------------------------------------------------------
    // View helpers
    // ------------------------------------------------------------------

    private LinearLayout ltrRow() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        return row;
    }

    private TextView smallText(String s) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextColor(colorTextSecondary);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    /** Playback speed chip: 1× → 1.25× → 1.5× → 2× → 0.75×. */
    private TextView speedChip() {
        TextView t = new TextView(context);
        t.setText("1×");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextColor(colorPrimary);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(46));
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(14));
        g.setColor((colorPrimary & 0x00FFFFFF) | 0x1F000000);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf((colorPrimary & 0x00FFFFFF) | 0x33000000), g, null));
        t.setContentDescription("Playback speed");
        t.setOnClickListener(v -> cycleSpeed());
        return t;
    }

    private Drawable borderlessRipple() {
        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        return context.getDrawable(tv.resourceId);
    }

    private ImageView iconButton(int icon, int sizeDp, int iconDp, String desc, View.OnClickListener l) {
        ImageView b = new ImageView(context);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(colorText));
        int pad = dp((sizeDp - iconDp) / 2);
        b.setPadding(pad, pad, pad, pad);
        b.setBackground(borderlessRipple());
        b.setContentDescription(desc);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return b;
    }

    /** Circular-arrow icon with a small "5" in its centre: back (counter-clockwise) or forward (mirrored). */
    private View skipButton(boolean forward, int sizeDp, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(context);
        f.setBackground(borderlessRipple());
        f.setContentDescription(forward ? "Forward 5 seconds" : "Back 5 seconds");
        f.setOnClickListener(l);
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_replay);
        icon.setImageTintList(ColorStateList.valueOf(colorText));
        if (forward) icon.setScaleX(-1f);
        int ic = dp(sizeDp - 16);
        f.addView(icon, new FrameLayout.LayoutParams(ic, ic, Gravity.CENTER));
        TextView five = new TextView(context);
        five.setText("5");
        five.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        five.setTextColor(colorText);
        five.setTypeface(five.getTypeface(), android.graphics.Typeface.BOLD);
        five.setIncludeFontPadding(false);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        flp.topMargin = dp(2);
        f.addView(five, flp);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return f;
    }

    /** Filled circular play/pause button in the primary colour. */
    private ImageView playButton(int sizeDp) {
        ImageView b = new ImageView(context);
        b.setImageResource(R.drawable.ic_play);
        b.setImageTintList(ColorStateList.valueOf(colorOnPrimary));
        int pad = dp(sizeDp / 4);
        b.setPadding(pad, pad, pad, pad);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(colorPrimary);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), circle, null));
        b.setElevation(dp(2));
        b.setContentDescription("Play");
        b.setOnClickListener(v -> togglePlay());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return b;
    }

    /**
     * Card surface in the current theme: pure black with a hairline border in AMOLED mode, otherwise the
     * theme's surface colours (light and dark), so icons and text always contrast with it.
     */
    private Drawable cardBackground(int radiusDp, boolean raised) {
        if (AmoledThemeHelper.isAmoled(context)) return AmoledThemeHelper.createCardDrawable(context, radiusDp);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radiusDp));
        g.setColor(context.getColor(raised ? R.color.bg_surface_container_high : R.color.bg_surface_container));
        g.setStroke(Math.max(1, dp(1) / 2 + 1), context.getColor(R.color.outline_variant));
        return g;
    }

    private void setGap(View v, int dpGap) {
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.leftMargin = dp(dpGap);
            lp.rightMargin = dp(dpGap);
            v.setLayoutParams(lp);
        }
    }

    private static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private int dp(int v) {
        return (int) (v * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
