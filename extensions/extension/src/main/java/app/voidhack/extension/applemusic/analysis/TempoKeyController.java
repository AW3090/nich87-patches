package app.voidhack.extension.applemusic.analysis;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import app.voidhack.extension.applemusic.canvas.CanvasController;
import app.voidhack.extension.applemusic.glass.LiquidGlass;
import app.voidhack.extension.applemusic.library.AppleLyricsSource;
import app.voidhack.extension.applemusic.library.LibraryStrings;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shows tempo and key below the Lossless badge in Now Playing. */
public final class TempoKeyController
        implements Application.ActivityLifecycleCallbacks, Runnable, ViewTreeObserver.OnPreDrawListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final TempoKeyController SELF = new TempoKeyController();
    private static final long RETRY_MS = 30_000;

    private final LruCache<String, String> cache = new LruCache<>(200);
    private final int[] at = new int[2], base = new int[2];
    private WeakReference<Activity> activity = new WeakReference<>(null);
    private WeakReference<TextView> label = new WeakReference<>(null);
    private volatile Context appContext;
    private volatile int generation;
    private String key = "", text = "";
    private long retryAt;
    private MediaMetadata metadata;
    private MediaController controller;
    private View watched;
    private View lastPage;
    private int controlsWidth, controlsHeight;
    private float visibility = 1f;
    /** Distance from the top of the controls to the bottom of the Lossless badge. */
    private float badgeDrop = -1f;
    private long lastFrame;

    public static boolean enabled(Context context) {
        return preferences(context).getBoolean("show_tempo_key", false);
    }

    public static void setEnabled(Context context, boolean on) {
        preferences(context).edit().putBoolean("show_tempo_key", on).apply();
        SELF.onMetadata(SELF.metadata);
    }

    private static android.content.SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("voidhack_appearance", Context.MODE_PRIVATE);
    }

    public static String title(Context context) {
        return LibraryStrings.isJapanese(context) ? "テンポとキーを表示" : "Show tempo and key";
    }

    public static String summary(Context context) {
        return LibraryStrings.isJapanese(context)
                ? "ロスレスバッジの下にBPMとキーを表示します"
                : "Show BPM and musical key below the Lossless badge.";
    }

    public static void init(Application app) {
        SELF.appContext = app;
        app.registerActivityLifecycleCallbacks(SELF);
    }

    /** Called immediately after the app creates its MediaSession. */
    public static void observe(Context context, MediaSession session) {
        SELF.appContext = context.getApplicationContext();
        MediaController controller = session.getController();
        controller.registerCallback(new MediaController.Callback() {
            @Override public void onMetadataChanged(MediaMetadata metadata) {
                SELF.controller = controller;
                SELF.onMetadata(metadata);
            }
        }, MAIN);
        MAIN.post(() -> {
            MediaMetadata current = controller.getMetadata();
            if (current == null) return;
            SELF.controller = controller;
            SELF.onMetadata(current);
        });
    }

    private void clearTrack() {
        generation++;
        key = text = "";
        retryAt = 0;
        hideLabel();
    }

    private void onMetadata(MediaMetadata m) {
        metadata = m;
        if (m == null || appContext == null || !enabled(appContext)) {
            clearTrack();
            return;
        }
        String title = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (title == null || artist == null) {
            clearTrack();
            return;
        }
        String mediaId = m.getString("com.apple.android.music.playback.metadata.METADATA_KEY_MEDIA_ID");
        long duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        // Retry library searches when the duration arrives or changes.
        String next = AppleLyricsSource.recordingKey(mediaId, title, artist, duration);
        String cacheKey = AppleLyricsSource.isCatalogId(mediaId) ? mediaId : next;
        if (next.equals(key) && (retryAt == 0 || SystemClock.elapsedRealtime() < retryAt)) return;
        int request = ++generation;
        key = next;
        retryAt = 0;
        String cached = cache.get(cacheKey);
        text = cached == null ? "" : cached;
        invalidate();
        if (cached != null) {
            prefetchNeighbours(request);
            return;
        }
        IO.execute(() -> {
            if (!current(request)) return;
            try {
                String found = TempoKeyText.format(
                        AppleLyricsSource.analysis(mediaId, title, artist, duration));
                MAIN.post(() -> {
                    if (!current(request)) return;
                    if (!found.isEmpty()) cache.put(cacheKey, found);
                    text = found;
                    invalidate();
                    prefetchNeighbours(request);
                });
            } catch (Exception e) {
                android.util.Log.w("TempoKey", "analysis lookup failed", e);
                MAIN.post(() -> {
                    if (current(request)) retryAt = SystemClock.elapsedRealtime() + RETRY_MS;
                });
            }
        });
    }

    // Queued work and late results must not outlive a track change or a settings toggle.
    private boolean current(int request) {
        return request == generation && enabled(appContext);
    }

    // Prefetch adjacent songs so their labels are ready during a swipe.
    private void prefetchNeighbours(int request) {
        if (controller == null || !current(request)) return;
        List<MediaSession.QueueItem> queue = controller.getQueue();
        PlaybackState state = controller.getPlaybackState();
        if (queue == null || state == null) return;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getQueueId() != state.getActiveQueueItemId()) continue;
            for (int j : new int[] {i + 1, i - 1}) {
                if (j < 0 || j >= queue.size()) continue;
                MediaDescription song = queue.get(j).getDescription();
                String mediaId = song.getMediaId();
                if (!AppleLyricsSource.isCatalogId(mediaId) || cache.get(mediaId) != null) continue;
                IO.execute(() -> {
                    if (!current(request)) return;
                    try {
                        String found = TempoKeyText.format(AppleLyricsSource.analysis(mediaId, "", "", 0));
                        if (!found.isEmpty()) cache.put(mediaId, found);
                    } catch (Exception e) {
                        android.util.Log.w("TempoKey", "prefetch failed", e);
                    }
                });
            }
            return;
        }
    }

    // Now Playing can be recreated at any time.
    @Override public void run() {
        Activity a = activity.get();
        if (a == null) return;
        if (retryAt != 0 && SystemClock.elapsedRealtime() >= retryAt) onMetadata(metadata);
        View decor = a.getWindow().getDecorView();
        if (watched != decor) {
            unwatch();
            watched = decor;
            decor.getViewTreeObserver().addOnPreDrawListener(this);
            decor.invalidate();
        }
        MAIN.postDelayed(this, 300);
    }

    // Keep the label aligned with the title as the player moves.
    @Override public boolean onPreDraw() {
        Activity a = activity.get();
        if (a != null) draw(a);
        return true;
    }

    private void unwatch() {
        if (watched != null) watched.getViewTreeObserver().removeOnPreDrawListener(this);
        watched = null;
        lastPage = null;
    }

    private void invalidate() {
        if (watched != null) watched.invalidate();
    }

    private void hideLabel() {
        TextView view = label.get();
        if (view != null) view.setVisibility(View.INVISIBLE);
    }

    private void draw(Activity a) {
        if (text.isEmpty() || !enabled(a)
                || !(find(a, a.getWindow().getDecorView(), "player_root") instanceof ViewGroup root)) {
            hideLabel();
            return;
        }
        // Hidden tabs remain in the host and share the same control IDs.
        View host = find(a, root, "player_fragments_host");
        View page = host == null ? root : LiquidGlass.currentPlayerPage(host);
        View controls = page == null ? null : find(a, page, "player_controls");
        if (controls == null || !controls.isShown()) {
            hideLabel();
            return;
        }
        if (lastPage != page || controlsWidth != controls.getWidth() || controlsHeight != controls.getHeight()) {
            lastPage = page;
            controlsWidth = controls.getWidth();
            controlsHeight = controls.getHeight();
            badgeDrop = -1f;
        }
        TextView view = label.get();
        float d = a.getResources().getDisplayMetrics().density;
        if (view == null || view.getParent() != root) {
            if (view != null && view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
            view = new TextView(a);
            view.setTextSize(13);
            view.setTextColor(0xB3FFFFFF);
            view.setShadowLayer(4 * d, 0, d, 0x66000000);
            view.setSingleLine(true);
            view.setIncludeFontPadding(false);
            view.setVisibility(View.INVISIBLE);
            // Draw above the lyrics and queue tabs, even if they were added later.
            view.setTranslationZ(100 * d);
            root.addView(view, new ViewGroup.LayoutParams(-2, -2));
            label = new WeakReference<>(view);
        }
        TextView subtitle = textIn(find(a, page, "subtitle"));
        matchFont(view, subtitle != null ? subtitle : textIn(find(a, page, "mini_player_subtitle")));
        if (!text.contentEquals(view.getText())) view.setText(text);
        if (view.getHeight() == 0) {
            view.setVisibility(View.INVISIBLE);
            view.requestLayout();
            root.postInvalidateOnAnimation();
            return;
        }

        // Fade the label when Canvas hides the controls.
        float target = CanvasController.isPlayerHidden() ? 0f : 1f;
        long now = SystemClock.uptimeMillis();
        float step = Math.min(now - lastFrame, 32) / 150f;
        lastFrame = now;
        if (visibility != target) {
            visibility = target > visibility ? Math.min(target, visibility + step)
                    : Math.max(target, visibility - step);
            root.postInvalidateOnAnimation();
        }
        View badge = findBadge(a, controls, root);
        View anchor = badge != null ? badge : controls;
        float alpha = visibility * effectiveAlpha(anchor, root);
        view.setAlpha(alpha);
        view.setVisibility(alpha > 0.01f ? View.VISIBLE : View.INVISIBLE);

        // Reuse the badge position only within the same page and layout.
        root.getLocationOnScreen(base);
        controls.getLocationOnScreen(at);
        int controlsTop = at[1] - base[1];
        float centerX = at[0] - base[0] + controls.getWidth() / 2f;
        float top = controlsTop + (badgeDrop >= 0 ? badgeDrop : 44 * d);
        if (badge != null) {
            badge.getLocationOnScreen(at);
            badgeDrop = at[1] + badge.getHeight() - base[1] - controlsTop;
            centerX = at[0] - base[0] + badge.getWidth() / 2f;
            top = controlsTop + badgeDrop;
        }
        view.setTranslationX(centerX - view.getWidth() / 2f - view.getLeft());
        view.setTranslationY(top + 3 * d - view.getTop());
    }

    private static View findBadge(Activity a, View controls, View root) {
        View badge = find(a, controls, "audio_badge_with_text");
        if (activeBadge(badge, root)) return badge;
        badge = find(a, controls, "audio_badge_no_text");
        if (activeBadge(badge, root)) return badge;
        badge = controls.findViewWithTag("voidhack_quality_action");
        return activeBadge(badge, root) ? badge : null;
    }

    private static boolean activeBadge(View badge, View root) {
        return badge != null && badge.isShown() && badge.getHeight() > 0 && effectiveAlpha(badge, root) > 0.01f;
    }

    private static float effectiveAlpha(View anchor, View root) {
        float alpha = 1f;
        for (Object v = anchor; v instanceof View view && view != root; v = view.getParent())
            alpha *= view.getAlpha();
        return alpha;
    }

    // Match the artist label, including any changes made by the Custom font patch.
    private static void matchFont(TextView view, TextView source) {
        if (source == null) return;
        if (view.getTypeface() != source.getTypeface()) view.setTypeface(source.getTypeface());
        if (view.getLetterSpacing() != source.getLetterSpacing()) view.setLetterSpacing(source.getLetterSpacing());
        view.getPaint().setFakeBoldText(source.getPaint().isFakeBoldText());
        String settings = source.getFontVariationSettings();
        if (settings != null && !settings.equals(view.getFontVariationSettings()))
            view.setFontVariationSettings(settings);
    }

    private static TextView textIn(View view) {
        if (view instanceof TextView) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = textIn(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    // Cache expensive resource ID lookups.
    private static final java.util.Map<String, Integer> IDS = new java.util.HashMap<>();

    private static int id(Activity a, String name) {
        Integer id = IDS.get(name);
        if (id == null) {
            id = a.getResources().getIdentifier(name, "id", a.getPackageName());
            if (id != 0) IDS.put(name, id);
        }
        return id;
    }

    private static View find(Activity a, View in, String name) {
        int id = id(a, name);
        return id == 0 ? null : in.findViewById(id);
    }

    @Override public void onActivityResumed(Activity a) {
        activity = new WeakReference<>(a);
        MAIN.removeCallbacks(this);
        MAIN.post(this);
    }
    @Override public void onActivityPaused(Activity a) {
        if (activity.get() != a) return;
        MAIN.removeCallbacks(this);
        unwatch();
    }
    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {
        if (activity.get() != a) return;
        onActivityPaused(a);
        activity.clear();
        label.clear();
    }
}
