package com.gathin.tvhome;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;

/**
 * The launcher's only way onto the network. Android's INTERNET permission is all or nothing, so the limit
 * lives here: HTTPS only, fixed lists of hosts, no redirects, short timeouts and a size cap. Nothing else in
 * the app opens a connection, and nothing is sent but the request line (no device data, no identifiers).
 */
final class Net {

    private static final String TAG = "CleanYourTV";

    /** Hosts for data. Add one here only with a reason next to it. */
    private static final Set<String> DATA_HOSTS = hosts(
            "api.open-meteo.com"   // weather for the header (Weather), no key, no account
    );

    /**
     * Hosts for Continue watching artwork (WatchNextRow): the image CDNs of the streaming apps on this TV, as their
     * Watch Next entries name them. An entry starting with "." matches that domain's subdomains (Netflix serves
     * artwork from numbered CDN nodes such as occ-0-1433-1432.1.nflxso.net).
     */
    private static final Set<String> IMAGE_HOSTS = hosts(
            ".nflxso.net",                       // Netflix
            "images-eu.ssl-images-amazon.com",   // Prime Video
            "disney.images.edge.bamgrid.com",    // Disney+
            "thumb.canalplus.pro",               // CANAL+
            "i.ytimg.com"                        // YouTube
    );

    private Net() {
    }

    private static Set<String> hosts(String... names) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
    }

    /** GET a small text resource from a data host, at most {@code maxBytes}. */
    static String get(String address, int maxBytes) throws IOException {
        return new String(fetch(address, DATA_HOSTS, maxBytes), StandardCharsets.UTF_8);
    }

    /**
     * GET an image, at most {@code maxBytes}: from an artwork host, or from any HTTPS host when {@code anyHost}
     * (the entry came from an app the owner listed in config.json artwork_apps).
     */
    static byte[] image(String address, int maxBytes, boolean anyHost) throws IOException {
        return fetch(address, anyHost ? null : IMAGE_HOSTS, maxBytes);
    }

    private static boolean matches(Set<String> allowed, String host) {
        if (host == null || host.isEmpty()) return false;
        if (allowed.contains(host)) return true;
        for (String entry : allowed) {
            if (entry.startsWith(".") && host.endsWith(entry) && host.length() > entry.length()) return true;
        }
        return false;
    }

    private static byte[] fetch(String address, Set<String> allowed, int maxBytes) throws IOException {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol()) || (allowed != null && !matches(allowed, url.getHost()))) {
            Log.i(TAG, "net: host not allowed: " + url.getProtocol() + "://" + url.getHost());
            throw new IOException("host not allowed: " + url.getHost());
        }
        HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "CleanYourTV");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " " + url.getPath());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > maxBytes) throw new IOException("response larger than " + maxBytes);
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }
}
