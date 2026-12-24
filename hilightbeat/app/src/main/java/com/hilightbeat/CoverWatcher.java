package com.hilightbeat;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;

/**
 * Android only shows other apps' song covers to a notification listener, so this is one.
 * It overrides nothing: no notification is ever read.
 */
public class CoverWatcher extends NotificationListenerService {
    static boolean allowed(Context context) {
        return context.getSystemService(android.app.NotificationManager.class)
                .isNotificationListenerAccessGranted(new ComponentName(context, CoverWatcher.class));
    }

    /** Colors of the playing song's cover, or null if there is none to use. */
    static int[] colors(Context context) {
        if (!allowed(context)) return null;
        MediaSessionManager sessions = context.getSystemService(MediaSessionManager.class);
        for (MediaController c : sessions.getActiveSessions(new ComponentName(context, CoverWatcher.class))) {
            PlaybackState state = c.getPlaybackState();
            MediaMetadata song = c.getMetadata();
            if (song == null || state == null || state.getState() != PlaybackState.STATE_PLAYING) continue;
            Bitmap art = song.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = song.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = song.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (art == null) return null;
            // hardware bitmaps cannot be read directly
            Bitmap copy = art.copy(Bitmap.Config.ARGB_8888, false);
            Bitmap small = Bitmap.createScaledBitmap(copy, 48, 48, true);
            int[] pixels = new int[48 * 48];
            small.getPixels(pixels, 0, 48, 0, 0, 48, 48);
            return CoverColors.pick(pixels);
        }
        return null;
    }
}
