package com.gathin.tvhome;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Watches what the apps in config.json "history_apps" (YouTube by default) are playing, through their media
 * sessions, and records it in {@link History}. A notification listener only because Android hands out the list of
 * media sessions to those; notifications themselves are not read. Enabled with adb:
 * {@code cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.MediaWatchService}.
 */
public class MediaWatchService extends NotificationListenerService {

    private static final String TAG = "CleanYourTV";

    private MediaSessionManager sessions;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<MediaController, MediaController.Callback> watched = new HashMap<>();
    private final MediaSessionManager.OnActiveSessionsChangedListener changed = this::track;
    private String lastLoggedTitle;
    /** Title and picture last written, so a thumbnail is saved again only when the picture really changed. */
    private String lastArtKey;

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sessions = getSystemService(MediaSessionManager.class);
        ComponentName me = new ComponentName(this, MediaWatchService.class);
        try {
            sessions.addOnActiveSessionsChangedListener(changed, me, handler);
            track(sessions.getActiveSessions(me));
        } catch (SecurityException e) {
            Log.w(TAG, "media watch: " + e.getMessage());
        }
    }

    @Override
    public void onListenerDisconnected() {
        if (sessions != null) sessions.removeOnActiveSessionsChangedListener(changed);
        for (Map.Entry<MediaController, MediaController.Callback> e : watched.entrySet()) {
            e.getKey().unregisterCallback(e.getValue());
        }
        watched.clear();
        super.onListenerDisconnected();
    }

    private void track(List<MediaController> controllers) {
        if (controllers == null) return;
        List<String> apps = History.apps(this);
        for (MediaController old : new ArrayList<>(watched.keySet())) {
            boolean alive = false;
            for (MediaController c : controllers) if (c.getSessionToken().equals(old.getSessionToken())) alive = true;
            if (!alive) {
                old.unregisterCallback(watched.remove(old));
            }
        }
        for (MediaController c : controllers) {
            if (!apps.contains(c.getPackageName())) continue;
            boolean known = false;
            for (MediaController w : watched.keySet()) if (w.getSessionToken().equals(c.getSessionToken())) known = true;
            if (known) continue;
            MediaController.Callback cb = new MediaController.Callback() {
                @Override
                public void onMetadataChanged(MediaMetadata metadata) {
                    record(c);
                }

                @Override
                public void onPlaybackStateChanged(PlaybackState state) {
                    record(c);
                }
            };
            c.registerCallback(cb, handler);
            watched.put(c, cb);
            record(c);
        }
    }

    private void record(MediaController c) {
        MediaMetadata m = c.getMetadata();
        PlaybackState st = c.getPlaybackState();
        if (m == null || st == null) return;
        int s = st.getState();
        if (s != PlaybackState.STATE_PLAYING && s != PlaybackState.STATE_PAUSED && s != PlaybackState.STATE_STOPPED) return;
        String title = first(m, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
        if (TextUtils.isEmpty(title)) return;
        String subtitle = first(m, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST,
                MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        String mediaId = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (!title.equals(lastLoggedTitle)) {
            lastLoggedTitle = title;
            StringBuilder keys = new StringBuilder();
            for (String k : m.keySet()) {
                CharSequence v = m.getText(k);
                keys.append(k.replace("android.media.metadata.", "")).append('=')
                        .append(v == null ? "(non-text)" : v.length() > 60 ? v.subSequence(0, 60) : v).append("; ");
            }
            android.os.Bundle extras = c.getExtras();
            android.os.Bundle stExtras = st.getExtras();
            Log.i(TAG, "media watch: " + c.getPackageName() + " " + keys
                    + "extras=" + (extras == null ? "-" : extras.keySet())
                    + " stateExtras=" + (stExtras == null ? "-" : stExtras.keySet())
                    + " queue=" + (c.getQueue() == null ? 0 : c.getQueue().size()));
        }
        Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        long duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        String artKey = art == null ? null : title + "\n" + art.getGenerationId() + "x" + art.getWidth();
        final boolean newArt = artKey != null && !artKey.equals(lastArtKey);
        if (newArt) lastArtKey = artKey;
        final Bitmap image = newArt ? art.copy(art.getConfig() != null ? art.getConfig() : Bitmap.Config.ARGB_8888, false) : null;
        final String sub = subtitle;
        final long position = st.getPosition();
        new Thread(() -> History.record(this, c.getPackageName(), title, sub, mediaId, duration, position, image, newArt),
                "history").start();
    }

    private static String first(MediaMetadata m, String... keys) {
        for (String k : keys) {
            CharSequence v = m.getText(k);
            if (v != null && v.length() > 0) return v.toString();
        }
        return null;
    }
}
