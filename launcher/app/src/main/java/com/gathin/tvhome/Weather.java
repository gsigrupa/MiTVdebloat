package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Locale;

/**
 * Current weather for one place set in config.json ("weather_lat", "weather_lon", optional "weather_label"),
 * from Open-Meteo (no key, no account). Only the coordinates leave the TV. The last reading is cached so the
 * header shows it at once after a restart, and a reading older than {@link #STALE_MS} is fetched again.
 */
final class Weather {

    static final long STALE_MS = 30 * 60_000L;
    private static final String PREFS = "weather";

    static final class Place {
        final double lat;
        final double lon;
        final String label;

        Place(double lat, double lon, String label) {
            this.lat = lat;
            this.lon = lon;
            this.label = label;
        }
    }

    static final class Now {
        final int tempC;
        final int code;
        final boolean day;
        final long fetchedAt;

        Now(int tempC, int code, boolean day, long fetchedAt) {
            this.tempC = tempC;
            this.code = code;
            this.day = day;
            this.fetchedAt = fetchedAt;
        }

        boolean stale() {
            return System.currentTimeMillis() - fetchedAt > STALE_MS;
        }
    }

    private Weather() {
    }

    /** Blocking: call off the main thread. */
    static Now fetch(Place p) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,weather_code,is_day&timezone=auto", p.lat, p.lon);
        JSONObject current = new JSONObject(Net.get(url, 16 * 1024)).getJSONObject("current");
        return new Now((int) Math.round(current.getDouble("temperature_2m")), current.getInt("weather_code"),
                current.optInt("is_day", 1) == 1, System.currentTimeMillis());
    }

    static void save(Context ctx, Now n) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("temp", n.tempC).putInt("code", n.code).putBoolean("day", n.day)
                .putLong("at", n.fetchedAt).apply();
    }

    static Now load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.contains("at")) return null;
        return new Now(p.getInt("temp", 0), p.getInt("code", 0), p.getBoolean("day", true), p.getLong("at", 0));
    }

    /** WMO weather interpretation codes, as Open-Meteo sends them. */
    static int icon(Now n) {
        int c = n.code;
        if (c == 0) return n.day ? R.drawable.ic_wx_clear_day : R.drawable.ic_wx_clear_night;
        if (c == 1 || c == 2) return n.day ? R.drawable.ic_wx_partly_day : R.drawable.ic_wx_partly_night;
        if (c == 3) return R.drawable.ic_wx_cloud;
        if (c == 45 || c == 48) return R.drawable.ic_wx_fog;
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return R.drawable.ic_wx_snow;
        if (c >= 95) return R.drawable.ic_wx_storm;
        if (c >= 51 && c <= 82) return R.drawable.ic_wx_rain;
        return R.drawable.ic_wx_cloud;
    }

    static int description(int c) {
        if (c == 0) return R.string.wx_clear;
        if (c == 1) return R.string.wx_mostly_clear;
        if (c == 2) return R.string.wx_partly_cloudy;
        if (c == 3) return R.string.wx_overcast;
        if (c == 45 || c == 48) return R.string.wx_fog;
        if (c >= 51 && c <= 57) return R.string.wx_drizzle;
        if ((c >= 61 && c <= 67) || (c >= 80 && c <= 82)) return R.string.wx_rain;
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return R.string.wx_snow;
        if (c >= 95) return R.string.wx_storm;
        return R.string.wx_overcast;
    }
}
