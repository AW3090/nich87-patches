package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.voidhack.extension.applemusic.library.MusicReflection.call;

/** Bridges only local rules to PlaylistFragment. Apple owns the screen and the entire player. */
public final class SmartPlaylistResults {
    static final String ARGUMENT = "app.voidhack.smartPlaylistId";
    private static final String TAG = "SmartPlaylists";
    private static final Map<Object, SmartPlaylistResults> sessions = new WeakHashMap<>();
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private final WeakReference<Activity> owner;
    private final WeakReference<Object> model;
    // A page and its playback queue must use the same random selection.
    private final long seed = System.nanoTime();
    private SmartPlaylist rule;
    private final WeakReference<Object> fragment;
    private AtomicBoolean loadToken = new AtomicBoolean();
    private AtomicBoolean playToken = new AtomicBoolean();
    private Dialog recovery;
    private Object playlist;

    private SmartPlaylistResults(Activity activity, Object fragment, Object model, SmartPlaylist rule) {
        this.fragment = new WeakReference<>(fragment);
        owner = new WeakReference<>(activity);
        this.model = new WeakReference<>(model);
        this.rule = rule;
    }

    // Called when Apple's fragment reconnects to its view model, including after rotation.
    public static void bind(Object fragment, Object model, Bundle arguments) {
        clear(model);
        if (arguments == null || !arguments.containsKey(ARGUMENT)) return;
        try {
            Activity activity = (Activity) call(fragment, "requireActivity");
            String id = arguments.getString(ARGUMENT);
            for (SmartPlaylist rule : SmartPlaylistStore.saved(activity)) {
                if (!rule.id.equals(id)) continue;
                sessions.put(model, new SmartPlaylistResults(activity, fragment, model, rule));
                return;
            }
            fail(activity, "missing");
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot restore local playlist", error);
        }
    }

    public static void clear(Object model) {
        SmartPlaylistResults session = sessions.remove(model);
        if (session == null) return;
        session.loadToken.set(true);
        session.playToken.set(true);
        if (session.recovery != null) session.recovery.dismiss();
    }

    private boolean active(Activity activity) {
        Object page = fragment.get();
        if (sessions.get(model.get()) != this || page == null || activity.isFinishing()
                || activity.isDestroyed() || activity.isChangingConfigurations()) return false;
        try {
            return call(page, "getActivity") == activity && call(page, "getView") != null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return false;
        }
    }

    public static boolean local(Object model) {
        return sessions.containsKey(model);
    }

    public static boolean load(Object model) {
        SmartPlaylistResults session = sessions.get(model);
        if (session == null) return false;
        session.read(model, null, false, null);
        return true;
    }

    private static SmartPlaylistResults find(Object controller) {
        if (sessions.isEmpty()) return null;
        try {
            Object current = call(controller, "getPlaylist");
            if (current != null) {
                for (SmartPlaylistResults session : sessions.values()) {
                    if (session.playlist == current) return session;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot identify playlist", error);
        }
        return null;
    }

    public static boolean play(Object controller, boolean unused, View button) {
        SmartPlaylistResults session = find(controller);
        if (session == null) return false;
        String name = button.getResources().getResourceEntryName(button.getId());
        session.playFromPage(controller, null, name.startsWith("button_shuffle"));
        return true;
    }

    public static boolean select(Object controller, Object song) {
        SmartPlaylistResults session = find(controller);
        if (session == null) return false;
        session.playFromPage(controller, song, false);
        return true;
    }

    private void playFromPage(Object controller, Object song, boolean shuffle) {
        playToken.set(true);
        try {
            List<String> search = null;
            if ((Boolean) call(controller, "isInSearchMode")) {
                Object current = model.get();
                if (current == null || (Boolean) call(controller, "getHasNoSearchResults")) return;
                List<?> items = (List<?>) call(current, "getSearchResultItems");
                if (items == null || items.isEmpty()) return;
                search = new ArrayList<>(items.size());
                for (Object item : items) {
                    search.add((String) item.getClass().getMethod("getId").invoke(item));
                }
            }
            read(null, song == null ? null : MusicReflection.text(song, "getId"), shuffle, search);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot identify playlist selection", error);
        }
    }

    public static boolean manage(Object controller) {
        SmartPlaylistResults session = find(controller);
        if (session == null) return false;
        Activity activity = session.owner.get();
        if (activity == null || activity.isDestroyed() || activity.isFinishing()) return true;
        SmartPlaylist rule = session.rule;
        SmartPlaylistMenu.show(activity, rule, shuffle -> session.playFromPage(controller, null, shuffle),
                () -> session.edit(activity, null), () -> {
            Object model = session.model.get();
            if (model != null && session.active(activity)) load(model);
        }, activity::onBackPressed);
        return true;
    }

    private void edit(Activity activity, Runnable onAbandon) {
        if (!active(activity)) return;
        new SmartPlaylistEditor(activity, rule, updated -> {
            if (!active(activity)) return;
            if (!SmartPlaylistStore.update(activity, rule, updated)) {
                if (onAbandon != null) onAbandon.run();
                return;
            }
            rule = updated;
            Object current = model.get();
            if (current != null) load(current);
        }, onAbandon);
    }

    private void missingSource(Activity activity) {
        if (!active(activity) || (recovery != null && recovery.isShowing())) return;
        recovery = SmartPlaylistSheet.showConfirm(activity, rule.name,
                LibraryStrings.text(activity, "smart_missing"), false,
                () -> edit(activity, () -> missingSource(activity)),
                () -> { if (active(activity)) activity.onBackPressed(); },
                shown -> { if (recovery == shown) recovery = null; });
    }

    static void play(Activity activity, SmartPlaylist rule, boolean shuffle) {
        new SmartPlaylistResults(activity, null, null, rule).read(null, null, shuffle, null);
    }

    // A native playlist ID normally resolves the playback queue. This playlist has no
    // cloud or library ID, so give Apple the matching library items in display order.
    private void read(Object model, String selected, boolean shuffle, List<String> search) {
        Activity activity = owner.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        AtomicBoolean cancel = new AtomicBoolean();
        if (model != null) {
            loadToken.set(true);
            loadToken = cancel;
        } else {
            playToken = cancel;
        }
        SmartPlaylist rule = this.rule;
        worker.execute(() -> {
            try {
                List<SmartPlaylistLibrary.Track> tracks = SmartPlaylistLibrary.read(rule, cancel, seed);
                if (cancel.get()) return;
                if (model != null) {
                    SmartPlaylistMedia page = new SmartPlaylistMedia(rule, tracks, cancel, SmartPlaylistStore.artworkUrl(activity, rule));
                    post(activity, cancel, () -> {
                        try {
                            if (recovery != null) recovery.dismiss();
                            playlist = page.playlist;
                            page.submit(model);
                            if (tracks.isEmpty()) announce(activity, "smart_empty");
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            Log.w(TAG, "Cannot display local playlist", error);
                            fail(activity, "failed");
                        }
                    });
                    return;
                }

                SmartPlaylistQueue queue = new SmartPlaylistQueue(tracks, search, selected);
                if (queue.start < 0) {
                    post(activity, cancel, () -> announce(activity,
                            tracks.isEmpty() ? "smart_empty" : "smart_unavailable"));
                    return;
                }
                Object provider = SmartPlaylistQueue.prepare(queue.songs, queue.start, shuffle);
                activity.runOnUiThread(() -> {
                    if (cancel.get() || activity.isFinishing() || activity.isDestroyed()) {
                        SmartPlaylistQueue.release(provider);
                    } else if (!RecommendationPlayback.playLibrary(activity, provider)) {
                        announce(activity, "playback_play_failed");
                    }
                });
            } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError error) {
                if (cancel.get()) return;
                Log.w(TAG, "Cannot read local playlist", error);
                String code = error instanceof LibraryFailure ? ((LibraryFailure) error).resource : "";
                String key = "missing".equals(code) || "changed".equals(code) ? code : "failed";
                post(activity, cancel, () -> {
                    if (model != null && "missing".equals(key)) missingSource(activity);
                    else if (model != null) fail(activity, key);
                    else announce(activity, "smart_" + key);
                });
            }
        });
    }

    private static void post(Activity activity, AtomicBoolean cancel, Runnable task) {
        activity.runOnUiThread(() -> {
            if (!cancel.get() && !activity.isFinishing() && !activity.isDestroyed()) task.run();
        });
    }

    private static void fail(Activity activity, String key) {
        announce(activity, "smart_" + key);
        activity.getWindow().getDecorView().post(activity::onBackPressed);
    }

    private static void announce(Activity activity, String message) {
        Toast.makeText(activity, LibraryStrings.text(activity, message), Toast.LENGTH_LONG).show();
    }
}
