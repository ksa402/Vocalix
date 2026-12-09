package com.vocalix.app;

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
                btnPlay.setImageResource(R.drawable.ic_play);
                handler.removeCallbacks(tick);
            });
            player.prepare();
            prepared = true;
            seek.setMax(player.getDuration());
            seek.setProgress(0);
            tvTime.setText("0:00 / " + time(player.getDuration()));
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
    }

    public void pause() {
        if (player != null && prepared && player.isPlaying()) {
            player.pause();
            btnPlay.setImageResource(R.drawable.ic_play);
        }
        handler.removeCallbacks(tick);
    }

    public void release() {
        clearHighlight();
        releasePlayer();
        root.setVisibility(View.GONE);
    }

    private void togglePlay() {
        if (player == null || !prepared) return;
        if (player.isPlaying()) {
            pause();
        } else {
            player.start();
            btnPlay.setImageResource(R.drawable.ic_pause);
            handler.post(tick);
        }
    }

    private void seekTo(int ms, boolean play) {
        if (player == null || !prepared) return;
        player.seekTo(Math.max(0, Math.min(ms, player.getDuration())));
        seek.setProgress(ms);
        tvTime.setText(time(ms) + " / " + time(player.getDuration()));
        if (play && !player.isPlaying()) {
            player.start();
            btnPlay.setImageResource(R.drawable.ic_pause);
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
        btnPlay.setImageResource(R.drawable.ic_play);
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
