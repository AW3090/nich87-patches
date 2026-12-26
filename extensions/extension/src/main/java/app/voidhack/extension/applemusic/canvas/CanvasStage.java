package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.view.accessibility.AccessibilityManager;
import java.util.LinkedHashMap;
import java.util.Map;

/** Displays Canvas behind the controls and hides them after five seconds of inactivity. */
final class CanvasStage implements ViewTreeObserver.OnPreDrawListener, Runnable {
    private static final long IDLE_MS = 5000;

    final ViewGroup root;
    final String url;
    private final Activity activity;
    private final CanvasView video;
    private final View shade, scrim;
    private final BlurShade blur;
    private boolean layerHardware;
    private final FrameLayout layer;
    private static final float FADE_MS = 420f;
    private boolean full = true;
    private float fade, coverSet = -1f;
    private long lastFrame;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<View, Float> faded = new LinkedHashMap<>();
    private boolean tap;
    private float downX, downY;
    private View cover;
    private float coverAlpha = 1f;
    private boolean hidden, scheduled, swallow, released;

    // Keep Canvas inside the artwork frame on tablets and in landscape.
    private final boolean boxed;

    static boolean isWide(Activity a) {
        android.content.res.Configuration screen = a.getResources().getConfiguration();
        return screen.smallestScreenWidthDp >= 600
            || screen.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    CanvasStage(Activity activity, ViewGroup root, String url) {
        this.activity = activity;
        this.root = root;
        this.url = url;
        boxed = isWide(activity);
        video = new CanvasView(activity, url);
        blur = new BlurShade(activity, video);
        shade = blur;
        // Use the Immersive Player background layer, just below motion_switcher.
        int index = Math.max(root.indexOfChild(find("motion_switcher")), 0);
        layer = new FrameLayout(activity);
        layer.addView(video, new FrameLayout.LayoutParams(-1, -1));
        layer.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        scrim = new View(activity);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            // Keep the top half clear and darken the bottom edge.
            new int[] {0, 0, 0, 0, 0, 0, 0x14000000, 0x40000000, 0x8C000000, 0xC7000000, 0xEB000000}));
        scrim.setAlpha(0f);
        layer.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        if (boxed) {
            shade.setVisibility(View.GONE);
            scrim.setVisibility(View.GONE);
            float corner = 12 * activity.getResources().getDisplayMetrics().density;
            video.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                }
            });
            video.setClipToOutline(true);
        }
        root.addView(layer, index, new ViewGroup.LayoutParams(-1, -1));
        root.getViewTreeObserver().addOnPreDrawListener(this);

        PlayerGestures.stage = this;
    }

    private View find(String name) {
        int id = Ids.of(activity, name);
        return id == 0 ? null : root.findViewById(id);
    }

    @Override public boolean onPreDraw() {
        if (released) return true;
        // Fade as the player collapses. Keep the video available for reopening.
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        float down = at[1] / (float) Math.max(root.getHeight(), 1);
        View artwork = find("artwork_container");
        boolean expanded = down < 0.02f;
        // Lyrics and the queue replace the large artwork.
        // Check the selected tab during drags as well as when fully expanded
        // to prevent a flash of Canvas as the tab comes into view.
        boolean eligible = shrinking
            || (!expanded ? !sideTabOpen() : artwork != null && artwork.isShown());
        float position = Math.max(0f, Math.min(1f, 1f - down / 0.35f));
        if (boxed) fitArtwork(at);

        long now = SystemClock.uptimeMillis();
        float step = Math.min(now - lastFrame, 32) / FADE_MS;
        lastFrame = now;
        // Slide in the new Canvas when the first frame is available.
        if (video.playing && PlayerGestures.enterFrom != 0) {
            if (now - PlayerGestures.enterAt < 3000 && fade == 0f) {
                layer.setTranslationX(PlayerGestures.enterFrom * root.getWidth());
                layer.animate().translationX(0f).setDuration(180);
                fade = 1f;
                PlayerGestures.enterFrom = 0;
            }
        }
        boolean artworkGone = artwork == null || !artwork.isShown();
        if (closing && (artworkGone || now > closeDeadline)) closing = false;
        float target = eligible && video.playing && !closing ? 1f : 0f;
        if (fade != target) {
            // Fade out three times faster after shrinking.
            float change = closing ? step * 3f : step;
            fade = target > fade ? Math.min(target, fade + change) : Math.max(target, fade - change);
            root.postInvalidateOnAnimation();
        }
        float eased = fade * fade * (3f - 2f * fade);
        // Freeze the blur to avoid GPU readbacks during transitions.
        // Cache the layer so opacity changes do not require a redraw.
        boolean moving = position < 1f || shrinking || closing;
        blur.setFrozen(moving);
        if (moving != layerHardware) {
            layerHardware = moving;
            layer.setLayerType(moving ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE, null);
        }
        boolean drawing = position > 0f && (eligible || fade > 0f);
        // Keep a small nonzero alpha while TextureView creates its surface.
        layer.setAlpha(Math.max(0.01f, eased * position));
        layer.setVisibility(drawing ? View.VISIBLE : View.INVISIBLE);
        video.setPlaying(drawing);

        full = expanded && eligible;
        if (!full) {
            handler.removeCallbacks(this);
            scheduled = false;
            if (hidden) show();
        }
        if (closing && fade == 0f && pendingAfter != null) {
            // Wait briefly after the fade before opening lyrics.
            Runnable open = pendingAfter;
            pendingAfter = null;
            handler.postDelayed(open, 90);
        }
        if (restorePending && !shrinking && (fade == 0f || (eligible && now > restoreAfter))) restoreFull();
        // Keep the cover visible between the shrink animation and the tab change.
        if (!shrinking && !restorePending) fadeCover(position > 0f ? eased : 0f);
        if (full && !boxed && video.playing && !scheduled && !hidden) restartTimer();
        return true;
    }

    // Match the artwork frame as the layout changes.
    private void fitArtwork(int[] rootAt) {
        View art = find("fullplayerSongImage");
        if (art == null || !art.isShown() || art.getWidth() == 0) art = find("artwork_container");
        if (art == null || !art.isShown() || art.getWidth() == 0) return;
        int[] at = new int[2];
        art.getLocationOnScreen(at);
        FrameLayout.LayoutParams box = (FrameLayout.LayoutParams) video.getLayoutParams();
        int left = at[0] - rootAt[0], top = at[1] - rootAt[1];
        // Pausing scales the artwork without changing its measured width.
        int width = Math.round(art.getWidth() * scaleOf(art, true));
        int height = Math.round(art.getHeight() * scaleOf(art, false));
        if (box.width == width && box.height == height
                && box.leftMargin == left && box.topMargin == top) return;
        box.width = width;
        box.height = height;
        box.leftMargin = left;
        box.topMargin = top;
        box.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
        video.setLayoutParams(box);
    }

    private final java.util.List<View> tabButtons = new java.util.ArrayList<>();

    // The lyrics and queue buttons retain their selection while the player is collapsed.
    private boolean sideTabOpen() {
        boolean stale = tabButtons.isEmpty();
        for (View v : tabButtons) if (!v.isAttachedToWindow()) stale = true;
        if (stale) {
            tabButtons.clear();
            collectTabButtons(root, Ids.of(activity, "player_lyrics"), Ids.of(activity, "player_queue"));
        }
        for (View v : tabButtons) if (v.isSelected()) return true;
        return false;
    }

    private void collectTabButtons(View view, int lyricsId, int queueId) {
        int id = view.getId();
        if (id != View.NO_ID && (id == lyricsId || id == queueId)) tabButtons.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectTabButtons(group.getChildAt(i), lyricsId, queueId);
        }
    }

    private float scaleOf(View view, boolean horizontal) {
        float scale = 1f;
        for (Object v = view; v instanceof View && v != root.getParent(); v = ((View) v).getParent())
            scale *= horizontal ? ((View) v).getScaleX() : ((View) v).getScaleY();
        return scale;
    }

    // Shrink Canvas into the cover before opening lyrics.
    private boolean shrinking, restorePending, closing;
    private android.animation.ValueAnimator shrinkAnimator;
    private Runnable pendingAfter;
    private long closeDeadline;
    private long restoreAfter;
    private float corner;

    /** Allow full-screen swipes while the controls are hidden. */
    boolean isHiddenPlaying() {
        return !released && hidden && !boxed && full && video.playing;
    }

    boolean canShrink() {
        return !released && !shrinking && !closing && full && (boxed || !hidden) && video.playing
            && layer.getVisibility() == View.VISIBLE && fade > 0.5f;
    }

    private final android.graphics.Rect frame = new android.graphics.Rect();

    // Reveal the cover as Canvas fades out.
    private void crossfadeCover() {
        View c = cover;
        if (c != null) c.animate().alpha(coverAlpha).setDuration(150);
    }

    /**
     * Shrink Canvas into the artwork, then open lyrics after the fade.
     * Scale each axis independently to reach the target frame.
     * Recalculate the center crop each frame to avoid distortion or a layout pass.
     */
    void shrinkThen(Runnable after) {
        View art = find("fullplayerSongImage");
        if (art == null || !art.isShown() || art.getWidth() == 0) art = find("artwork_container");
        if (art == null || !art.isShown() || art.getWidth() == 0 || !canShrink()) {
            after.run();
            return;
        }
        restorePending = true;
        restoreAfter = SystemClock.uptimeMillis() + 1500;
        if (boxed) {
            // In wide layouts the video already fits the artwork frame.
            beginClosing(after);
            return;
        }
        float d = activity.getResources().getDisplayMetrics().density;
        int[] at = new int[2], rootAt = new int[2];
        art.getLocationOnScreen(at);
        root.getLocationOnScreen(rootAt);
        float toW = art.getWidth() * scaleOf(art, true), toH = art.getHeight() * scaleOf(art, false);
        float toL = at[0] - rootAt[0], toT = at[1] - rootAt[1];
        float fromW = root.getWidth(), fromH = root.getHeight();
        float toCorner = 12 * d;
        float dx = toL + toW / 2f - fromW / 2f, dy = toT + toH / 2f - fromH / 2f;

        shrinking = true;
        corner = 0f;
        frame.set(0, 0, Math.round(fromW), Math.round(fromH));
        video.setPivotX(fromW / 2f);
        video.setPivotY(fromH / 2f);
        // Round the unscaled outer layer to keep corners circular.
        layer.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(frame, corner);
            }
        });
        layer.setClipToOutline(true);
        scrim.animate().cancel();

        android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
        shrinkAnimator = animator;
        animator.setDuration(360);
        animator.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
        animator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            float sx = 1f + (toW / fromW - 1f) * t, sy = 1f + (toH / fromH - 1f) * t;
            // Interpolate all four edges from the screen to the cover.
            frame.set(Math.round(toL * t), Math.round(toT * t),
                Math.round(fromW + (toL + toW - fromW) * t), Math.round(fromH + (toT + toH - fromH) * t));
            corner = toCorner * t;
            video.setScaleX(sx);
            video.setScaleY(sy);
            video.setTranslationX(dx * t);
            video.setTranslationY(dy * t);
            video.crop(sx, sy);
            layer.invalidateOutline();
            shade.setAlpha(1f - t);
            scrim.setAlpha(0f);
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                shrinkAnimator = null;
                shrinking = false;
                // A released stage no longer receives pre-draw callbacks.
                if (released) after.run(); else beginClosing(after);
            }
        });
        animator.start();
    }

    // Reveal the cover where the video ended.
    // Wait for the fade in onPreDraw before opening lyrics.
    private void beginClosing(Runnable after) {
        crossfadeCover();
        closing = true;
        closeDeadline = restoreAfter;
        pendingAfter = after;
        root.postInvalidateOnAnimation();
    }

    private void restoreFull() {
        restorePending = false;
        restoreCover();
        if (boxed) return;
        video.setScaleX(1f);
        video.setScaleY(1f);
        video.setTranslationX(0f);
        video.setTranslationY(0f);
        video.crop(1f, 1f);
        layer.setClipToOutline(false);
        layer.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        shade.setAlpha(1f);
    }

    boolean isHidden() {
        return hidden;
    }

    /** Whether Canvas is currently visible. */
    boolean showing() {
        return !released && layer.getVisibility() == View.VISIBLE && fade > 0.5f;
    }

    void slide(float dx) {
        layer.animate().cancel();
        layer.setTranslationX(dx);
    }

    void settle() {
        layer.animate().translationX(0f).setDuration(220);
    }

    void leave(float to) {
        layer.animate().translationX(to).setDuration(100);
    }

    // Fade out the cover as Canvas appears.
    private void fadeCover(float amount) {
        View found = find("fullplayerSongImage");
        if (found != cover) restoreCover();
        if (found == null) return;
        if (amount <= 0f) {
            restoreCover();
            return;
        }
        if (cover == null) coverAlpha = found.getAlpha() > 0f ? found.getAlpha() : 1f;
        else if (found.getAlpha() != coverSet && found.getAlpha() > 0f) coverAlpha = found.getAlpha();
        cover = found;
        coverSet = coverAlpha * (1f - amount);
        found.setAlpha(coverSet);
    }

    // Hold the initial touch until we can distinguish a tap from a drag.
    private MotionEvent held, replay;

    /** Returns the initial touch for replay. The caller must recycle it. */
    MotionEvent takeHeld() {
        MotionEvent event = replay;
        replay = null;
        return event;
    }

    private void dropHeld() {
        if (held != null) held.recycle();
        held = null;
    }

    // Consume the initial gesture while the controls are hidden.
    boolean touched(MotionEvent event) {
        if (released) return false;
        if (held != null) {
            int kind = event.getActionMasked();
            float dx = Math.abs(event.getRawX() - downX), dy = event.getRawY() - downY;
            if (kind == MotionEvent.ACTION_MOVE && dy > slop() && dy > dx) {
                // Return downward drags to the app so it can collapse the player.
                replay = held;
                held = null;
                swallow = false;
                tap = false;
                show();
                return false;
            }
            if (kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_CANCEL) {
                dropHeld();
                swallow = false;
                if (kind == MotionEvent.ACTION_UP) show();
                restartTimer();
            }
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getRawX();
            downY = event.getRawY();
            tap = !boxed && !hidden && full && video.playing && onVideo(downY);
        } else if (tap && (Math.abs(event.getRawX() - downX) > slop() || Math.abs(event.getRawY() - downY) > slop()
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
            tap = false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // Tapping a lyric opens lyrics directly.
            swallow = hidden && !TitleBlock.onLyric(downX, downY);
            if (swallow) {
                held = MotionEvent.obtain(event);
                handler.removeCallbacks(this);
                return true;
            }
        }
        boolean eat = swallow;
        if (action == MotionEvent.ACTION_UP && tap && event.getEventTime() - event.getDownTime() < 300) {
            tap = false;
            swallow = false;
            handler.removeCallbacks(this);
            hide();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            swallow = false;
            restartTimer();
        } else {
            handler.removeCallbacks(this);
        }
        return eat;
    }

    private void restartTimer() {
        handler.removeCallbacks(this);
        handler.postDelayed(this, IDLE_MS);
        scheduled = true;
    }

    @Override public void run() {
        if (boxed) return;
        AccessibilityManager access = (AccessibilityManager) activity.getSystemService(Activity.ACCESSIBILITY_SERVICE);
        if (!CanvasSettings.preferences(activity).getBoolean("auto_hide", true)
                || access.isTouchExplorationEnabled()) return;
        if (!root.hasWindowFocus()) { restartTimer(); return; }
        hide();
    }

    // The video region lies between the drag handle and the song title.
    private boolean onVideo(float y) {
        View title = find("title");
        float bottom = root.getHeight() * 0.6f;
        if (title != null && title.isShown()) {
            int[] at = new int[2];
            title.getLocationOnScreen(at);
            bottom = at[1];
        }
        return y > 90 * root.getResources().getDisplayMetrics().density && y < bottom;
    }

    private int slop() {
        return ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    private void hide() {
        if (hidden) return;
        hidden = true;
        root.invalidate();
        View container = find("player_container");
        View artwork = find("artwork_container");
        if (container instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) container;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (!holds(child, artwork)) fade(child);
            }
        }
        fade(find("player_action_buttons"));
        fade(shade);
        scrim.animate().cancel();
        scrim.animate().alpha(1f).setDuration(380);
    }

    private boolean holds(View parent, View child) {
        for (Object v = child; v instanceof View; v = ((View) v).getParent()) if (v == parent) return true;
        return false;
    }

    // Keep the song title and artist visible.
    private void fade(View view) {
        if (view == null || view == find("title") || view == find("subtitle")) return;
        view.animate().cancel();
        // A new hide can interrupt restoration. Keep the alpha from before the first hide.
        if (!faded.containsKey(view)) faded.put(view, view.getAlpha());
        view.animate().alpha(0f).setDuration(380);
    }

    private void show() {
        hidden = false;
        root.invalidate();
        scrim.animate().cancel();
        scrim.animate().alpha(0f).setDuration(220);
        for (Map.Entry<View, Float> entry : faded.entrySet()) {
            View view = entry.getKey();
            view.animate().cancel();
            view.animate().alpha(entry.getValue()).setDuration(220).withEndAction(() -> {
                if (!hidden) faded.remove(view);
            });
        }
    }

    private void restoreCover() {
        if (cover != null) {
            cover.animate().cancel();
            cover.setAlpha(coverAlpha);
        }
        cover = null;
    }

    void release() {
        if (released) return;
        released = true;
        dropHeld();
        if (replay != null) replay.recycle();
        replay = null;
        if (shrinkAnimator != null) shrinkAnimator.cancel();
        if (pendingAfter != null) {
            Runnable open = pendingAfter;
            pendingAfter = null;
            open.run();
        }
        // Cancel only the idle timer. A queued lyrics tap belongs to the activity.
        handler.removeCallbacks(this);
        layer.animate().cancel();
        scrim.animate().cancel();
        // Restore synchronously before another stage can capture these same views.
        for (Map.Entry<View, Float> entry : faded.entrySet()) {
            entry.getKey().animate().cancel();
            entry.getKey().setAlpha(entry.getValue());
        }
        faded.clear();
        restoreCover();
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        if (PlayerGestures.stage == this) PlayerGestures.stage = null;
        root.removeView(layer);
    }
}
