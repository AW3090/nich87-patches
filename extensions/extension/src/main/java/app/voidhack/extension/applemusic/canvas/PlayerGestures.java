package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.view.ViewOutlineProvider;
import android.view.PixelCopy;
import android.os.Looper;
import android.os.Handler;
import android.os.Build;
import android.graphics.Rect;
import android.graphics.Outline;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import android.content.res.Configuration;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.WeakHashMap;
import java.util.Objects;

/** Handles track swipes and fades the player during downward drags. */
final class PlayerGestures implements ViewTreeObserver.OnPreDrawListener {
    static WeakReference<MediaSession> session = new WeakReference<>(null);
    static CanvasStage stage;
    private static final WeakHashMap<Activity, PlayerGestures> INSTALLED = new WeakHashMap<>();

    private final WeakReference<Activity> activity;
    private float startX, startY, lastAlpha = 1f;
    /** Subtract the distance already traveled when the swipe starts to avoid a jump. */
    private float grab;
    private VelocityTracker speed;
    private Runnable pendingSkip;
    private boolean candidate, swiping;
    private View moving, sheet;
    private final List<View> handles = new ArrayList<>();
    private static final long HOLD_MS = 350, TICK_MS = 350;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final View[] armed = new View[2];
    private Window.Callback app, wrapper;
    private boolean holding;
    private int side, ticks;
    private long target, seekFrom;
    private boolean lyricTap, lyricsButtonTap;
    private SeekBadge badge;
    private final Runnable hold = this::startSeek;
    private final Runnable tick = this::seek;
    private final TitleBlock titles = new TitleBlock();
    private final SwipeText words = new SwipeText();
    /** Mini-player swipes leave the artwork and Canvas alone. */
    private View mini;
    private boolean miniCandidate;
    private long nextSearch;
    /** Keep the old Canvas until the next song starts. */
    private static PlayerGestures holder;

    private static final long ART_TIMEOUT_MS = 8000;
    /** Cover the new artwork with the previous frame until playback starts. */
    private ImageView frozen;
    private int frozenRequest, frozenCardX, frozenCardY;
    /** Show the snapshot only after the user releases the swipe. */
    private boolean coverWanted;
    static int enterFrom;
    static long enterAt;
    private boolean nextAllowed = true, prevAllowed = true;
    private final Runnable buttonHold = this::fireButtonHold;
    private int heldSide;
    private long nextButtonSearch, downAt;
    /** Cancels the wait for the new track to appear. */
    private Runnable pendingEnter;
    private static final long ENTER_TIMEOUT_MS = 1500, ART_GRACE_MS = 80, PREVIOUS_GAP_MS = 40;
    private static final long OUT_MS = 100, IN_MS = 160;
    private static final long RESTART_LIMIT_MS = 2500;

    static boolean holdingCanvas() {
        return holder != null;
    }

    static void releaseHold(Activity owner) {
        if (holder != null && holder.activity.get() == owner) holder.releaseHold();
    }

    private void releaseHold() {
        if (holder != this) return;
        holder = null;
        CanvasController.holdReleased();
    }

    static void install(Activity a) {
        if (INSTALLED.containsKey(a)) return;
        PlayerGestures g = new PlayerGestures(a);
        INSTALLED.put(a, g);
        a.getWindow().getDecorView().getViewTreeObserver().addOnPreDrawListener(g);
        Window window = a.getWindow();
        Window.Callback original = window.getCallback();
        g.app = original;
        g.wrapper = (Window.Callback) Proxy.newProxyInstance(Window.Callback.class.getClassLoader(),
            new Class<?>[] {Window.Callback.class}, (self, method, args) -> {
                if (g.activity.get() != null && method.getName().equals("dispatchTouchEvent")) {
                    MotionEvent event = (MotionEvent) args[0];
                    boolean started = !g.swiping && !g.holding;
                    if (g.swipe(event)) {
                        // Cancel the app's gesture once a horizontal swipe takes over.
                        if (started) {
                            MotionEvent cancel = MotionEvent.obtain(event);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            original.dispatchTouchEvent(cancel);
                            if (stage != null) stage.touched(cancel);
                            cancel.recycle();
                        }
                        return true;
                    }
                    if (stage != null && stage.touched(event)) return true;
                    // Replay the first touch so the app receives the entire downward drag.
                    MotionEvent held = stage == null ? null : stage.takeHeld();
                    if (held != null) {
                        original.dispatchTouchEvent(held);
                        held.recycle();
                    }
                }
                try {
                    return method.invoke(original, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        window.setCallback(g.wrapper);
    }

    static void detach(Activity a) {
        PlayerGestures gestures = INSTALLED.remove(a);
        if (gestures != null) gestures.dispose(a);
    }

    private void dispose(Activity a) {
        activity.clear();
        Window window = a.getWindow();
        View decor = window.getDecorView();
        ViewTreeObserver observer = decor.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        if (window.getCallback() == wrapper) window.setCallback(app);
        app = wrapper = null;
        for (int i = 0; i < armed.length; i++) {
            if (armed[i] != null) armed[i].setOnTouchListener(null);
            armed[i] = null;
        }
        handler.removeCallbacksAndMessages(null);
        pendingSkip = null;
        if (pendingEnter != null) pendingEnter.run();
        pendingEnter = null;
        releaseHold();
        dropFrozen();
        words.release();
        titles.release();
        if (speed != null) speed.recycle();
        speed = null;
        holding = false;
        if (badge != null) {
            badge.animate().cancel();
            if (badge.getParent() instanceof ViewGroup) ((ViewGroup) badge.getParent()).removeView(badge);
            badge = null;
        }
        if (sheet != null) sheet.setAlpha(1f);
        for (View handle : handles) handle.setTranslationY(0f);
        handles.clear();
        moving = sheet = mini = null;
    }

    private PlayerGestures(Activity a) {
        activity = new WeakReference<>(a);
    }

    private static View find(Activity a, String name) {
        int id = Ids.of(a, name);
        return id == 0 ? null : a.findViewById(id);
    }

    // Zero means fully expanded. The fraction increases as the player moves down.
    private static float pulled(View root) {
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        return at[1] / (float) Math.max(root.getHeight(), 1);
    }

    private boolean inArtworkArea(Activity a, MotionEvent e) {
        if (session.get() == null) return false;
        // Accept swipes anywhere on a full-screen Canvas with hidden controls.
        if (stage != null && stage.isHiddenPlaying()) return true;
        View root = find(a, "player_root"), artwork = find(a, "artwork_container");
        if (root == null || artwork == null || !artwork.isShown() || pulled(root) > 0.02f) return false;
        // Many screens behind the player reuse the title ID.
        // Only trust a player title below the midpoint of its artwork.
        int[] art = new int[2];
        artwork.getLocationOnScreen(art);
        float bottom = art[1] + artwork.getHeight();
        View title = playerView(a, "title");
        if (title != null) {
            int[] at = new int[2];
            title.getLocationOnScreen(at);
            if (at[1] > art[1] + artwork.getHeight() / 2f) bottom = at[1];
        }
        return e.getRawY() > 90 * a.getResources().getDisplayMetrics().density && e.getRawY() < bottom;
    }

    private static View playerView(Activity a, String name) {
        View container = find(a, "player_container");
        return container == null ? null : onScreen(container, id(a, name));
    }

    // Return the visible mini-player under the finger.
    private View miniPlayerAt(Activity a, float x, float y) {
        if (session.get() == null) return null;
        View root = find(a, "player_root");
        if (root == null || pulled(root) < 0.02f) return null;
        View content = onScreen(a.getWindow().getDecorView(), id(a, "mini_player_content"));
        if (content == null) return null;
        float alpha = 1f;
        for (Object v = content; v instanceof View; v = ((View) v).getParent()) alpha *= ((View) v).getAlpha();
        if (alpha < 0.5f) return null;
        int[] at = new int[2];
        content.getLocationOnScreen(at);
        return x >= at[0] && x < at[0] + content.getWidth() && y >= at[1] && y < at[1] + content.getHeight()
                ? content : null;
    }

    private boolean onTitle(Activity a, float x, float y) {
        View root = find(a, "player_root");
        View title = playerView(a, "title"), subtitle = playerView(a, "subtitle");
        if (session.get() == null || root == null || title == null || subtitle == null || pulled(root) > 0.02f)
            return false;
        int[] top = new int[2], bottom = new int[2], buttons = new int[2];
        title.getLocationOnScreen(top);
        subtitle.getLocationOnScreen(bottom);
        float pad = 8 * a.getResources().getDisplayMetrics().density;
        float right = top[0] + title.getWidth();
        View bar = find(a, "player_action_buttons");
        if (bar != null && bar.isShown() && bar.getAlpha() > 0.1f) {
            bar.getLocationOnScreen(buttons);
            if (buttons[0] > top[0]) right = buttons[0];
        }
        return x >= top[0] - pad && x < right && y >= top[1] - pad && y < bottom[1] + subtitle.getHeight() + pad;
    }

    // Preview adjacent tracks only if the queue position matches the current track.
    private void previewNeighbours() {
        MediaSession current = session.get();
        if (current == null) return;
        java.util.List<MediaSession.QueueItem> queue = current.getController().getQueue();
        PlaybackState state = current.getController().getPlaybackState();
        MediaMetadata song = current.getController().getMetadata();
        if (queue == null || state == null || song == null) return;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getQueueId() != state.getActiveQueueItemId()) continue;
            String[] here = describe(queue.get(i));
            if (!here[0].equals(song.getString(MediaMetadata.METADATA_KEY_TITLE))) return;
            words.preview(i > 0 ? describe(queue.get(i - 1)) : null,
                    i + 1 < queue.size() ? describe(queue.get(i + 1)) : null);
            return;
        }
    }

    private static String[] describe(MediaSession.QueueItem item) {
        CharSequence title = item.getDescription().getTitle(), artist = item.getDescription().getSubtitle();
        return new String[] {title == null ? "" : title.toString(), artist == null ? "" : artist.toString()};
    }

    // Remove the white selection border on the title and artist when pressed.
    private void clearPressHighlight(Activity a) {
        View container = find(a, "player_container");
        if (container == null) return;
        for (String name : new String[] {"title", "subtitle"}) {
            View view = container.findViewById(id(a, name));
            if (view == null) continue;
            if (view.getBackground() != null) view.setBackground(null);
            if (view.getForeground() != null) view.setForeground(null);
            view.setDefaultFocusHighlightEnabled(false);
        }
    }

    private void captureMiniText(Activity a, View content) {
        View limit = content.findViewById(id(a, "mini_player_back_btn"));
        if (limit == null || !limit.isShown()) limit = content.findViewById(id(a, "mini_player_play_btn"));
        words.capture(limit, content.findViewById(id(a, "mini_player_title")),
                content.findViewById(id(a, "mini_player_subtitle")),
                content.findViewById(id(a, "mini_player_artist")));
    }

    private void captureSongText(Activity a) {
        View container = find(a, "player_container");
        if (container == null) return;
        // Restore the original labels before recording their opacity.
        titles.stopRuns();
        words.capture(container.findViewById(id(a, "player_action_buttons")),
                container.findViewById(id(a, "title")), container.findViewById(id(a, "subtitle")));
    }

    private boolean swipe(MotionEvent e) {
        Activity a = activity.get();
        if (a == null) return false;
        float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
        View decor = a.getWindow().getDecorView();
        if (holding) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) stopSeek();
            return true;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (speed != null) speed.recycle();
            speed = VelocityTracker.obtain();
        }
        if (speed != null) speed.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = e.getRawX();
                startY = e.getRawY();
                downAt = e.getEventTime();
                swiping = false;
                handler.removeCallbacks(hold);
                lyricTap = TitleBlock.onLyric(startX, startY);
                lyricsButtonTap = overLyricsButton(a, startX, startY);
                boolean inside = inArtworkArea(a, e);
                mini = inside ? null : miniPlayerAt(a, startX, startY);
                miniCandidate = mini != null;
                // Allow track swipes on the title and artist too.
                candidate = inside || miniCandidate || onTitle(a, startX, startY);
                side = startX < decor.getWidth() * 0.25f ? -1 : startX > decor.getWidth() * 0.75f ? 1 : 0;
                MediaSession atDown = session.get();
                PlaybackState stateAtDown = atDown == null ? null : atDown.getController().getPlaybackState();
                long actions = stateAtDown == null ? 0L : stateAtDown.getActions();
                // The session may omit skip actions for downloaded songs.
                // Honor the app's enabled buttons in that case.
                nextAllowed = actions == 0L || (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0
                        || enabled(a, "next_fast_forward");
                prevAllowed = actions == 0L || (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0
                        || enabled(a, "previous_rewind");
                if (inside && side != 0 && CanvasSettings.preferences(a).getBoolean("hold_seek", true)) {
                    handler.postDelayed(hold, HOLD_MS);
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                candidate = false;
                handler.removeCallbacks(hold);
                return swiping;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(dx, dy) > ViewConfiguration.get(a).getScaledTouchSlop()) handler.removeCallbacks(hold);
                if (candidate && !swiping) {
                    int slop = ViewConfiguration.get(a).getScaledTouchSlop();
                    if (Math.abs(dy) > slop * 1.5f && Math.abs(dy) > Math.abs(dx)) candidate = false;
                    else if (Math.abs(dx) > slop * (miniCandidate ? 1.5f : 2f) && Math.abs(dx) > Math.abs(dy) * 1.5f
                            // At the end of the queue, pass gestures in the disabled direction
                            // back to the app.
                            && (dx < 0 ? nextAllowed : prevAllowed)) {
                        swiping = true;
                        grab = dx;
                        finishTransition();
                        if (miniCandidate) {
                            moving = null;
                            captureMiniText(a, mini);
                        } else {
                            moving = find(a, "fullplayerSongImage");
                            captureSongText(a);
                            freezeArt(a, moving);
                        }
                        previewNeighbours();
                    }
                }
                if (swiping) {
                    words.move(dx - grab);
                }
                return swiping;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(hold);
                if (lyricsButtonTap) {
                    lyricsButtonTap = false;
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - e.getDownTime() < 500
                            && Math.hypot(dx, dy) <= ViewConfiguration.get(a).getScaledTouchSlop()) {
                        // Shrink Canvas into the cover before opening lyrics.
                        CanvasStage captured = stage;
                        handler.post(() -> {
                            if (captured != null && captured == stage && captured.canShrink())
                                captured.shrinkThen(() -> openLyrics(a));
                            else openLyrics(a);
                        });
                        return true;
                    }
                }
                if (lyricTap) {
                    lyricTap = false;
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - e.getDownTime() < 500
                            && Math.hypot(dx, dy) <= ViewConfiguration.get(a).getScaledTouchSlop()) {
                        // Cancel the original gesture before clicking the lyrics button.
                        handler.post(() -> openLyrics(a));
                        return true;
                    }
                }
                if (!swiping) return false;
                MediaSession current = session.get();
                // Require less distance on the smaller mini-player.
                float needed = miniCandidate ? 48 * a.getResources().getDisplayMetrics().density
                        : a.getWindow().getDecorView().getWidth() * 0.2f;
                float density = a.getResources().getDisplayMetrics().density;
                // A short, fast flick also changes tracks.
                boolean fling = e.getEventTime() - downAt < 250 && Math.abs(dx) > 40 * density;
                if (e.getActionMasked() == MotionEvent.ACTION_UP && current != null
                        && (Math.abs(dx) > needed || fling)) {
                    change(a, current, dx < 0);
                } else {
                    words.settle();
                    dropFrozen();
                }
                moving = null;
                swiping = false;
                return true;
            default:
                return swiping;
        }
    }

    // Test the visible lyrics button while Canvas fills the screen.
    private boolean overLyricsButton(Activity a, float x, float y) {
        if (stage == null || !stage.canShrink()) return false;
        View button = onScreen(a.getWindow().getDecorView(), id(a, "player_lyrics"));
        if (button == null || button.getAlpha() < 0.5f) return false;
        int[] at = new int[2];
        button.getLocationOnScreen(at);
        int pad = Math.round(8 * a.getResources().getDisplayMetrics().density);
        return x >= at[0] - pad && x < at[0] + button.getWidth() + pad
            && y >= at[1] - pad && y < at[1] + button.getHeight() + pad;
    }

    // Click the Now Playing lyrics button, distinct from the mini-player button.
    private void openLyrics(Activity a) {
        if (activity.get() != a || a.isDestroyed() || a.isFinishing()) return;
        View button = onScreen(a.getWindow().getDecorView(), id(a, "player_lyrics"));
        if (button == null) {
            report(a, "lyrics_unavailable");
            return;
        }
        if (!button.performClick()) report(a, "lyrics_failed");
    }

    private static void report(Activity a, String key) {
        android.util.Log.w("Canvas", "open lyrics failed: " + key);
        android.widget.Toast.makeText(a, CanvasText.get(a, key), android.widget.Toast.LENGTH_LONG).show();
    }

    private static int id(Activity a, String name) {
        return Ids.of(a, name);
    }

    // Several views may share the ID. Only use one that is visible on screen.
    private static View onScreen(View view, int id) {
        if (id != 0 && view.getId() == id && view.isShown() && view.getGlobalVisibleRect(new Rect()))
            return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = onScreen(group.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void startSeek() {
        Activity a = activity.get();
        MediaSession current = session.get();
        if (a == null || current == null || swiping || holding) return;
        PlaybackState state = current.getController().getPlaybackState();
        if (state == null) return;
        target = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING)
            target += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        holding = true;
        candidate = false;
        ticks = 0;
        // Cancel the app's gesture to prevent its long-press menu from opening.
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, startX, startY, 0);
        app.dispatchTouchEvent(cancel);
        if (stage != null) stage.touched(cancel);
        cancel.recycle();
        seekFrom = target;
        badge = new SeekBadge(a, side > 0);
        float d = a.getResources().getDisplayMetrics().density;
        int size = Math.round(60 * d);
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(size, size,
            Gravity.CENTER_VERTICAL | (side < 0 ? Gravity.LEFT : Gravity.RIGHT));
        place.leftMargin = place.rightMargin = Math.round(20 * d);
        ((ViewGroup) a.getWindow().getDecorView()).addView(badge, place);
        badge.setAlpha(0f);
        badge.animate().alpha(1f).setDuration(180);
        a.getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        seek();
    }

    // Seek five seconds per tick at first, then ten.
    private void seek() {
        MediaSession current = session.get();
        if (!holding || current == null || badge == null) return;
        MediaMetadata song = current.getController().getMetadata();
        long length = song == null ? 0 : song.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long before = target;
        target = Math.max(0, target + side * (ticks++ < 6 ? 5000 : 10000));
        if (length > 0) target = Math.min(target, Math.max(0, length - 1000));
        current.getController().getTransportControls().seekTo(target);
        // Give light feedback on each tick until the beginning or end of the song.
        if (ticks > 1 && target != before) badge.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        badge.show(Math.round(Math.abs(target - seekFrom) / 1000.0));
        handler.postDelayed(tick, TICK_MS);
    }

    private void stopSeek() {
        holding = false;
        if (badge == null) return;
        SeekBadge gone = badge;
        handler.removeCallbacks(tick);
        gone.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            if (badge == gone) badge = null;
            if (gone.getParent() != null) ((ViewGroup) gone.getParent()).removeView(gone);
        });
    }

    // Move the text first. Keep the artwork and Canvas still until playback starts.
    private void change(Activity a, MediaSession current, boolean next) {
        View decor = a.getWindow().getDecorView();
        int width = decor.getWidth();
        int out = next ? -width : width;
        View card = moving;
        boolean fromMini = miniCandidate;
        View content = mini;
        float velocity = 0f;
        if (speed != null) {
            speed.computeCurrentVelocity(1000);
            velocity = speed.getXVelocity();
            // Ignore velocity in the opposite direction.
            if (next ? velocity > 0f : velocity < 0f) velocity = 0f;
        }
        long sliding = words.leave(next, velocity);
        if (!fromMini && stage != null && stage.showing()) holder = this;
        // The Canvas already covers the old artwork.
        if (holder == this) {
            dropFrozen();
        } else {
            coverWanted = true;
            showFrozen(a);
        }
        MediaMetadata before = current.getController().getMetadata();
        PlaybackState state = current.getController().getPlaybackState();
        boolean wasPlaying = state != null && state.getState() != PlaybackState.STATE_PAUSED
                && state.getState() != PlaybackState.STATE_STOPPED;
        TextView title = songTitle(a, fromMini ? content : null);
        String oldText = textOf(title);
        Drawable oldArt = artOf(card);
        enterFrom = 0;
        // Wait for the text to leave before the app rebuilds the player.
        pendingSkip = new Runnable() {
            @Override public void run() {
                if (pendingSkip != this) return;
                pendingSkip = null;
                skip(decor, current, next);
                awaitTrackChange(a, current, before, title, oldText, oldArt, card, out, next, fromMini,
                        wasPlaying);
            }
        };
        handler.postDelayed(pendingSkip, sliding);
    }

    /**
     * Capture the visible artwork before the app replaces it.
     * Keep the background still until the user releases the swipe.
     */
    private void freezeArt(Activity a, View card) {
        boolean stale = frozen != null;
        dropFrozen();
        // Avoid capturing the previous overlay or an active Canvas.
        if (stale || card == null || !card.isShown() || card.getWidth() == 0 || card.getHeight() == 0
                || stage != null && stage.showing() || Build.VERSION.SDK_INT < 26) return;
        // Measure the scaled image, which may shrink inside its card when paused.
        View art = largestImage(card);
        if (art == null) art = card;
        float scale = 1f, radius = 0f;
        for (View v = art; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            scale *= v.getScaleX();
        }
        for (View v = art; v != null; v = v == card || !(v.getParent() instanceof View) ? null : (View) v.getParent()) {
            Outline outline = new Outline();
            if (v.getOutlineProvider() != null) v.getOutlineProvider().getOutline(v, outline);
            radius = Math.max(radius, outline.getRadius());
        }
        int[] at = new int[2];
        art.getLocationInWindow(at);
        // Inset by one pixel to avoid rounding artifacts at the edges.
        int left = at[0] + 1, top = at[1] + 1;
        int width = (int) (art.getWidth() * scale) - 2, height = (int) (art.getHeight() * scale) - 2;
        if (width <= 0 || height <= 0) return;
        float corner = radius * scale;
        Bitmap copy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int request = ++frozenRequest;
        try {
            PixelCopy.request(a.getWindow(), new Rect(left, top, left + width, top + height), copy, result -> {
                if (result != PixelCopy.SUCCESS || request != frozenRequest) return;
                ImageView image = new ImageView(a);
                image.setImageBitmap(copy);
                image.setOutlineProvider(new ViewOutlineProvider() {
                    @Override public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                    }
                });
                image.setClipToOutline(true);
                image.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT));
                image.setX(left);
                image.setY(top);
                frozen = image;
                int[] now = new int[2];
                card.getLocationInWindow(now);
                frozenCardX = now[0];
                frozenCardY = now[1];
                if (coverWanted) showFrozen(a);
            }, handler);
        } catch (IllegalArgumentException error) {
            android.util.Log.w("Canvas", "could not copy the cover", error);
        }
    }

    private static View largestImage(View view) {
        if (view instanceof ImageView) return view.isShown() && view.getWidth() > 0 ? view : null;
        View best = null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = largestImage(group.getChildAt(i));
                if (found != null && (best == null
                        || (long) found.getWidth() * found.getHeight() > (long) best.getWidth() * best.getHeight()))
                    best = found;
            }
        }
        return best;
    }

    private float motionAlpha = -1f;

    // Hide playlist motion that the app draws over the current artwork or Canvas.
    private void hideForeignMotion(Activity a) {
        View motion = find(a, "motion_switcher");
        if (motion == null) return;
        if (!CanvasController.blocksForeignMotion(a)) {
            if (motionAlpha >= 0f) motion.setAlpha(motionAlpha);
            motionAlpha = -1f;
            return;
        }
        if (motion.getVisibility() != View.VISIBLE || motion.getAlpha() == 0f) return;
        motionAlpha = motion.getAlpha();
        motion.setAlpha(0f);
        // Restore the dimmed cover unless Canvas controls its opacity.
        if (stage != null && stage.showing()) return;
        for (String name : new String[] {"fullplayerSongImage", "artwork_image"}) {
            View cover = find(a, name);
            if (cover == null) continue;
            cover.setVisibility(View.VISIBLE);
            cover.setAlpha(1f);
        }
    }

    private void showFrozen(Activity a) {
        if (frozen != null && frozen.getParent() == null)
            ((ViewGroup) a.getWindow().getDecorView()).addView(frozen);
    }

    private void dropFrozen() {
        frozenRequest++;
        coverWanted = false;
        if (frozen == null) return;
        frozen.animate().cancel();
        if (frozen.getParent() instanceof ViewGroup) ((ViewGroup) frozen.getParent()).removeView(frozen);
        frozen = null;
    }

    // Drop the snapshot if the player collapses or the artwork disappears.
    private void checkFrozen(View card) {
        if (frozen == null) return;
        if (card == null || !card.isShown()) {
            dropFrozen();
            return;
        }
        int[] at = new int[2];
        card.getLocationInWindow(at);
        float limit = 24 * card.getResources().getDisplayMetrics().density;
        if (Math.abs(at[0] - frozenCardX) > limit || Math.abs(at[1] - frozenCardY) > limit) dropFrozen();
    }

    // Keep the old image still and replace it when the new artwork is ready.
    private void enterArt(boolean fromMini) {
        if (fromMini) return;
        dropFrozen();
        releaseHold();
    }

    // A backward swipe should select the previous track.
    // Seek to the beginning first so the app does not simply restart this song.
    private void skip(View decor, MediaSession current, boolean next) {
        MediaController.TransportControls controls = current.getController().getTransportControls();
        if (next) {
            controls.skipToNext();
            return;
        }
        PlaybackState state = current.getController().getPlaybackState();
        if (state == null || positionOf(state) <= RESTART_LIMIT_MS) {
            controls.skipToPrevious();
            return;
        }
        controls.seekTo(0);
        handler.postDelayed(controls::skipToPrevious, PREVIOUS_GAP_MS);
    }

    private static long positionOf(PlaybackState state) {
        long position = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING)
            position += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime())
                    * state.getPlaybackSpeed());
        return position;
    }

    // Session metadata may change before the displayed title, especially for downloads.
    // Update the text when the title changes and the artwork when playback starts.
    private void awaitTrackChange(Activity a, MediaSession current, MediaMetadata before, TextView title,
            String oldText, Drawable oldArt, View card, int out, boolean next, boolean fromMini,
            boolean wasPlaying) {
        View decor = a.getWindow().getDecorView();
        long started = SystemClock.uptimeMillis();
        long[] textChangedAt = {0};
        boolean[] textDone = {false};
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            if (activity.get() != a) return;
            long now = SystemClock.uptimeMillis();
            MediaMetadata after = current.getController().getMetadata();
            boolean changed = title == null || !title.isAttachedToWindow()
                    ? trackChanged(before, after)
                    : !textOf(title).equals(oldText) || (before != null && after != null
                        && Objects.equals(before.getString(MediaMetadata.METADATA_KEY_TITLE),
                                after.getString(MediaMetadata.METADATA_KEY_TITLE)) && trackChanged(before, after));
            if (changed && textChangedAt[0] == 0) textChangedAt[0] = now;
            if (!textDone[0] && now - started >= OUT_MS && (changed || now - started >= ENTER_TIMEOUT_MS)) {
                textDone[0] = true;
                words.enter(next);
            }
            checkFrozen(card);
            PlaybackState state = current.getController().getPlaybackState();
            boolean playing = !wasPlaying || state != null && state.getState() == PlaybackState.STATE_PLAYING;
            // Tracks on the same album may share their artwork.
            boolean ready = textChangedAt[0] != 0 && playing
                    && (oldArt == null || artOf(card) != oldArt || now - textChangedAt[0] >= ART_GRACE_MS);
            if (!textDone[0] || !fromMini && !ready && now - started < ART_TIMEOUT_MS) {
                decor.postOnAnimation(poll[0]);
                return;
            }
            pendingEnter = null;
            enterArt(fromMini);
        };
        pendingEnter = () -> {
            decor.removeCallbacks(poll[0]);
            words.release();
            dropFrozen();
            releaseHold();
        };
        decor.postOnAnimation(poll[0]);
    }

    // Complete the previous transition before accepting another swipe.
    private void finishTransition() {
        Activity a = activity.get();
        if (a == null) return;
        // Send a pending skip immediately so no swipe is lost.
        if (pendingSkip != null) pendingSkip.run();
        if (pendingEnter != null) {
            pendingEnter.run();
            pendingEnter = null;
        }
    }

    private TextView songTitle(Activity a, View miniContent) {
        View view = miniContent != null ? miniContent.findViewById(id(a, "mini_player_title"))
                : playerView(a, "title");
        return view instanceof TextView ? (TextView) view : null;
    }

    private static String textOf(TextView view) {
        return view == null ? "" : String.valueOf(view.getText());
    }

    private static Drawable artOf(View view) {
        if (view instanceof ImageView) return ((ImageView) view).getDrawable();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Drawable found = artOf(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean trackChanged(MediaMetadata before, MediaMetadata after) {
        if (before == null || after == null) return before != after;
        return !Objects.equals(before.getString(MediaMetadata.METADATA_KEY_TITLE),
                        after.getString(MediaMetadata.METADATA_KEY_TITLE))
                || !Objects.equals(before.getString(MediaMetadata.METADATA_KEY_ARTIST),
                        after.getString(MediaMetadata.METADATA_KEY_ARTIST))
                || !Objects.equals(before.getString("com.apple.android.music.playback.metadata.METADATA_KEY_MEDIA_ID"),
                        after.getString("com.apple.android.music.playback.metadata.METADATA_KEY_MEDIA_ID"))
                || before.getLong(MediaMetadata.METADATA_KEY_DURATION) != after.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }

    // Keep the handle below the camera cutout.
    private void placeHandle(Activity a, boolean expanded) {
        if (handles.isEmpty() || !handles.get(0).isAttachedToWindow()) {
            if (!expanded || SystemClock.uptimeMillis() < nextSearch) return;
            nextSearch = SystemClock.uptimeMillis() + 500;
            handles.clear();
            findHandles((ViewGroup) a.getWindow().getDecorView(), handles);
        }
        int id = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
        boolean portrait = a.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        for (View handle : handles) {
            if (!expanded || !portrait || id == 0) continue;
            int[] at = new int[2];
            handle.getLocationOnScreen(at);
            float natural = at[1] - handle.getTranslationY() + handle.getHeight() / 2f;
            float wanted = a.getResources().getDimensionPixelSize(id)
                + 8 * a.getResources().getDisplayMetrics().density;
            float shift = Math.max(0f, wanted - natural);
            if (Math.abs(handle.getTranslationY() - shift) > 0.5f) handle.setTranslationY(shift);
        }
    }

    // Look for a small, flat shape centered near the top edge.
    private static void findHandles(ViewGroup group, List<View> found) {
        float d = group.getResources().getDisplayMetrics().density;
        int screen = group.getRootView().getWidth();
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child instanceof ViewGroup) {
                findHandles((ViewGroup) child, found);
                continue;
            }
            float w = child.getWidth(), h = child.getHeight();
            if (child instanceof ImageView && ((ImageView) child).getDrawable() != null) {
                Drawable image = ((ImageView) child).getDrawable();
                if (image.getIntrinsicHeight() <= 12 * d && image.getIntrinsicWidth() > 0) w = image.getIntrinsicWidth();
            }
            int[] at = new int[2];
            child.getLocationOnScreen(at);
            if (!(child instanceof TextView) && w >= 28 * d && w <= 90 * d && h >= 3 * d && h <= 40 * d
                    && Math.abs(at[0] + child.getWidth() / 2f - screen / 2f) < 6 * d
                    && at[1] >= 0 && at[1] < 100 * d) found.add(child);
        }
    }

    @Override public boolean onPreDraw() {
        Activity a = activity.get();
        View root = a == null ? null : find(a, "player_root");
        if (root == null) return true;
        clearPressHighlight(a);
        hideForeignMotion(a);
        installButtonHold(a);
        if (sheet == null || !sheet.isAttachedToWindow()) sheet = sheetOf(root);
        float down = pulled(root);
        placeHandle(a, down < 0.01f);
        // Let the title and lyrics move with the player as it collapses.
        if (root instanceof ViewGroup && (down < 0.01f || titles.displaced())) {
            titles.swiping = words.busy();
            titles.update(a, (ViewGroup) root);
        }
        // Fade out during the drag and back in near the mini-player.
        float alpha = down <= 0.01f ? 1f : Math.min(1f, Math.max(1f - down, (down - 0.6f) / 0.2f));
        if (alpha != lastAlpha) {
            sheet.setAlpha(alpha);
            lastAlpha = alpha;
        }
        return true;
    }

    // Long-press next or previous to seek. Leave short taps to the app.

    private static boolean enabled(Activity a, String name) {
        View button = find(a, name);
        return button != null && button.isEnabled();
    }

    private void installButtonHold(Activity a) {
        long now = SystemClock.uptimeMillis();
        if (now < nextButtonSearch) return;
        nextButtonSearch = now + 300;
        View decor = a.getWindow().getDecorView();
        arm(onScreen(decor, id(a, "next_fast_forward")), 1);
        arm(onScreen(decor, id(a, "previous_rewind")), -1);
    }

    // Use a touch listener because the app replaces click listeners on track changes
    // and uses the same buttons for podcast skips.
    private void arm(View button, int direction) {
        int index = direction > 0 ? 1 : 0;
        if (armed[index] == button) return;
        if (armed[index] != null) armed[index].setOnTouchListener(null);
        armed[index] = button;
        if (button == null) return;
        button.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    heldSide = direction;
                    handler.removeCallbacks(buttonHold);
                    handler.postDelayed(buttonHold, HOLD_MS);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(buttonHold);
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    // Cancel the app's click when seeking starts.
    // The window callback stops seeking on release.
    private void fireButtonHold() {
        Activity a = activity.get();
        if (a == null || !CanvasSettings.preferences(a).getBoolean("hold_seek", true)) return;
        side = heldSide;
        startSeek();
    }

    private static View sheetOf(View root) {
        for (View v = root; ; ) {
            ViewParent p = v.getParent();
            if (!(p instanceof View)) return root;
            if (p.getClass().getName().contains("CoordinatorLayout")) return v;
            v = (View) p;
        }
    }
}
