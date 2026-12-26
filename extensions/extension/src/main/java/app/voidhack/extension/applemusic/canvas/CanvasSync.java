package app.voidhack.extension.applemusic.canvas;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import app.voidhack.extension.applemusic.library.CanvasDownloads;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Preloads Canvas videos for downloaded songs. */
final class CanvasSync {
    private static final AtomicBoolean running = new AtomicBoolean();

    private static boolean allowed(Context c, boolean manual) {
        if (!CanvasSettings.networkAllowed(c) || !CanvasSettings.preferences(c).getBoolean("auto_sync", true)) return false;
        return manual || CanvasSettings.preferences(c).getBoolean("offline", true) && !CanvasSettings.pausedBySaver(c);
    }

    static void start(Context context, SpotifyToken.Session session, boolean manual) {
        if (!session.current(context) || !running.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            String message;
            try {
                if (!session.current(app)) return;
                List<String[]> songs = CanvasDownloads.downloaded();
                int done = 0;
                for (String[] song : songs) {
                    if (!session.current(app) || !allowed(app, manual)) break;
                    CanvasCache.Track track = new CanvasCache.Track(song[3], song[0], song[1], Long.parseLong(song[2]));
                    if (!AppleArt.has(app, track.mediaId, track.title, track.artist, track.duration)) {
                        if (!session.current(app) || !allowed(app, manual)) break;
                        CanvasCache.fetch(app, session, track, manual);
                        if (!session.current(app) || !allowed(app, manual)) break;
                    }
                    done++;
                }
                message = CanvasText.format(app, "synced", done, songs.size());
                if (done < songs.size() && !CanvasSettings.networkAllowed(app))
                    message += " " + CanvasText.network(app);
            } catch (Exception e) {
                android.util.Log.w("Canvas", "offline sync failed", e);
                message = CanvasText.error(app, e, "sync_failed");
            } finally {
                running.set(false);
            }
            String text = message;
            if (manual) new Handler(Looper.getMainLooper()).post(() -> {
                if (session.current(app)) Toast.makeText(app, text, Toast.LENGTH_LONG).show();
            });
        }, "canvas-sync").start();
    }
}
