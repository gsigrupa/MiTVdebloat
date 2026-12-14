package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The launcher's own "Continue watching" for apps that publish none (YouTube): what MediaWatchService saw playing,
 * newest first, at most {@link #MAX} entries, with a thumbnail each. Kept in the launcher's folder on the TV
 * (history.json, history/*.jpg); nothing leaves the TV.
 */
final class History {

    private static final String TAG = "CleanYourTV";
    private static final String FILE = "history.json";
    private static final String DIR = "history";
    static final int MAX = 20;
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    static final class Entry {
        String pkg, title, subtitle, mediaId, image;
        long durationMs, positionMs, at;
    }

    private History() {
    }

    /** Apps whose playback is recorded (config.json "history_apps"), YouTube by default. */
    static List<String> apps(Context ctx) {
        return Config.historyApps(ctx);
    }

    static synchronized List<Entry> load(Context ctx) {
        File f = file(ctx);
        List<Entry> out = new ArrayList<>();
        if (f == null || !f.isFile() || f.length() > 256 * 1024) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            JSONArray a = new JSONArray(new String(b, 0, n, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length() && out.size() < MAX; i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.pkg = o.optString("pkg");
                e.title = o.optString("title");
                e.subtitle = o.optString("subtitle");
                e.mediaId = o.optString("mediaId");
                e.image = o.optString("image");
                e.durationMs = o.optLong("duration");
                e.positionMs = o.optLong("position");
                e.at = o.optLong("at");
                if (!TextUtils.isEmpty(e.pkg) && !TextUtils.isEmpty(e.title)) out.add(e);
            }
        } catch (Exception ex) {
            Log.w(TAG, "history: " + ex.getMessage());
        }
        return out;
    }

    /** Records or refreshes one title and moves it to the front; the thumbnail is rewritten only when it changed. */
    static synchronized void record(Context ctx, String pkg, String title, String subtitle, String mediaId,
                                    long durationMs, long positionMs, Bitmap art, boolean newArt) {
        if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(title)) return;
        File dir = Config.dir(ctx);
        if (dir == null) return;
        List<Entry> list = load(ctx);
        Entry e = null;
        for (Entry x : list) {
            if (x.pkg.equals(pkg) && x.title.equals(title)) e = x;
        }
        if (e != null) list.remove(e);
        else e = new Entry();
        e.pkg = pkg;
        e.title = title;
        if (!TextUtils.isEmpty(subtitle)) e.subtitle = subtitle;
        if (!TextUtils.isEmpty(mediaId)) e.mediaId = mediaId;
        if (durationMs > 0) e.durationMs = durationMs;
        if (positionMs >= 0) e.positionMs = positionMs;
        e.at = System.currentTimeMillis();
        // newArt: the app sent another picture for this title. YouTube changes the title first and the picture a
        // moment later, so the first one saved can still be the previous video's.
        if (art != null && (newArt || TextUtils.isEmpty(e.image) || !new File(Uri.parse(e.image).getPath()).isFile())) {
            File folder = new File(dir, DIR);
            if (folder.isDirectory() || folder.mkdirs()) {
                File img = new File(folder, Integer.toHexString((pkg + "\n" + title).hashCode()) + ".jpg");
                try (FileOutputStream out = new FileOutputStream(img)) {
                    Bitmap scaled = art.getWidth() > 640
                            ? Bitmap.createScaledBitmap(art, 640, Math.max(1, art.getHeight() * 640 / art.getWidth()), true)
                            : art;
                    scaled.compress(Bitmap.CompressFormat.JPEG, 85, out);
                    e.image = Uri.fromFile(img).toString();
                } catch (Exception ex) {
                    Log.w(TAG, "history image: " + ex.getMessage());
                }
            }
        }
        list.add(0, e);
        while (list.size() > MAX) {
            Entry old = list.remove(list.size() - 1);
            if (!TextUtils.isEmpty(old.image)) {
                //noinspection ResultOfMethodCallIgnored
                new File(Uri.parse(old.image).getPath()).delete();
            }
        }
        save(ctx, list);
    }

    private static void save(Context ctx, List<Entry> list) {
        File f = file(ctx);
        if (f == null) return;
        try {
            JSONArray a = new JSONArray();
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("pkg", e.pkg).put("title", e.title).put("subtitle", e.subtitle == null ? "" : e.subtitle)
                        .put("mediaId", e.mediaId == null ? "" : e.mediaId).put("image", e.image == null ? "" : e.image)
                        .put("duration", e.durationMs).put("position", e.positionMs).put("at", e.at);
                a.put(o);
            }
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) Log.w(TAG, "history: could not save");
        } catch (Exception ex) {
            Log.w(TAG, "history: " + ex.getMessage());
        }
    }

    private static File file(Context ctx) {
        File dir = Config.dir(ctx);
        return dir == null ? null : new File(dir, FILE);
    }

    /** One app's history as shelf cards: a YouTube video id opens that video, anything else opens the app. */
    static List<WatchNext.Item> items(Context ctx, String pkg) {
        List<WatchNext.Item> out = new ArrayList<>();
        for (Entry e : load(ctx)) {
            if (!e.pkg.equals(pkg)) continue;
            Intent open;
            if (!TextUtils.isEmpty(e.mediaId) && VIDEO_ID.matcher(e.mediaId).matches()) {
                open = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + e.mediaId));
                open.setPackage(pkg);
            } else if (pkg.contains("youtube")) {
                // YouTube's media session carries no video id: open its search for the title and channel, where the
                // video comes first, already focused.
                String q = e.title + (TextUtils.isEmpty(e.subtitle) ? "" : " " + e.subtitle);
                open = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)));
                open.setPackage(pkg);
            } else {
                open = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (open == null) open = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
                if (open == null) continue;
            }
            out.add(new WatchNext.Item(pkg, e.title, e.subtitle == null ? "" : e.subtitle, e.image,
                    open.toUri(Intent.URI_INTENT_SCHEME), e.durationMs, e.positionMs));
        }
        return out.isEmpty() ? Collections.emptyList() : out;
    }
}
