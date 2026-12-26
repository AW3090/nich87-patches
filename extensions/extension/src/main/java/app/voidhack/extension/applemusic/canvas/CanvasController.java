package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import app.voidhack.extension.applemusic.canvas.CanvasCache.Track;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CanvasController implements Application.ActivityLifecycleCallbacks, Runnable {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final CanvasController SELF = new CanvasController();

    private WeakReference<Activity> activity = new WeakReference<>(null);
    // A fresh Track instance also distinguishes two lookups for the same recording after reload.
    private volatile Track current;
    private boolean resumed, pendingLookup, pendingCanvas, skippedForNetwork;
    private static final long RETRY_MS = 10_000;
    private long retryAt;
    private final Runnable retry = () -> {
        if (pendingCanvas && activeActivity() != null) findCanvas(current);
    };
    private String url;
    private CanvasStage stage;
    private boolean synced, retried, skippedForSaver;
    private static final ExecutorService ART = Executors.newSingleThreadExecutor();
    private static final ExecutorService PREFETCH = Executors.newSingleThreadExecutor();

    public static void init(Application app) {
        SpotifyToken.init(app);
        app.registerActivityLifecycleCallbacks(SELF);
    }

    /** Whether the player controls are hidden for Canvas. */
    public static boolean isPlayerHidden() {
        return PlayerGestures.stage != null && PlayerGestures.stage.isHidden();
    }

    /** Replaces calls to MediaSession.setMetadata. */
    public static void setMetadata(MediaSession session, MediaMetadata m) {
        session.setMetadata(m);
        if (m == null) return;
        PlayerGestures.session = new WeakReference<>(session);
        String title = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (title == null || artist == null) return;
        String mediaId = m.getString("com.apple.android.music.playback.metadata.METADATA_KEY_MEDIA_ID");
        MAIN.post(() -> SELF.onTrack(mediaId, title, artist, m.getLong(MediaMetadata.METADATA_KEY_DURATION)));
    }

    private void onTrack(String mediaId, String title, String artist, long durationMs) {
        Track track = new Track(mediaId, title, artist, durationMs);
        if (current != null && track.key.equals(current.key)) {
            if (pendingCanvas) retry.run();
            return;
        }
        MAIN.removeCallbacks(retry);
        retryAt = 0;
        current = track;
        url = null;
        retried = skippedForSaver = skippedForNetwork = pendingCanvas = false;
        Lyrics.clear();
        if (!PlayerGestures.holdingCanvas()) remove();
        pendingLookup = true;
        startLookup();
        showNow();
    }

    private void startLookup() {
        Activity a = activeActivity();
        if (a == null || !pendingLookup) return;
        pendingLookup = false;
        Track track = current;
        Context app = a.getApplicationContext();
        Lyrics.load(app, track);
        // Apple animated artwork takes priority and leaves the controls visible.
        ART.execute(() -> {
            if (track != current) return;
            boolean apple = AppleArt.has(app, track.mediaId, track.title, track.artist, track.duration);
            MAIN.post(() -> {
                if (track != current) return;
                if (!apple && CanvasSettings.preferences(app).getBoolean("enabled", true)) findCanvas(track);
                else showNow();
            });
        });
    }

    private boolean foreignMotion;

    /**
     * If the album has no animated art, the visible animation belongs to the playlist.
     * Keep the previous decision until the new result arrives to avoid flicker.
     */
    static boolean blocksForeignMotion(Context c) {
        Track track = SELF.current;
        if (track == null) return false;
        int known = AppleArt.known(c, track.mediaId, track.title, track.artist, track.duration);
        if (known != 0) SELF.foreignMotion = known < 0;
        return SELF.foreignMotion;
    }

    private void findCanvas(Track track) {
        Activity a = activeActivity();
        MAIN.removeCallbacks(retry);
        pendingCanvas = true;
        if (a == null) return;
        long wait = retryAt - SystemClock.elapsedRealtime();
        if (wait > 0) {
            MAIN.postDelayed(retry, wait);
            return;
        }
        pendingCanvas = false;
        retryAt = 0;
        Context app = a.getApplicationContext();
        SharedPreferences p = CanvasSettings.preferences(app);
        skippedForSaver = CanvasSettings.pausedBySaver(app);
        if (skippedForSaver || !p.getBoolean("enabled", true)) return;
        // Saved videos work offline without a Spotify login.
        url = CanvasCache.get(app, track);
        if (url != null) {
            showNow();
            return;
        }
        skippedForNetwork = !CanvasSettings.networkAllowed(app);
        if (skippedForNetwork || !CanvasSettings.loggedIn(app)) return;
        SpotifyToken.get(a, false, session -> IO.execute(() -> {
            if (track != current || !session.current(app)) return;
            // Check downloaded songs once per app session.
            if (!synced && p.getBoolean("offline", true) && p.getBoolean("auto_sync", true)
                    && CanvasSettings.networkAllowed(app)) {
                synced = true;
                CanvasSync.start(app, session, false);
            }
            try {
                String found = SpotifyCanvasClient.find(app, session.token, track.title, track.artist, track.duration);
                if (track != current || !session.current(app)) return;
                if (found != null && p.getBoolean("offline", true)) saveQuietly(app, session, track, found);
                MAIN.post(() -> {
                    if (track != current || !session.current(app)) return;
                    url = found;
                    showNow();
                    prefetchNext(session);
                    toast(CanvasText.get(app, found == null ? "missing" : "found"));
                });
            } catch (Exception e) {
                android.util.Log.w("Canvas", "lookup failed", e);
                MAIN.post(() -> {
                    if (track != current || !session.current(app)) return;
                    // Refresh a rejected token and retry once.
                    boolean rejected = e instanceof CanvasFailure failure && failure.status == 401;
                    if (!retried && rejected && SpotifyToken.invalidate(session.token)) {
                        retried = true;
                        findCanvas(track);
                        return;
                    }
                    skippedForNetwork = !CanvasSettings.networkAllowed(app);
                    if (!skippedForNetwork && !rejected && e instanceof java.io.IOException) allowRetry();
                    toast(skippedForNetwork ? CanvasText.network(app) : CanvasText.error(app, e, "error"));
                });
            }
        }), failure -> {
            if (track != current) return;
            if (failure == SpotifyToken.Failure.CANCELLED) {
                pendingCanvas = true;
                // Rotation can resume the new owner before the old WebView is destroyed.
                MAIN.post(retry);
                return;
            }
            if (failure == SpotifyToken.Failure.TIMEOUT || failure == SpotifyToken.Failure.ERROR) allowRetry();
            toast(CanvasText.loginFailure(app, failure));
        });
    }

    // Retry only on another metadata event or resume, even if the last failure was immediate.
    private void allowRetry() {
        retryAt = SystemClock.elapsedRealtime() + RETRY_MS;
        pendingCanvas = true;
    }

    private Activity activeActivity() {
        Activity a = activity.get();
        return resumed && a != null && !a.isFinishing() && !a.isDestroyed() ? a : null;
    }

    private void showNow() {
        if (activeActivity() == null) return;
        MAIN.removeCallbacks(this);
        MAIN.post(this);
    }

    static void holdReleased() {
        SELF.showNow();
    }

    // Prefetch the next Canvas when Apple Music exposes its queue.
    private void prefetchNext(SpotifyToken.Session login) {
        Activity a = activeActivity();
        MediaSession session = PlayerGestures.session.get();
        if (a == null || session == null || CanvasSettings.pausedBySaver(a) || !CanvasSettings.preferences(a).getBoolean("offline", true)
                || !CanvasSettings.networkAllowed(a)) return;
        List<MediaSession.QueueItem> queue = session.getController().getQueue();
        PlaybackState state = session.getController().getPlaybackState();
        if (queue == null || state == null) return;
        for (int i = 0; i + 1 < queue.size(); i++) {
            if (queue.get(i).getQueueId() != state.getActiveQueueItemId()) continue;
            MediaDescription next = queue.get(i + 1).getDescription();
            if (next.getTitle() == null || next.getSubtitle() == null) return;
            Context app = a.getApplicationContext();
            PREFETCH.execute(() -> {
                try {
                    Track track = new Track(next.getMediaId(), next.getTitle().toString(), next.getSubtitle().toString(), 0);
                    if (login.current(app) && CanvasCache.canSave(app, track, false)
                            && CanvasSettings.networkAllowed(app)
                            && !AppleArt.has(app, track.mediaId, track.title, track.artist, track.duration))
                        CanvasCache.fetch(app, login, track, false);
                } catch (Exception e) {
                    android.util.Log.w("Canvas", "prefetch failed", e);
                }
            });
            return;
        }
    }

    // Now Playing can be recreated at any time.
    @Override public void run() {
        Activity a = activeActivity();
        if (a == null) return;
        boolean saver = CanvasSettings.pausedBySaver(a);
        boolean enabled = CanvasSettings.preferences(a).getBoolean("enabled", true);
        boolean holding = PlayerGestures.holdingCanvas();
        // During a swipe, the visible video can still belong to the previous track.
        String visible = holding && stage != null ? stage.url : url;
        boolean playable = enabled && !saver && visible != null && (visible.startsWith("file:")
                || CanvasSettings.loggedIn(a) && CanvasSettings.networkAllowed(a));
        if (holding) {
            if (!playable) remove();
            MAIN.postDelayed(this, 100);
            return;
        }
        int id = Ids.of(a, "artwork_container");
        View host = id == 0 ? null : a.findViewById(id);
        ViewGroup root = playerRoot(a, host);
        if ((skippedForSaver && !saver) || (skippedForNetwork && CanvasSettings.networkAllowed(a))) {
            reload();
            return;
        }
        boolean allowed = !CanvasStage.isWide(a)
            || CanvasSettings.preferences(a).getBoolean("wide_canvas", false);
        if (playable && allowed) {
            if (root != null && (stage == null || stage.root != root || !stage.url.equals(url))) {
                remove();
                stage = new CanvasStage(a, root, url);
            }
        } else remove();
        MAIN.postDelayed(this, 300);
    }

    /** Repeat the current lookup after a settings or account change. */
    static void reload() {
        Track track = SELF.current;
        if (track == null) return;
        SELF.current = null;
        SELF.onTrack(track.mediaId, track.title, track.artist, track.duration);
    }

    private static void saveQuietly(Context app, SpotifyToken.Session session, Track track, String found) {
        PREFETCH.execute(() -> {
            try {
                CanvasCache.save(app, session, track, found, false);
            } catch (Exception e) {
                android.util.Log.w("Canvas", "save failed", e);
            }
        });
    }

    private void toast(String text) {
        Activity a = activeActivity();
        if (a != null && CanvasSettings.preferences(a).getBoolean("toasts", true))
            android.widget.Toast.makeText(a, text, android.widget.Toast.LENGTH_LONG).show();
    }

    private void remove() {
        if (stage != null) stage.release();
        stage = null;
    }

    private static ViewGroup playerRoot(Activity a, View from) {
        int id = Ids.of(a, "player_root");
        for (Object v = from; id != 0 && v instanceof View; v = ((View) v).getParent())
            if (((View) v).getId() == id && v instanceof ViewGroup) return (ViewGroup) v;
        return null;
    }

    @Override public void onActivityResumed(Activity a) {
        if (activity.get() != a) remove();
        activity = new WeakReference<>(a);
        resumed = true;
        PlayerGestures.install(a);
        if (pendingLookup) startLookup();
        else if (pendingCanvas) findCanvas(current);
        showNow();
    }

    @Override public void onActivityPaused(Activity a) {
        if (activity.get() != a) return;
        resumed = false;
        PlayerGestures.releaseHold(a);
        MAIN.removeCallbacks(this);
        remove();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {
        if (activity.get() == a) {
            onActivityPaused(a);
            activity.clear();
        }
        PlayerGestures.detach(a);
        SpotifyToken.detach(a);
    }
}
