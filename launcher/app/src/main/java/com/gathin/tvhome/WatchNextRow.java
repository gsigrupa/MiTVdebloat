package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Continue watching" on the home screen: a row of 16:9 cards from {@link WatchNext}. Artwork comes from
 * content:// URIs locally, or over HTTPS only from {@link Net}'s artwork hosts; a card without artwork shows the
 * app's banner instead. Down from the row goes back to the dock, Up to the top bar.
 */
final class WatchNextRow {

    private static final String TAG = "CleanYourTV";
    private static final int MAX_ITEMS = 12;
    private static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    private final Activity activity;
    private final View block;
    private final HorizontalScrollView scroll;
    private final LinearLayout strip;
    private final Runnable onDown;
    private final float density;
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private volatile int generation;

    WatchNextRow(Activity activity, View block, HorizontalScrollView scroll, LinearLayout strip, Runnable onDown) {
        this.activity = activity;
        this.block = block;
        this.scroll = scroll;
        this.strip = strip;
        this.onDown = onDown;
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    void refresh() {
        final int gen = ++generation;
        io.execute(() -> {
            List<WatchNext.Item> items = WatchNext.load(activity, MAX_ITEMS);
            activity.runOnUiThread(() -> {
                if (gen == generation && !activity.isDestroyed()) bind(items);
            });
        });
    }

    /** Focuses the first card; false when the row is empty or hidden. */
    boolean focusFirst() {
        if (block.getVisibility() != View.VISIBLE || strip.getChildCount() == 0) return false;
        return strip.getChildAt(0).requestFocus();
    }

    void shutdown() {
        io.shutdownNow();
    }

    private void bind(List<WatchNext.Item> items) {
        boolean hadFocus = strip.hasFocus();
        strip.removeAllViews();
        block.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        for (int i = 0; i < items.size(); i++) strip.addView(card(items.get(i), i, items.size()));
        if (hadFocus) focusFirst();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private View card(WatchNext.Item item, int index, int count) {
        int w = dp(208), h = dp(117);
        FrameLayout card = new FrameLayout(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMarginEnd(dp(14));
        card.setLayoutParams(lp);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0xFF1C1C22);
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setFocusable(true);
        card.setClickable(true);
        card.setContentDescription(item.title);

        ImageView art = new ImageView(activity);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        try {
            art.setImageDrawable(activity.getPackageManager().getApplicationBanner(item.pkg));
        } catch (Exception ignored) {
        }
        loadArt(item, art);

        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x66000000, 0xE6000000}));
        card.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(10), dp(10));
        TextView title = text(item.title, 13, Color.WHITE, R.font.outfit_medium);
        texts.addView(title);
        if (!TextUtils.isEmpty(item.subtitle)) texts.addView(text(item.subtitle, 10, 0xB3FFFFFF, R.font.outfit_regular));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        card.addView(texts, tp);

        float progress = item.progress();
        if (progress > 0f) {
            View track = new View(activity);
            track.setBackgroundColor(0x40FFFFFF);
            card.addView(track, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.BOTTOM));
            View bar = new View(activity);
            bar.setBackgroundColor(Color.WHITE);
            card.addView(bar, new FrameLayout.LayoutParams(Math.max(dp(3), Math.round(w * progress)), dp(3),
                    Gravity.BOTTOM | Gravity.START));
        }

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(10));
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(2), Color.WHITE);
        card.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? ring : null);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
        });
        card.setOnClickListener(v -> {
            Intent i = WatchNext.launchIntent(activity, item);
            if (i == null) return;
            try {
                activity.startActivity(i);
            } catch (Exception e) {
                Log.w(TAG, "watch next launch: " + e.getMessage());
            }
        });
        card.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                onDown.run();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return index == 0;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return index == count - 1;
            return false;
        });
        return card;
    }

    private TextView text(String s, float sp, int color, int font) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        try {
            t.setTypeface(activity.getResources().getFont(font));
        } catch (Exception ignored) {
        }
        return t;
    }

    private void loadArt(WatchNext.Item item, ImageView art) {
        final String uri = item.image;
        if (TextUtils.isEmpty(uri)) return;
        Bitmap hit = cache.get(uri);
        if (hit != null) {
            art.setImageBitmap(hit);
            return;
        }
        io.execute(() -> {
            try {
                byte[] bytes;
                if (uri.startsWith("https://")) {
                    bytes = Net.image(uri, MAX_IMAGE_BYTES);
                } else if (uri.startsWith("content://") || uri.startsWith("android.resource://")) {
                    try (InputStream in = activity.getContentResolver().openInputStream(Uri.parse(uri))) {
                        if (in == null) return;
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (out.size() + n > MAX_IMAGE_BYTES) return;
                            out.write(buf, 0, n);
                        }
                        bytes = out.toByteArray();
                    }
                } else {
                    Log.i(TAG, "watch next: unsupported artwork scheme: " + Uri.parse(uri).getScheme());
                    return;
                }
                Bitmap bmp = decode(bytes, dp(260));
                if (bmp == null) return;
                cache.put(uri, bmp);
                activity.runOnUiThread(() -> art.setImageBitmap(bmp));
            } catch (Exception e) {
                // Host not on the artwork list, or a bad image: the card keeps the app banner.
            }
        });
    }

    /** Decodes at no more than about twice the target width, to keep a 1 GB TV's memory free. */
    private static Bitmap decode(byte[] bytes, int targetWidth) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        if (o.outWidth <= 0 || (long) o.outWidth * o.outHeight > WallpaperSize.MAX_PIXELS) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= targetWidth) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = sample;
        d.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, d);
    }
}
