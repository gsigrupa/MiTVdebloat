package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The TV tuner's channels named in config.json "live_tv_channels" (e.g. "TVP1", "Polsat"), as cards for the Live TV
 * tile's shelf. Names match loosely: case, spaces and a trailing "HD" are ignored, so "TVP1" finds "TVP 1 HD".
 * Logos come from the channel database on the TV; nothing here touches the network.
 */
final class LiveChannels {

    private static final String TAG = "CleanYourTV";

    private LiveChannels() {
    }

    /** Blocking. One card per configured name that has a channel, in the configured order. */
    static List<WatchNext.Item> load(Context ctx, List<String> names, String livePkg) {
        if (names.isEmpty()) return Collections.emptyList();
        java.util.Map<String, String> logos = Config.liveTvLogos(ctx);
        List<long[]> ids = new ArrayList<>();          // {id, number*1000} per channel
        List<String> keys = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<String> numbers = new ArrayList<>();
        List<String> inputs = new ArrayList<>();
        String[] projection = {TvContract.Channels._ID, TvContract.Channels.COLUMN_DISPLAY_NAME,
                TvContract.Channels.COLUMN_DISPLAY_NUMBER, TvContract.Channels.COLUMN_INPUT_ID};
        try (Cursor c = ctx.getContentResolver().query(TvContract.Channels.CONTENT_URI, projection, null, null, null)) {
            if (c == null) return Collections.emptyList();
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (TextUtils.isEmpty(name)) continue;
                ids.add(new long[]{c.getLong(0), number(c.getString(2))});
                keys.add(key(name));
                labels.add(name);
                numbers.add(c.getString(2) == null ? "" : c.getString(2));
                inputs.add(c.getString(3));
            }
        } catch (Exception e) {
            Log.w(TAG, "live channels: " + e.getMessage());
            return Collections.emptyList();
        }
        Log.i(TAG, "live channels: " + labels.size() + " in the tuner, e.g. "
                + labels.subList(0, Math.min(25, labels.size())));
        List<WatchNext.Item> items = new ArrayList<>();
        List<Long> order = new ArrayList<>();
        for (String wanted : names) {
            String k = key(wanted);
            int best = -1;
            for (int i = 0; i < keys.size(); i++) {
                if (!keys.get(i).equals(k)) continue;
                if (best < 0 || ids.get(i)[1] < ids.get(best)[1]) best = i;   // lowest channel number wins
            }
            if (best < 0) continue;
            long id = ids.get(best)[0];
            Uri channel = TvContract.buildChannelUri(id);
            Intent view = new Intent(Intent.ACTION_VIEW, channel);
            if (!TextUtils.isEmpty(livePkg)) view.setPackage(livePkg);
            // What is on now, from the TV guide, when the tuner has it: its title under the number, its picture
            // (if any) in place of the channel logo.
            String[] now = nowOn(ctx, id);
            String subtitle = numbers.get(best);
            if (now[0] != null) subtitle = subtitle + "  \u00B7  " + ctx.getString(R.string.live_now, now[0]);
            // The station's logo from config.json first, then the guide's picture, then the tuner's own logo.
            String image = logos.containsKey(k) ? logos.get(k)
                    : now[1] != null ? now[1] : TvContract.buildChannelLogoUri(id).toString();
            items.add(new WatchNext.Item(livePkg, labels.get(best), subtitle, image,
                    view.toUri(Intent.URI_INTENT_SCHEME), now[2] != null ? Long.parseLong(now[2]) : 0,
                    now[3] != null ? Long.parseLong(now[3]) : 0, inputs.get(best), channel));
            order.add(ids.get(best)[1]);
        }
        // The cards follow the channel numbers on the remote, not the order of the names in config.json.
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) idx.add(i);
        Collections.sort(idx, (x, y) -> Long.compare(order.get(x), order.get(y)));
        List<WatchNext.Item> sorted = new ArrayList<>();
        for (int i : idx) sorted.add(items.get(i));
        return sorted;
    }

    /** {title, picture, duration ms, elapsed ms} of the programme on now; nulls when the guide has none. */
    private static String[] nowOn(Context ctx, long channelId) {
        String[] out = new String[4];
        long t = System.currentTimeMillis();
        String[] projection = {TvContract.Programs.COLUMN_TITLE, TvContract.Programs.COLUMN_THUMBNAIL_URI,
                TvContract.Programs.COLUMN_POSTER_ART_URI, TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS,
                TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS};
        try (Cursor c = ctx.getContentResolver().query(TvContract.buildProgramsUriForChannel(channelId, t, t),
                projection, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                out[0] = c.getString(0);
                out[1] = !TextUtils.isEmpty(c.getString(1)) ? c.getString(1)
                        : (!TextUtils.isEmpty(c.getString(2)) ? c.getString(2) : null);
                long start = c.getLong(3), end = c.getLong(4);
                if (end > start && t >= start) {
                    out[2] = String.valueOf(end - start);
                    out[3] = String.valueOf(t - start);
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "live guide: " + e.getMessage());
        }
        Log.i(TAG, "live guide " + channelId + ": " + (out[0] != null ? "programme" : "none")
                + (out[1] != null ? ", picture " + Uri.parse(out[1]).getScheme() + "://" + Uri.parse(out[1]).getHost() : ""));
        return out;
    }

    /** "TVP 1 HD" and "tvp1" both become "tvp1". */
    static String key(String name) {
        String k = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (k.endsWith("hd") && k.length() > 2) k = k.substring(0, k.length() - 2);
        return k;
    }

    private static long number(String displayNumber) {
        if (displayNumber == null) return Long.MAX_VALUE;
        try {
            String[] parts = displayNumber.trim().split("[-.]");
            long major = Long.parseLong(parts[0].trim());
            long minor = parts.length > 1 ? Long.parseLong(parts[1].trim()) : 0;
            return major * 1000 + minor;
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }
}
