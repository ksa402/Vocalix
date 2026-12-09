package com.vocalix.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.media.MediaPlayer;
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
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * A compact player for the recording behind a transcript: play/pause, seek bar and time.
 * With a {@link TimedText} attached, the sentence being spoken is highlighted (and kept on screen while
 * playing), and tapping a sentence in the text jumps the audio to it.
 */
public class AudioPlayerBar {
    private final Context context;
    private final LinearLayout root;
    private final ImageButton btnPlay;
    private final SeekBar seek;
    private final TextView tvTime;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaPlayer player;
    private File source;
    private boolean prepared;
    private boolean userSeeking;

    private TextView textView;
    private TimedText timed;
    private int highlighted = -1;
    private final BackgroundColorSpan highlight;

    // Floating mini player, shown while the main bar is scrolled out of view.
    private LinearLayout mini;
    private ImageButton miniPlay;
    private TextView miniTime;
    private TextView miniPrevSeg;
    private TextView miniNextSeg;
    private View miniBottomAnchor;
    private android.widget.ScrollView pageScroll;
    private int pageScrollBasePad = -1;
    private final android.view.ViewTreeObserver.OnScrollChangedListener scrollListener = this::updateMiniVisibility;
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::updateMiniVisibility;

    public AudioPlayerBar(Context context) {
        this.context = context;
        boolean dark = AmoledThemeHelper.isAmoled(context)
                || (context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        highlight = new BackgroundColorSpan(dark ? 0x553D8BFF : 0x33206BFF);

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(8);
        root.setPadding(pad, pad / 2, pad, pad / 2);
        root.setBackground(AmoledThemeHelper.createCardDrawable(context, 16));
        LinearLayout.LayoutParams rootLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootLp.bottomMargin = dp(10);
        root.setLayoutParams(rootLp);
        root.setVisibility(View.GONE);

        btnPlay = new ImageButton(context);
        btnPlay.setImageResource(R.drawable.ic_play);
        btnPlay.setBackground(null);
        btnPlay.setContentDescription("Play");
        root.addView(btnPlay, new LinearLayout.LayoutParams(dp(44), dp(44)));

        seek = new SeekBar(context);
        root.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvTime = new TextView(context);
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvTime.setText("0:00");
        tvTime.setMinWidth(dp(70));
        tvTime.setGravity(Gravity.END);
        root.addView(tvTime, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        btnPlay.setOnClickListener(v -> togglePlay());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) tvTime.setText(time(p) + " / " + time(s.getMax()));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                seekTo(s.getProgress(), false);
            }
        });
    }

    public View getView() {
        return root;
    }

    /** Places the bar just above {@code anchor} in the anchor's parent. */
    public void attachAbove(View anchor) {
        if (root.getParent() != null || anchor == null || !(anchor.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) anchor.getParent();
        parent.addView(root, parent.indexOfChild(anchor));
    }

    /** Loads a recording; hides the bar if the file is missing or unplayable. */
    public void setSource(File file) {
        if (file != null && file.equals(source) && prepared) {
            root.setVisibility(View.VISIBLE);
            return;
        }
        releasePlayer();
        source = file;
        if (file == null || !file.exists() || file.length() == 0) {
            root.setVisibility(View.GONE);
            return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                setPlayingIcon(false);
                handler.removeCallbacks(tick);
            });
            player.prepare();
            prepared = true;
            seek.setMax(player.getDuration());
            seek.setProgress(0);
            tvTime.setText("0:00 / " + time(player.getDuration()));
            if (miniTime != null) miniTime.setText("0:00 / " + time(player.getDuration()));
            root.setVisibility(View.VISIBLE);
        } catch (Exception e) {
            releasePlayer();
            root.setVisibility(View.GONE);
        }
    }

    /** Connects the transcript: highlight while playing, tap a sentence to seek. */
    public void setTimedText(TextView tv, TimedText tt) {
        clearHighlight();
        textView = tv;
        timed = tt;
        highlighted = -1;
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
                if (seg >= 0) {
                    seekTo((int) timed.timesMs[seg], true);
                }
            }
            return false; // keep normal text selection and editing
        });
        updateHighlight(prepared && player != null ? player.getCurrentPosition() : -1, false);
        updateMiniButtons();
    }

    public void pause() {
        if (player != null && prepared && player.isPlaying()) {
            player.pause();
            setPlayingIcon(false);
        }
        handler.removeCallbacks(tick);
    }

    public void release() {
        clearHighlight();
        releasePlayer();
        root.setVisibility(View.GONE);
        updateMiniVisibility();
    }

    /**
     * Adds a floating mini player at the bottom of the screen (just above {@code bottomAnchor}, e.g. the bottom
     * navigation bar, or at the very bottom when null). It appears only while the main bar is out of view and
     * offers: previous sentence, back 5 s, play/pause, forward 5 s, next sentence.
     */
    public void enableMiniBar(Activity activity, View bottomAnchor) {
        if (mini != null) return;
        miniBottomAnchor = bottomAnchor;
        mini = new LinearLayout(context);
        mini.setOrientation(LinearLayout.HORIZONTAL);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(dp(6), dp(2), dp(10), dp(2));
        mini.setBackground(AmoledThemeHelper.createCardDrawable(context, 18));
        mini.setElevation(dp(8));
        mini.setClickable(true); // taps on the bar must not reach the page below
        mini.setVisibility(View.GONE);

        miniPrevSeg = miniButton("⏮", v -> jumpSegment(-1));
        TextView back = miniButton("⏪5", v -> skip(-5000));
        miniPlay = new ImageButton(context);
        miniPlay.setImageResource(R.drawable.ic_play);
        miniPlay.setBackground(null);
        miniPlay.setContentDescription("Play");
        miniPlay.setOnClickListener(v -> togglePlay());
        TextView fwd = miniButton("5⏩", v -> skip(5000));
        miniNextSeg = miniButton("⏭", v -> jumpSegment(1));
        miniTime = new TextView(context);
        miniTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        miniTime.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        mini.addView(miniPrevSeg, new LinearLayout.LayoutParams(dp(44), dp(48)));
        mini.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mini.addView(miniPlay, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mini.addView(fwd, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mini.addView(miniNextSeg, new LinearLayout.LayoutParams(dp(44), dp(48)));
        mini.addView(miniTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout content = activity.findViewById(android.R.id.content);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        lp.bottomMargin = dp(8);
        content.addView(mini, lp);

        root.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        root.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        updateMiniButtons();
        updateMiniVisibility();
    }

    private TextView miniButton(String label, View.OnClickListener l) {
        TextView b = new TextView(context);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        b.setOnClickListener(l);
        return b;
    }

    /** Sentence buttons only make sense when the transcript has times. */
    private void updateMiniButtons() {
        if (mini == null) return;
        int vis = timed != null && timed.hasTimes() ? View.VISIBLE : View.GONE;
        miniPrevSeg.setVisibility(vis);
        miniNextSeg.setVisibility(vis);
    }

    /** Visible only while a recording is loaded, its page is showing, and the main bar is off screen. */
    private void updateMiniVisibility() {
        if (mini == null) return;
        boolean loaded = prepared && root.getVisibility() == View.VISIBLE;
        View page = (View) root.getParent();
        boolean pageShown = page != null && page.isShown();
        Rect r = new Rect();
        boolean mainOnScreen = root.isShown() && root.getGlobalVisibleRect(r) && r.height() >= root.getHeight() / 2;
        boolean show = loaded && pageShown && !mainOnScreen;
        if (show && miniBottomAnchor != null && mini.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mini.getLayoutParams();
            int want = (miniBottomAnchor.isShown() ? miniBottomAnchor.getHeight() : 0) + dp(8);
            if (lp.bottomMargin != want) {
                lp.bottomMargin = want;
                mini.setLayoutParams(lp);
            }
        }
        int vis = show ? View.VISIBLE : View.GONE;
        if (mini.getVisibility() != vis) mini.setVisibility(vis);
        reservePageSpace(show);
    }

    /** While the floating bar is up, the page gets extra bottom space so its last buttons are not covered. */
    private void reservePageSpace(boolean show) {
        if (pageScroll == null) {
            View v = root;
            while (v != null && !(v instanceof android.widget.ScrollView)) {
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
            if (v == null) return;
            pageScroll = (android.widget.ScrollView) v;
            View child = pageScroll.getChildCount() > 0 ? pageScroll.getChildAt(0) : null;
            if (child == null) return;
            pageScrollBasePad = child.getPaddingBottom();
        }
        View child = pageScroll.getChildCount() > 0 ? pageScroll.getChildAt(0) : null;
        if (child == null || pageScrollBasePad < 0) return;
        int want = pageScrollBasePad + (show ? dp(72) : 0);
        if (child.getPaddingBottom() != want) {
            child.setPadding(child.getPaddingLeft(), child.getPaddingTop(), child.getPaddingRight(), want);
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

    private void setPlayingIcon(boolean playing) {
        btnPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        if (miniPlay != null) miniPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private void togglePlay() {
        if (player == null || !prepared) return;
        if (player.isPlaying()) {
            pause();
        } else {
            player.start();
            setPlayingIcon(true);
            handler.post(tick);
        }
    }

    private void seekTo(int ms, boolean play) {
        if (player == null || !prepared) return;
        player.seekTo(Math.max(0, Math.min(ms, player.getDuration())));
        seek.setProgress(ms);
        tvTime.setText(time(ms) + " / " + time(player.getDuration()));
        if (miniTime != null) miniTime.setText(time(Math.max(0, ms)) + " / " + time(player.getDuration()));
        if (play && !player.isPlaying()) {
            player.start();
            setPlayingIcon(true);
            handler.post(tick);
        }
        updateHighlight(ms, true);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (player == null || !prepared) return;
            int pos = player.getCurrentPosition();
            if (!userSeeking) {
                seek.setProgress(pos);
                tvTime.setText(time(pos) + " / " + time(player.getDuration()));
            }
            if (miniTime != null) miniTime.setText(time(pos) + " / " + time(player.getDuration()));
            updateHighlight(pos, player.isPlaying());
            if (player.isPlaying()) handler.postDelayed(this, 200);
        }
    };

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

    /** Scrolls the page only if the highlighted sentence is off screen. */
    private void bringIntoView(int offset) {
        Layout layout = textView.getLayout();
        if (layout == null) return;
        int line = layout.getLineForOffset(offset);
        int top = layout.getLineTop(line) + textView.getTotalPaddingTop();
        int bottom = layout.getLineBottom(Math.min(line + 2, layout.getLineCount() - 1)) + textView.getTotalPaddingTop();
        textView.requestRectangleOnScreen(new Rect(0, top, textView.getWidth(), bottom), false);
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

    private static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private int dp(int v) {
        return (int) (v * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
