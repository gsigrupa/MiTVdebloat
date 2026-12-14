package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The system "Continue watching" list (TvContract.WatchNextPrograms) that streaming apps write to. Reading other
 * apps' rows needs READ_TV_LISTINGS. Read-only, local: nothing here touches the network.
 */
final class WatchNext {

    private static final String TAG = "CleanYourTV";

    static final class Item {
        final String pkg;
        final String title;
        final String subtitle;
        final String image;
        final String intentUri;
        final long durationMs;
        final long positionMs;
        /** Live TV channels only: the TV input that plays the channel, for the live preview. */
        final String inputId;
        final android.net.Uri channelUri;

        Item(String pkg, String title, String subtitle, String image, String intentUri, long durationMs, long positionMs) {
            this(pkg, title, subtitle, image, intentUri, durationMs, positionMs, null, null);
        }

        Item(String pkg, String title, String subtitle, String image, String intentUri, long durationMs, long positionMs,
             String inputId, android.net.Uri channelUri) {
            this.inputId = inputId;
            this.channelUri = channelUri;
            this.pkg = pkg;
            this.title = title;
            this.subtitle = subtitle;
            this.image = image;
            this.intentUri = intentUri;
            this.durationMs = durationMs;
            this.positionMs = positionMs;
        }

        /** 0..1, or -1 when the app gave no duration. */
        float progress() {
            return durationMs > 0 ? Math.max(0f, Math.min(1f, positionMs / (float) durationMs)) : -1f;
        }
    }

    private static final String[] PROJECTION = {
            TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME,
            TvContract.WatchNextPrograms.COLUMN_TITLE,
            TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE,
            TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER,
            TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
            TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI,
            TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI,
            TvContract.WatchNextPrograms.COLUMN_INTENT_URI,
            TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS,
            TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
            TvContract.WatchNextPrograms.COLUMN_BROWSABLE,
    };

    private WatchNext() {
    }

    /** Most recently engaged first, at most {@code max}; empty when the list is unreadable. Blocking. */
    static List<Item> load(Context ctx, int max) {
        List<Item> items = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(TvContract.WatchNextPrograms.CONTENT_URI, PROJECTION, null, null,
                TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS + " DESC")) {
            if (c == null) return Collections.emptyList();
            while (c.moveToNext() && items.size() < max) {
                if (!c.isNull(10) && c.getInt(10) == 0) continue;   // hidden by the user
                String pkg = c.getString(0);
                String title = c.getString(1);
                String intentUri = c.getString(7);
                if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(title) || TextUtils.isEmpty(intentUri)) continue;
                if (ctx.getPackageManager().getLaunchIntentForPackage(pkg) == null
                        && ctx.getPackageManager().getLeanbackLaunchIntentForPackage(pkg) == null) continue;
                String episode = c.getString(2);
                String season = c.getString(3);
                String number = c.getString(4);
                String subtitle;
                if (!TextUtils.isEmpty(season) && !TextUtils.isEmpty(number)) {
                    String se = ctx.getString(R.string.watch_next_episode, season, number);
                    subtitle = TextUtils.isEmpty(episode) ? se : se + "  ·  " + episode;
                } else {
                    subtitle = episode == null ? "" : episode;
                }
                String image = fillTemplate(!TextUtils.isEmpty(c.getString(5)) ? c.getString(5) : c.getString(6));
                items.add(new Item(pkg, title, subtitle, image, intentUri,
                        c.isNull(8) ? 0 : c.getLong(8), c.isNull(9) ? 0 : c.getLong(9)));
            }
        } catch (Exception e) {
            Log.w(TAG, "watch next: " + e.getMessage());
            return Collections.emptyList();
        }
        java.util.Map<String, Integer> perApp = new java.util.TreeMap<>();
        for (Item it : items) perApp.merge(it.pkg, 1, Integer::sum);
        Log.i(TAG, "watch next: " + items.size() + " entries " + perApp);
        return items;
    }

    /**
     * Some apps (CANAL+) store an image URL template with the size left open, e.g. ".../{resolutionXY}/...", which
     * their CDN answers with 404. Fill it in with the size the row and the backdrop decode at.
     */
    static String fillTemplate(String uri) {
        if (uri == null) return null;
        return uri.replace("{resolutionXY}", "960x540").replace("%7BresolutionXY%7D", "960x540")
                .replace("{imageQualityPercentage}", "80").replace("%7BimageQualityPercentage%7D", "80");
    }

    /** The app's own deep link, kept inside that app; its launch intent when the link is unusable. */
    static Intent launchIntent(Context ctx, Item item) {
        try {
            Intent i = Intent.parseUri(item.intentUri, Intent.URI_INTENT_SCHEME);
            i.setPackage(item.pkg);
            i.setSelector(null);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (ctx.getPackageManager().resolveActivity(i, 0) != null) return i;
        } catch (Exception e) {
            Log.w(TAG, "watch next intent: " + e.getMessage());
        }
        Intent fallback = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(item.pkg);
        if (fallback == null) fallback = ctx.getPackageManager().getLaunchIntentForPackage(item.pkg);
        return fallback;
    }
}
