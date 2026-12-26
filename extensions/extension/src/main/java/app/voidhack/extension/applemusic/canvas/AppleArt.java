package app.voidhack.extension.applemusic.canvas;

import android.content.Context;
import android.content.SharedPreferences;
import app.voidhack.extension.applemusic.library.AppleLyricsSource;

/** Prefer Apple Music animated artwork to Spotify Canvas. */
final class AppleArt {
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static String key(String mediaId, String title, String artist, long durationMs) {
        if (AppleLyricsSource.isCatalogId(mediaId)) return "song:" + mediaId;
        if ((mediaId == null || mediaId.isEmpty()) && durationMs <= 0) return title + "\n" + artist;
        long roundedMs = Math.max(0, durationMs) / 1000 * 1000;
        return AppleLyricsSource.recordingKey(mediaId, title, artist, roundedMs);
    }

    /** Returns 1 for available, -1 for unavailable and 0 for unknown. */
    static int known(Context c, String mediaId, String title, String artist, long durationMs) {
        return Long.signum(c.getSharedPreferences("voidhack_apple_art", Context.MODE_PRIVATE)
                .getLong(key(mediaId, title, artist, durationMs), 0));
    }

    /** Check off the main thread and use any cached result if the network fails. */
    static boolean has(Context c, String mediaId, String title, String artist, long durationMs) {
        SharedPreferences seen = c.getSharedPreferences("voidhack_apple_art", Context.MODE_PRIVATE);
        String key = key(mediaId, title, artist, durationMs);
        // The sign records availability and the magnitude records the time of the check.
        long saved = seen.getLong(key, 0);
        if (saved != 0 && System.currentTimeMillis() - Math.abs(saved) < (saved > 0 ? 30 : 7) * DAY)
            return saved > 0;
        if (!CanvasSettings.networkAllowed(c)) return saved > 0;
        try {
            Boolean found = AppleLyricsSource.hasAnimatedArt(mediaId, title, artist, durationMs);
            if (found == null) return false;
            seen.edit().putLong(key, found ? System.currentTimeMillis() : -System.currentTimeMillis()).apply();
            return found;
        } catch (Exception e) {
            android.util.Log.w("Canvas", "animated art check failed", e);
            return saved > 0;
        }
    }
}
