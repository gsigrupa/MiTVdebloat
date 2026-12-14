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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Continue watching as a per-app top shelf, the way Apple TV does it: while a dock app is focused, the row shows
 * only that app's entries from {@link WatchNext} in place of the shelf's name, "Last opened" line and dots, and
 * the full-screen backdrop shows the artwork of its latest
 * title (or of the focused card) in place of the wallpaper. An app with nothing to continue shows no row and no
 * backdrop. Artwork comes from content:// URIs locally, or over HTTPS only from {@link Net}'s artwork hosts.
 */
final class WatchNextRow {

    private static final String TAG = "CleanYourTV";
    private static final int MAX_ITEMS = 40;
    private static final int MAX_PER_APP = 10;
    private static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    /** Decode width: sharp enough for the full-screen backdrop on a 1080p TV, small enough for 1 GB of RAM. */
    private static final int DECODE_WIDTH = 960;

    private final Activity activity;
    private final View block;
    private final View heroTexts;
    private final LinearLayout strip;
    private final ImageView backdrop;
    private final Runnable onDown;
    /** Dock tile geometry from MainActivity: {left in root, width, height, gap}; null before the first layout. */
    private final java.util.function.Supplier<int[]> geometry;
    private final float density;
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private List<WatchNext.Item> all = Collections.emptyList();
    /** config.json live_tv_channels, shown on the live_tv_app tile's shelf instead of Continue watching. */
    private final List<String> channelNames;
    private final String liveApp;
    private List<WatchNext.Item> channels = Collections.emptyList();
    /** History (MediaWatchService) per app, for apps that publish no Continue watching of their own. */
    private java.util.Map<String, List<WatchNext.Item>> history = Collections.emptyMap();
    private TextView title;
    /** Muted live picture of the focused channel card, on the backdrop; null when the layout has none. */
    private final android.media.tv.TvView preview;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingTune;
    private android.net.Uri tunedChannel;
    /** False until a remote key is pressed after Home comes back, so focus landing on a card by itself
     *  (a cold start, a restore) never starts a channel with sound. */
    private boolean userActive;
    /** The dock app the row is showing, null when no dock app is focused. */
    private String pkg;
    private String shownPkg = "\u0000";
    /** The artwork the backdrop shows or is loading, so a repeat request does nothing. */
    private String backdropUri;
    private volatile int generation;
    /** config.json artwork_apps: their artwork may come from any HTTPS host. */
    private final java.util.Set<String> artworkApps;

    WatchNextRow(Activity activity, View block, View heroTexts, LinearLayout strip, ImageView backdrop, Runnable onDown,
                 java.util.function.Supplier<int[]> geometry, android.media.tv.TvView preview) {
        this.geometry = geometry;
        this.preview = preview;
        if (preview != null) {
            preview.setCallback(new android.media.tv.TvView.TvInputCallback() {
                @Override
                public void onVideoAvailable(String inputId) {
                    preview.animate().alpha(1f).setDuration(400).start();
                }

                @Override
                public void onConnectionFailed(String inputId) {
                    Log.i(TAG, "live preview: connection failed for " + inputId);
                    stopPreview();
                }

                @Override
                public void onDisconnected(String inputId) {
                    stopPreview();
                }
            });
        }
        this.activity = activity;
        this.block = block;
        this.heroTexts = heroTexts;
        this.strip = strip;
        this.backdrop = backdrop;
        this.onDown = onDown;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.artworkApps = Config.artworkApps(activity);
        this.channelNames = Config.liveTvChannels(activity);
        this.liveApp = Config.liveTvApp(activity);
        if (block instanceof ViewGroup && ((ViewGroup) block).getChildAt(0) instanceof TextView) {
            title = (TextView) ((ViewGroup) block).getChildAt(0);
        }
    }

    /** Re-reads the system list (on every return to Home) and redraws the row for the focused app. */
    void refresh() {
        final int gen = ++generation;
        io.execute(() -> {
            List<WatchNext.Item> items = WatchNext.load(activity, MAX_ITEMS);
            List<WatchNext.Item> live = LiveChannels.load(activity, channelNames, liveApp);
            java.util.Map<String, List<WatchNext.Item>> own = new java.util.HashMap<>();
            for (String app : History.apps(activity)) own.put(app, History.items(activity, app));
            activity.runOnUiThread(() -> {
                if (gen != generation || activity.isDestroyed()) return;
                all = items;
                channels = live;
                history = own;
                shownPkg = "\u0000";
                render();
            });
        });
    }

    /** The focused dock app changed; null when focus left the dock (the grid, the library). */
    void showFor(String packageName) {
        pkg = packageName;
        render();
    }

    /**
     * Left and Right move card by card inside the row and stop at its ends. Android's own focus search skipped the
     * last channel card for the Inputs pill up in the top bar (the row sits under the header in the view tree).
     */
    private boolean stepTo(int index) {
        if (index >= 0 && index < strip.getChildCount()) strip.getChildAt(index).requestFocus();
        return true;
    }

    /** Focuses the first card; false when the row is empty or hidden. */
    boolean focusFirst() {
        if (block.getVisibility() != View.VISIBLE || strip.getChildCount() == 0) return false;
        return strip.getChildAt(0).requestFocus();
    }

    void shutdown() {
        stopPreview();
        io.shutdownNow();
    }

    // ---- live preview ------------------------------------------------------------------------------

    /** Tunes the preview to this channel once focus has rested on its card for a moment. */
    /** A remote key was pressed on Home. */
    void onUserKey() {
        userActive = true;
    }

    /** Home came back to the front: wait for the next key before tuning anything. */
    void onHomeResumed() {
        userActive = false;
    }

    private void schedulePreview(WatchNext.Item item) {
        if (preview == null || item.inputId == null || item.channelUri == null || !userActive) return;
        handler.removeCallbacks(pendingTune == null ? () -> { } : pendingTune);
        pendingTune = () -> {
            if (item.channelUri.equals(tunedChannel)) return;
            tunedChannel = item.channelUri;
            preview.setAlpha(0f);
            preview.setVisibility(View.VISIBLE);
            preview.setStreamVolume(1f);   // with sound, like flicking to the channel
            try {
                preview.tune(item.inputId, item.channelUri);
            } catch (Exception e) {
                Log.i(TAG, "live preview: " + e.getMessage());
                stopPreview();
            }
        };
        handler.postDelayed(pendingTune, 700);
    }

    /** Frees the tuner: on leaving the channel cards, leaving Home, or switching the shelf. */
    void stopPreview() {
        if (pendingTune != null) handler.removeCallbacks(pendingTune);
        pendingTune = null;
        if (preview == null || tunedChannel == null) return;
        tunedChannel = null;
        preview.animate().cancel();
        preview.reset();
        preview.setVisibility(View.GONE);
    }

    private void render() {
        if (strip.hasFocus()) return;   // keep the row while the user is in it
        stopPreview();
        if (Objects.equals(pkg, shownPkg)) return;
        shownPkg = pkg;
        boolean live = pkg != null && pkg.equals(liveApp) && !channels.isEmpty();
        if (title != null) title.setText(live ? R.string.live_channels : R.string.watch_next);
        List<WatchNext.Item> items = new ArrayList<>();
        if (live) {
            items.addAll(channels);
        } else if (pkg != null) {
            for (WatchNext.Item it : all) {
                if (pkg.equals(it.pkg)) items.add(it);
                if (items.size() >= MAX_PER_APP) break;
            }
            // Nothing from the app itself: what the launcher saw it play (YouTube publishes no Continue watching).
            if (items.isEmpty() && history.containsKey(pkg)) {
                List<WatchNext.Item> own = history.get(pkg);
                items.addAll(own.subList(0, Math.min(MAX_PER_APP, own.size())));
            }
        }
        strip.removeAllViews();
        // Line the row up with the dock: the first card starts where the first dock tile does.
        int[] g = geometry.get();
        if (g != null) {
            View hero = (View) block.getParent();
            block.setPaddingRelative(Math.max(0, g[0] - hero.getLeft()), 0, 0, 0);
        }
        // The row takes the place of the app's name, "Last opened" and the dots; with nothing to continue, they return.
        block.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        heroTexts.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < items.size(); i++) strip.addView(card(items.get(i), i, items.size(), live));
        setBackdrop(items.isEmpty() || live ? null : items.get(0));
    }

    // ---- backdrop --------------------------------------------------------------------------------

    private void setBackdrop(WatchNext.Item item) {
        String uri = item == null ? null : item.image;
        if (TextUtils.isEmpty(uri)) uri = null;
        if (Objects.equals(uri, backdropUri)) return;
        backdropUri = uri;
        backdrop.animate().cancel();
        if (uri == null) {
            backdrop.animate().alpha(0f).setDuration(300).start();
            return;
        }
        final String want = uri;
        load(want, item.pkg, bmp -> {
            if (!want.equals(backdropUri)) return;   // focus moved on while it loaded
            if (backdrop.getAlpha() == 0f) {
                backdrop.setImageBitmap(bmp);
                backdrop.animate().alpha(1f).setDuration(450).start();
            } else {
                backdrop.animate().alpha(0f).setDuration(160).withEndAction(() -> {
                    if (!want.equals(backdropUri)) return;
                    backdrop.setImageBitmap(bmp);
                    backdrop.animate().alpha(1f).setDuration(380).start();
                }).start();
            }
        });
    }

    // ---- cards -----------------------------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * density);
    }

    /**
     * A Live TV channel: the station's logo on a transparent tile the size of one dock tile, and under it the
     * channel number and what is on now, in larger type that scrolls (marquee) while the tile is focused.
     */
    private View channelCard(WatchNext.Item item, int index, int count) {
        int[] g = geometry.get();
        int gap = g != null ? g[3] : dp(14);
        int w = g != null ? g[1] : dp(104);
        int h = g != null ? g[2] : dp(58);
        float radius = g != null ? AppAdapter.cornerRadius(g[1], density) : dp(10);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (index < count - 1) lp.setMarginEnd(gap);
        box.setLayoutParams(lp);
        box.setClipChildren(false);
        box.setFocusable(true);
        box.setClickable(true);
        box.setContentDescription(item.title);

        FrameLayout tile = new FrameLayout(activity);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius);
        bg.setColor(Color.TRANSPARENT);
        tile.setBackground(bg);
        box.addView(tile, new LinearLayout.LayoutParams(w, h));

        ImageView art = new ImageView(activity);
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        tile.addView(art, new FrameLayout.LayoutParams(Math.round(w * 0.8f), Math.round(h * 0.72f), Gravity.CENTER));
        // The tuner rarely stores logos: the channel's name, large, until a logo turns up and replaces it.
        TextView bigName = text(item.title, 26, Color.WHITE, R.font.outfit_medium);
        bigName.setGravity(Gravity.CENTER);
        tile.addView(bigName, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        if (!TextUtils.isEmpty(item.image)) load(item.image, item.pkg, bmp -> {
            art.setImageBitmap(bmp);
            bigName.setVisibility(View.GONE);
        });

        float progress = item.progress();
        if (progress > 0f) {
            FrameLayout bar = new FrameLayout(activity);
            bar.setBackgroundColor(0x40FFFFFF);
            View fill = new View(activity);
            fill.setBackgroundColor(Color.WHITE);
            bar.addView(fill, new FrameLayout.LayoutParams(Math.max(dp(3), Math.round(w * progress)), dp(3)));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(w, dp(3));
            blp.topMargin = dp(6);
            box.addView(bar, blp);
        }

        TextView now = text(TextUtils.isEmpty(item.subtitle) ? item.title : item.subtitle, 20, 0xCCFFFFFF,
                R.font.outfit_regular);
        now.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        now.setMarqueeRepeatLimit(-1);
        now.setHorizontallyScrolling(true);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(8);
        box.addView(now, nlp);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(2), Color.WHITE);
        box.setOnFocusChangeListener((v, focused) -> {
            tile.setForeground(focused ? ring : null);
            tile.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
            now.setSelected(focused);   // the marquee runs only on the focused channel
            now.setTextColor(focused ? Color.WHITE : 0xCCFFFFFF);
            if (focused) schedulePreview(item);
            else v.post(() -> {
                if (!strip.hasFocus()) stopPreview();
            });
        });
        box.setOnClickListener(v -> {
            Intent i = WatchNext.launchIntent(activity, item);
            if (i == null) return;
            try {
                activity.startActivity(i);
            } catch (Exception e) {
                Log.w(TAG, "live channel launch: " + e.getMessage());
            }
        });
        box.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                onDown.run();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return stepTo(index + (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1));
            }
            return false;
        });
        return box;
    }

    private View card(WatchNext.Item item, int index, int count, boolean channel) {
        if (channel) return channelCard(item, index, count);
        // Two dock tiles wide (with the gap between them), 16:9, spaced like the dock: the cards sit on the
        // dock's columns, channel cards included. Before the dock is laid out, a fixed size stands in.
        int[] g = geometry.get();
        int gap = g != null ? g[3] : dp(14);
        int w = g != null ? 2 * g[1] + gap : dp(208);
        int h = Math.round(w * 9f / 16f);
        // Big tiles (few columns, a large ui_scale) can make two-tile cards taller than the room between the
        // header and the dock: shrink them, still 16:9, so the shelf never covers the clock and the weather.
        if (g != null && g.length > 4 && g[4] != Integer.MAX_VALUE) {
            int maxH = g[4] - shelfChrome();
            if (maxH > dp(40) && h > maxH) {
                h = maxH;
                w = Math.round(h * 16f / 9f);
            }
        }
        float radius = g != null ? AppAdapter.cornerRadius(g[1], density) : dp(10);
        FrameLayout card = new FrameLayout(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        if (index < count - 1) lp.setMarginEnd(gap);
        card.setLayoutParams(lp);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius);
        // Channel logos are transparent PNGs: no card behind them, only the white ring when focused.
        bg.setColor(channel ? Color.TRANSPARENT : 0xFF1C1C22);
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setFocusable(true);
        card.setClickable(true);
        card.setContentDescription(item.title);

        ImageView art = new ImageView(activity);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (channel) {
            // Half the card in each direction, a little above centre so the "now" line below stays clear.
            FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(w / 2, h / 2, Gravity.CENTER);
            alp.bottomMargin = h / 8;
            card.addView(art, alp);
        } else {
            card.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        try {
            art.setImageDrawable(activity.getPackageManager().getApplicationBanner(item.pkg));
        } catch (Exception ignored) {
        }
        TextView bigName = null;
        if (channel) {
            // The tuner rarely stores logos: the channel's name, large, until a logo turns up and replaces it.
            art.setImageDrawable(null);
            art.setScaleType(ImageView.ScaleType.FIT_CENTER);
            art.setPadding(0, 0, 0, 0);
            bigName = text(item.title, 34, Color.WHITE, R.font.outfit_medium);
            bigName.setGravity(Gravity.CENTER);
            card.addView(bigName, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        }
        final TextView nameOverLogo = bigName;
        if (!TextUtils.isEmpty(item.image)) load(item.image, item.pkg, bmp -> {
            art.setImageBitmap(bmp);
            if (nameOverLogo != null) nameOverLogo.setVisibility(View.GONE);
        });

        View shade = new View(activity);
        if (channel) shade.setVisibility(View.GONE);   // the shade only darkens artwork for the text
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x66000000, 0xE6000000}));
        card.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(10), dp(10));
        texts.setPadding(dp(14), 0, dp(14), dp(14));
        if (!channel) texts.addView(text(item.title, 17, Color.WHITE, R.font.outfit_medium));
        if (!TextUtils.isEmpty(item.subtitle)) texts.addView(text(item.subtitle, 12, 0xB3FFFFFF, R.font.outfit_regular));
        card.addView(texts, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        float progress = item.progress();
        if (progress > 0f) {
            View track = new View(activity);
            track.setBackgroundColor(0x40FFFFFF);
            card.addView(track, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4), Gravity.BOTTOM));
            View bar = new View(activity);
            bar.setBackgroundColor(Color.WHITE);
            card.addView(bar, new FrameLayout.LayoutParams(Math.max(dp(4), Math.round(w * progress)), dp(4),
                    Gravity.BOTTOM | Gravity.START));
        }

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(2), Color.WHITE);
        card.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? ring : null);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
            if (focused && !channel) setBackdrop(item);
            if (focused && channel) schedulePreview(item);
            if (!focused) v.post(() -> {
                if (!strip.hasFocus()) stopPreview();
            });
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
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return stepTo(index + (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1));
            }
            return false;
        });
        return card;
    }

    /** The shelf's height around the cards: its title line and the strip's padding, as laid out. */
    private int shelfChrome() {
        int t = 0;
        if (title != null) {
            title.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            t = title.getMeasuredHeight();
        }
        return t + strip.getPaddingTop() + strip.getPaddingBottom() + dp(4);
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

    // ---- artwork ---------------------------------------------------------------------------------

    private interface Sink {
        void accept(Bitmap bmp);
    }

    /** Delivers the decoded artwork on the main thread; nothing on failure (the card keeps the app banner). */
    private void load(String uri, String pkg, Sink sink) {
        Bitmap hit = cache.get(uri);
        if (hit != null) {
            sink.accept(hit);
            return;
        }
        io.execute(() -> {
            try {
                byte[] bytes = read(uri, artworkApps.contains(pkg));
                if (bytes == null) return;
                Bitmap bmp = decode(bytes, DECODE_WIDTH);
                if (bmp == null) return;
                cache.put(uri, bmp);
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) sink.accept(bmp);
                });
            } catch (Exception e) {
                // Host not on the artwork list, or a bad image: the card keeps the app banner.
                Log.i(TAG, "artwork " + Uri.parse(uri).getHost() + ": " + e.getMessage());
            }
        });
    }

    private byte[] read(String uri, boolean anyHost) throws Exception {
        if (uri.startsWith("https://")) return Net.image(uri, MAX_IMAGE_BYTES, anyHost);
        if (uri.startsWith("content://") || uri.startsWith("android.resource://")) {
            try (InputStream in = activity.getContentResolver().openInputStream(Uri.parse(uri))) {
                if (in == null) return null;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > MAX_IMAGE_BYTES) return null;
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }
        if (uri.startsWith("file://")) {
            // Only the launcher's own folder (config.json live_tv_logos files pushed with adb).
            java.io.File f = new java.io.File(Uri.parse(uri).getPath());
            java.io.File dir = Config.dir(activity);
            if (dir == null || !f.getCanonicalPath().startsWith(dir.getCanonicalPath() + java.io.File.separator)
                    || !f.isFile() || f.length() > MAX_IMAGE_BYTES) return null;
            try (InputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                int n = 0, r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                return buf;
            }
        }
        Log.i(TAG, "watch next: unsupported artwork scheme: " + Uri.parse(uri).getScheme());
        return null;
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
