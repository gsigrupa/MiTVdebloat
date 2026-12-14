package com.gathin.tvhome;

import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.text.format.DateFormat;
import android.view.View;

import java.util.Random;

/**
 * Screensaver: the launcher's thin clock and date, centred on pure black.
 * Every minute the clock fades and reappears a few percent away from the centre (pixel shift), so it
 * reads as centred while no pixel stays lit the same way; with no gradient behind it, nothing else
 * on screen is lit at all. No network, no images: cheap enough for a 1 GB TV.
 */
public class ClockDream extends DreamService {

    private static final long MOVE_MS = 60_000L;
    /** Largest shift from the centre, as a fraction of the screen width and height. */
    private static final float SHIFT_X = 0.04f;
    private static final float SHIFT_Y = 0.05f;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private View content;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            moveClock();
            handler.postDelayed(this, MOVE_MS);
        }
    };

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);   // any key wakes the TV back to where it was
        setFullscreen(true);
        setScreenBright(false);
        setContentView(R.layout.dream_clock);

        content = findViewById(R.id.dreamContent);
        View amPm = findViewById(R.id.dreamAmPm);
        if (amPm != null && DateFormat.is24HourFormat(this)) amPm.setVisibility(View.GONE);
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        content.setAlpha(0f);
        content.post(() -> {
            placeClock(false);
            content.animate().alpha(1f).setDuration(1200).start();
        });
        handler.postDelayed(tick, MOVE_MS);
    }

    @Override
    public void onDreamingStopped() {
        handler.removeCallbacks(tick);
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        handler.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private void moveClock() {
        content.animate().alpha(0f).setDuration(900).withEndAction(() -> {
            placeClock(true);
            content.animate().alpha(1f).setDuration(1200).start();
        }).start();
    }

    /** The screen centre, shifted by up to SHIFT_X / SHIFT_Y of the screen when {@code shift} is set. */
    private void placeClock(boolean shift) {
        View parent = (View) content.getParent();
        float cx = (parent.getWidth() - content.getWidth()) / 2f;
        float cy = (parent.getHeight() - content.getHeight()) / 2f;
        if (shift) {
            cx += parent.getWidth() * SHIFT_X * (2 * random.nextFloat() - 1);
            cy += parent.getHeight() * SHIFT_Y * (2 * random.nextFloat() - 1);
        }
        content.setX(Math.max(0, cx));
        content.setY(Math.max(0, cy));
    }
}
