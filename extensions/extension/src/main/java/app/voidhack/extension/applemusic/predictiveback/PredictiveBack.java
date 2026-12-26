package app.voidhack.extension.applemusic.predictiveback;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.ColorSpace;
import android.graphics.HardwareRenderer;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.window.OnBackInvokedCallback;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Window;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

import app.voidhack.extension.applemusic.appearance.SettingsPage;

/**
 * On Android 14 and later, slide the current page with the back gesture while revealing
 * the previous page. Cancelling the gesture restores the current page.
 */
public final class PredictiveBack implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "VoidhackBack";

    private static final long TAP_WINDOW_MS = 1500, MENU_WINDOW_MS = 30_000, COVER_HOLD_MS = 160, COVER_FADE_MS = 180;
    private static final long CLOSE_MS = 280, CANCEL_MS = 220;
    private static final long OPEN_MS = 320, LOADING_POLL_MS = 50, LOADING_LIMIT_MS = 4000, REVEAL_MS = 180;
    /** Wait up to the soft limit for content and the hard limit for smooth frames. */
    private static final long SETTLE_SOFT_MS = 250, SETTLE_HARD_MS = 450, SMOOTH_FRAME_MS = 34, MAX_STEP_MS = 24;
    private static final long[] RECHECK_MS = {50, 250, 600, 1500};
    /** Initial horizontal offset as a fraction of the page width and dimming alpha (0-255). */
    private static final float PARALLAX = 0.25f;
    private static final int DIM = 51;

    private static volatile boolean initialized;
    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static final Set<Window> wrapped = Collections.newSetFromMap(new WeakHashMap<>());
    // Keep a snapshot from the last tap to hide flicker while the previous page is rebuilt.
    private static Bitmap lastScreen;
    private static long lastScreenTime;
    private static Runnable dismissCover;
    // Settings covers the mini player and tab bar, so capture the full window when a menu opens.
    private static Bitmap lastFull;
    private static long lastFullTime;
    private static WeakReference<Page> active = new WeakReference<>(null);
    private static final WeakHashMap<Dialog, WeakReference<DialogPage>> dialogs = new WeakHashMap<>();

    private static void watchTouches(Activity activity) {
        Window window = activity.getWindow();
        if (!wrapped.add(window)) return;
        Window.Callback original = window.getCallback();
        float[] down = new float[2];
        Page[] arrow = new Page[1];
        int slop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
        window.setCallback((Window.Callback) Proxy.newProxyInstance(Window.Callback.class.getClassLoader(),
                new Class<?>[] {Window.Callback.class}, (proxy, method, args) -> {
                    if ("dispatchTouchEvent".equals(method.getName())) {
                        MotionEvent event = (MotionEvent) args[0];
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            down[0] = event.getX();
                            down[1] = event.getY();
                            if (dismissCover != null) dismissCover.run();
                            arrow[0] = arrowAt(window, down[0], down[1]);
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                                && Math.hypot(event.getX() - down[0], event.getY() - down[1]) <= slop) {
                            // Capture taps only. Swipes and scrolling do not need snapshots.
                            Page page = arrow[0];
                            if (page != null && event.getEventTime() - event.getDownTime() < 500
                                    && arrowAt(window, event.getX(), event.getY()) == page) {
                                // Cancel the app's tap and use the gesture animation for the back arrow.
                                MotionEvent cancel = MotionEvent.obtain(event);
                                cancel.setAction(MotionEvent.ACTION_CANCEL);
                                try {
                                    method.invoke(original, cancel);
                                } finally {
                                    cancel.recycle();
                                }
                                page.close();
                                return true;
                            }
                            capture(window);
                            // For other pages, let the app handle the tap and animate only if the page closes.
                            if (inArrowArea(window, down[0], down[1])
                                    && inArrowArea(window, event.getX(), event.getY())) {
                                try {
                                    slideOutIfClosed(window);
                                } catch (RuntimeException error) {
                                    Log.w(TAG, "Could not animate the back arrow", error);
                                }
                            }
                        }
                    }
                    // A menu item can open another activity from a separate window.
                    // Capture the current page before focus moves to that window.
                    if ("onWindowFocusChanged".equals(method.getName()) && Boolean.FALSE.equals(args[0])) {
                        try {
                            capture(window);
                            captureFull(window);
                        } catch (RuntimeException error) {
                            Log.w(TAG, "Could not capture the previous page", error);
                        }
                    }
                    try {
                        return method.invoke(original, args);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                }));
    }

    /**
     * Capture tab_navigation_host to exclude the mini player and tab bar.
     * Fall back to the full window only when there is no visible page host.
     */
    private static void capture(Window window) {
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT < 34 || !enabled(decor.getContext())
                || decor.getWidth() == 0 || decor.getHeight() == 0) return;
        Context context = decor.getContext();
        int id = context.getResources().getIdentifier("tab_navigation_host", "id", context.getPackageName());
        View host = id == 0 ? null : decor.findViewById(id);
        long time = SystemClock.uptimeMillis();
        Activity activity = current.get();
        if (host != null && host.isShown() && activity != null) {
            try {
                Bitmap page = render(decor, host, surfaceColor(activity, host));
                if (page != null) {
                    lastScreen = page;
                    lastScreenTime = time;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not render the previous page", error);
            }
            // A full-window fallback here would include the mini player and tab bar.
            return;
        }
        copyWindow(window, screen -> {
            lastScreen = screen;
            lastScreenTime = time;
        });
    }

    private static void captureFull(Window window) {
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT < 34 || !enabled(decor.getContext())
                || decor.getWidth() == 0 || decor.getHeight() == 0) return;
        long time = SystemClock.uptimeMillis();
        copyWindow(window, screen -> {
            lastFull = screen;
            lastFullTime = time;
        });
    }

    private static void copyWindow(Window window, java.util.function.Consumer<Bitmap> done) {
        View decor = window.getDecorView();
        Bitmap screen = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        PixelCopy.request(window, screen, result -> {
            if (result == PixelCopy.SUCCESS) {
                screen.prepareToDraw();
                done.accept(screen);
            }
        }, new Handler(Looper.getMainLooper()));
    }

    /** Return the active gesture owner if the tap hit its back arrow. */
    private static Page arrowAt(Window window, float x, float y) {
        Page page = active.get();
        return page != null && page.isArrow(window, x, y) ? page : null;
    }

    /** Render the host at its window coordinates into a window-sized bitmap using the GPU. */
    private static Bitmap render(View decor, View host, int background) {
        int width = decor.getWidth(), height = decor.getHeight();
        int[] at = new int[2];
        host.getLocationInWindow(at);
        try (ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)) {
            RenderNode node = new RenderNode("voidhack-previous-page");
            node.setPosition(0, 0, width, height);
            RecordingCanvas canvas = node.beginRecording();
            try {
                canvas.drawColor(background);
                canvas.translate(at[0], at[1]);
                host.draw(canvas);
            } finally {
                node.endRecording();
            }
            HardwareRenderer renderer = new HardwareRenderer();
            try {
                renderer.setSurface(reader.getSurface());
                renderer.setContentRoot(node);
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
                try (Image image = reader.acquireNextImage()) {
                    if (image == null) return null;
                    try (HardwareBuffer buffer = image.getHardwareBuffer()) {
                        return buffer == null ? null
                                : Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB));
                    }
                }
            } finally {
                renderer.destroy();
                node.discardDisplayList();
            }
        }
    }

    private static final long ARROW_LIMIT_MS = 700;

    /** Check the top start corner for the back arrow. */
    private static boolean inArrowArea(Window window, float x, float y) {
        View decor = window.getDecorView();
        float size = 68f * decor.getResources().getDisplayMetrics().density;
        float fromStart = decor.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? decor.getWidth() - x : x;
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        float top = insets == null || Build.VERSION.SDK_INT < 30 ? 0
                : insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
        return fromStart <= size && y >= top && y <= top + size;
    }

    private static View deepestAt(View view, float x, float y) {
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            RectF area = new RectF();
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getAlpha() == 0f) continue;
                bounds(child, area);
                if (area.contains(x, y)) return deepestAt(child, x, y);
            }
        }
        return view;
    }

    /**
     * Watch the center of the page after a back-arrow tap. If the content detaches,
     * slide its snapshot off the previous page. Otherwise leave the page alone.
     */
    private static void slideOutIfClosed(Window window) {
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT < 34 || !enabled(decor.getContext())) return;
        Context context = decor.getContext();
        int id = context.getResources().getIdentifier("tab_navigation_host", "id", context.getPackageName());
        View found = id == 0 ? null : decor.findViewById(id);
        Bitmap page = lastScreen;
        // The system handles transitions between activities.
        if (!(found instanceof ViewGroup) || !found.isShown() || page == null) return;
        // This snapshot shows the closing page. Never reuse it as a previous page.
        lastScreenTime = 0;
        ViewGroup host = (ViewGroup) found;
        View hit = deepestAt(host, decor.getWidth() / 2f, decor.getHeight() / 2f);
        View target = hit;
        // Rows can be recycled. Watch the list or Compose page instead.
        for (View v = hit; v != host && v.getParent() instanceof View; v = (View) v.getParent()) {
            String name = v.getClass().getName();
            if (name.endsWith("RecyclerView") || name.endsWith("ComposeView")) target = v;
        }
        if (target == host) return;
        View watched = target;
        View.OnAttachStateChangeListener listener = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}

            @Override public void onViewDetachedFromWindow(View v) {
                watched.removeOnAttachStateChangeListener(this);
                if (host.isAttachedToWindow()) slideOut(host, page);
            }
        };
        watched.addOnAttachStateChangeListener(listener);
        host.postDelayed(() -> watched.removeOnAttachStateChangeListener(listener), ARROW_LIMIT_MS);
    }

    private static void slideOut(ViewGroup host, Bitmap page) {
        if (dismissCover != null) dismissCover.run();
        int[] at = new int[2];
        host.getLocationInWindow(at);
        int width = host.getWidth(), height = host.getHeight();
        float[] progress = {0f};
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        Drawable cover = new Drawable() {
            @Override public void draw(Canvas canvas) {
                float left = width * progress[0];
                canvas.save();
                // The overlay stays anchored to the host even as its children move.
                canvas.clipRect(0, 0, width, height);
                paint.setColor(Color.argb((int) (DIM * (1f - progress[0])), 0, 0, 0));
                canvas.drawRect(0, 0, left, height, paint);
                canvas.clipRect(left, 0, width, height);
                paint.setColor(Color.BLACK);
                canvas.drawBitmap(page, left - at[0], -at[1], paint);
                canvas.restore();
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter filter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        cover.setBounds(0, 0, width, height);
        host.getOverlay().add(cover);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(CLOSE_MS);
        // Give the previous page a frame to lay out before starting the slide.
        animator.setStartDelay(48);
        animator.setInterpolator(motionCurve());
        animator.addUpdateListener(a -> {
            progress[0] = (Float) a.getAnimatedValue();
            shift(host, -PARALLAX * width * (1f - progress[0]));
            cover.invalidateSelf();
            host.invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                shift(host, 0f);
                host.getOverlay().remove(cover);
                dismissCover = null;
            }
        });
        dismissCover = animator::end;
        animator.start();
    }

    private static void shift(ViewGroup host, float x) {
        for (int i = 0; i < host.getChildCount(); i++) host.getChildAt(i).setTranslationX(x);
    }

    private static final WeakHashMap<Window, WeakReference<PlayerBack>> players = new WeakHashMap<>();

    private static void watchPlayer(Activity activity) {
        if (Build.VERSION.SDK_INT < 34) return;
        Window window = activity.getWindow();
        WeakReference<PlayerBack> existing = players.get(window);
        if (existing != null && existing.get() != null) return;
        // The window's view tree owns the listener.
        PlayerBack player = new PlayerBack(activity);
        players.put(window, new WeakReference<>(player));
        window.getDecorView().getViewTreeObserver().addOnPreDrawListener(player);
    }

    /**
     * An expanded player follows the gesture partway down the screen. On release,
     * let the app collapse it to the mini player from the current position.
     */
    private static final class PlayerBack implements ViewTreeObserver.OnPreDrawListener, OnBackAnimationCallback {
        // Fraction of the player's height to reveal at full gesture progress.
        private static final float PEEK = 0.12f;
        // Restore the player if the app only closed another panel, such as lyrics.
        private static final long WAIT_MS = 180, DROP_LIMIT_MS = 700;

        private final WeakReference<Activity> activity;
        private WeakReference<View> rootRef = new WeakReference<>(null);
        private long nextSearch;
        private boolean registered, busy;
        private View sheet;
        private Runnable pendingDrop;

        PlayerBack(Activity activity) {
            this.activity = new WeakReference<>(activity);
        }

        void dispose(Activity owner) {
            activity.clear();
            rootRef.clear();
            ViewTreeObserver observer = owner.getWindow().getDecorView().getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnPreDrawListener(this);
            if (registered) {
                owner.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(this);
                registered = false;
            }
            if (sheet != null) {
                if (pendingDrop != null) sheet.removeCallbacks(pendingDrop);
                sheet.animate().cancel();
                sheet.setTranslationY(0f);
                sheet = null;
            }
            pendingDrop = null;
            busy = false;
        }

        @Override public boolean onPreDraw() {
            Activity owner = activity.get();
            // Ignore the translated position during the gesture and collapse animation.
            if (owner == null || busy) return true;
            boolean expanded = expanded(owner);
            if (expanded == registered) return true;
            registered = expanded;
            if (expanded) {
                owner.getOnBackInvokedDispatcher()
                        .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, this);
            } else {
                owner.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(this);
            }
            return true;
        }

        private View root(Activity owner) {
            View root = rootRef.get();
            if (root != null && root.isAttachedToWindow()) return root;
            long now = SystemClock.uptimeMillis();
            if (now < nextSearch) return null;
            nextSearch = now + 300;
            int id = owner.getResources().getIdentifier("player_root", "id", owner.getPackageName());
            root = id == 0 ? null : owner.findViewById(id);
            rootRef = new WeakReference<>(root);
            return root;
        }

        private boolean expanded(Activity owner) {
            View root = root(owner);
            if (root == null || !root.isShown() || root.getHeight() == 0 || !enabled(owner)) return false;
            return Math.abs(top(root)) < 0.02f * root.getHeight();
        }

        private static int top(View view) {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            return at[1];
        }

        /** The player moves with the direct child of its CoordinatorLayout. */
        private static View sheetOf(View root) {
            for (View v = root; v.getParent() instanceof View; v = (View) v.getParent()) {
                if (v.getParent().getClass().getName().contains("CoordinatorLayout")) return v;
            }
            return root;
        }

        @Override public void onBackStarted(BackEvent event) {
            Activity owner = activity.get();
            View root = owner == null ? null : root(owner);
            if (root == null) return;
            busy = true;
            sheet = sheetOf(root);
            sheet.animate().cancel();
        }

        @Override public void onBackProgressed(BackEvent event) {
            if (sheet == null) return;
            float progress = Math.max(0f, Math.min(1f, event.getProgress()));
            // Move quickly at first, then ease out.
            float eased = 1f - (1f - progress) * (1f - progress);
            sheet.setTranslationY(sheet.getHeight() * PEEK * eased);
        }

        @Override public void onBackCancelled() {
            if (sheet == null) {
                busy = false;
                return;
            }
            restoreSheet(CANCEL_MS);
        }

        private void restoreSheet(long duration) {
            View moving = sheet;
            if (duration == 0 || !moving.isAttachedToWindow()) {
                moving.setTranslationY(0f);
                sheet = null;
                busy = false;
                return;
            }
            moving.animate().translationY(0f).setDuration(duration).withEndAction(() -> {
                if (sheet != moving) return;
                sheet = null;
                busy = false;
            }).start();
        }

        @Override public void onBackInvoked() {
            Activity owner = activity.get();
            if (owner == null) return;
            View moving = sheet;
            // Unregister before handing back to the app so it receives the event.
            owner.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(this);
            registered = false;
            busy = true;
            if (moving == null) {
                // Three-button navigation has no gesture progress to restore.
                owner.onBackPressed();
                busy = false;
                return;
            }
            float offset = moving.getTranslationY();
            int start = Math.round(top(moving) - offset);
            long began = SystemClock.uptimeMillis();
            owner.onBackPressed();
            if (sheet != moving) return;
            if (!moving.isAttachedToWindow()) {
                restoreSheet(0);
                return;
            }
            pendingDrop = new Runnable() {
                private boolean moved;

                @Override public void run() {
                    if (sheet != moving) return;
                    int now = Math.round(top(moving) - moving.getTranslationY());
                    long elapsed = SystemClock.uptimeMillis() - began;
                    if (now - start > 2) moved = true;
                    // Hold the offset until the app catches up to prevent a jump backward.
                    float left = Math.max(0f, offset - (now - start));
                    moving.setTranslationY(left);
                    boolean stuck = !moved && elapsed > WAIT_MS;
                    if (left > 0f && !stuck && elapsed < DROP_LIMIT_MS && moving.isAttachedToWindow()) {
                        moving.postOnAnimation(this);
                        return;
                    }
                    pendingDrop = null;
                    restoreSheet(left > 0f ? CANCEL_MS : 0);
                }
            };
            moving.postOnAnimation(pendingDrop);
        }
    }

    public static void init(Application app) {
        if (initialized) return;
        initialized = true;
        if (Build.VERSION.SDK_INT >= 34) app.registerActivityLifecycleCallbacks(new PredictiveBack());
    }

    /** Animated gestures require both the selected patch and Android 14 or later. */
    public static boolean enabled(Context context) {
        return initialized && Build.VERSION.SDK_INT >= 34;
    }

    private static final String MUSIC = "com.apple.android.music.";
    private static final java.util.List<String> PAGES = java.util.Arrays.asList(
            MUSIC + "collection2.fragment.AlbumPageFragment",
            MUSIC + "collection.mediaapi.fragment.AlbumFragment",
            MUSIC + "collection.mediaapi.fragment.PlaylistFragment",
            MUSIC + "collection.mediaapi.fragment.PlaylistEditFragment",
            MUSIC + "profiles2.ArtistFragment",
            MUSIC + "profiles2.ArtistInfoFragment",
            MUSIC + "profiles.CuratorLabelFragment",
            MUSIC + "songcredits2.SongCreditsFragment",
            MUSIC + "concerts.ConcertDetailsFragment",
            MUSIC + "social.fragments.SocialProfileFragment",
            MUSIC + "browse.TopChartsFragment",
            MUSIC + "browse.TopChartRoomFragment",
            MUSIC + "groupings.EditorialGroupingViewFragment",
            MUSIC + "room.RoomFragment",
            MUSIC + "room.IdRoomFragment",
            MUSIC + "room.PathRoomFragment",
            MUSIC + "room.PaginatedPathRoomFragment",
            MUSIC + "room.MultiRoomFragment",
            MUSIC + "room2.PathRoomFragment",
            MUSIC + "listennow.ListenNowRoomFragment",
            MUSIC + "social.fragments.SocialProfileRoomFragment",
            MUSIC + "social.fragments.SocialProfileFollowRequestsFragment",
            MUSIC + "replayinapp.ReplayRoomFragment",
            MUSIC + "concerts.ArtistConcertRoomFragment",
            MUSIC + "concerts.ConcertHubFragment",
            MUSIC + "concerts.ConcertHubRoomFragment",
            MUSIC + "concerts.ConcertHubLocationPickerFragment",
            MUSIC + "library.fragments.LibraryDetailsFragment",
            MUSIC + "library.fragments.LibraryRecentlyAddedFragment",
            MUSIC + "library.fragments.LibraryShowsDetailBaseFragment",
            MUSIC + "library.fragments.LibraryShowsDetailFragment",
            MUSIC + "library3.LibraryDownloadsComposeContentFragment",
            MUSIC + "shows.ShowsFragment",
            MUSIC + "radio3.RadioScheduleFragment",
            MUSIC + "video.VideoDetailFragment",
            MUSIC + "lyrics.StaticLyricsFragment",
            MUSIC + "profiles.GenericProfileFragment",
            MUSIC + "collection.mediaapi.fragment.CollaboratorsFragment",
            MUSIC + "collection.mediaapi.fragment.SelectPlaylistFragment",
            MUSIC + "collection.mediaapi.fragment.PlaylistEditCoverFragment",
            MUSIC + "download.fragment.DownloadingFragment",
            MUSIC + "amplify.AmplifyRedeemCodeFragment");
    private static final String SETTINGS = MUSIC + "settings2.fragment.";
    // Deduplicate base-class and subclass hooks. Keep snapshots per fragment because
    // the back stack can recreate the same fragment's view.
    private static final WeakHashMap<View, Boolean> seen = new WeakHashMap<>();
    private static final WeakHashMap<Object, Bitmap> previousOf = new WeakHashMap<>();

    private static boolean supported(Object fragment) {
        String name = fragment.getClass().getName();
        return PAGES.contains(name) || name.startsWith(SETTINGS);
    }

    /** Called from onViewCreated for supported pages such as albums, playlists and settings. */
    public static void opened(Object fragment, View page) {
        if (!initialized) return;
        try {
            if (fragment == null || page == null || !supported(fragment) || seen.put(page, true) != null) return;
            Activity activity = current.get();
            if (activity == null && page != null) activity = unwrap(page.getContext());
            if (Build.VERSION.SDK_INT < 34 || activity == null || page == null
                    || !enabled(page.getContext())) {
                Log.i(TAG, "Skipped: sdk=" + Build.VERSION.SDK_INT + " activity=" + (activity != null));
                return;
            }
            Log.i(TAG, "Page opened: " + fragment.getClass().getSimpleName());
            // Keep the initial snapshot for this fragment so navigating back from a child
            // does not replace it with a snapshot of the child.
            Bitmap previous = previousOf.get(fragment);
            // Allow more time for Settings because it opens through a menu.
            long window = fragment.getClass().getName().equals(SETTINGS + "SettingsFragment")
                    ? MENU_WINDOW_MS : TAP_WINDOW_MS;
            boolean first = !previousOf.containsKey(fragment);
            // Settings covers the mini player and tab bar, so use the full-window snapshot.
            boolean settingsRoot = fragment.getClass().getName().equals(SETTINGS + "SettingsFragment");
            if (previous == null && settingsRoot && lastFull != null
                    && SystemClock.uptimeMillis() - lastFullTime <= window) {
                previous = lastFull;
                previousOf.put(fragment, previous);
            }
            if (previous == null && SystemClock.uptimeMillis() - lastScreenTime <= window) {
                previous = lastScreen;
                if (previous != null) previousOf.put(fragment, previous);
            }
            // Only animate the first opening, not a return from the back stack.
            new Page(activity, page, previous, first && previous != null);
        } catch (RuntimeException error) {
            Log.w(TAG, "Predictive back unavailable", error);
        }
    }

    private static PathInterpolator motionCurve() {
        return new PathInterpolator(0.25f, 0.1f, 0.2f, 1f);
    }

    /** Offset and dim the previous page according to gesture progress. */
    private static final class Backdrop extends Drawable {
        private final Bitmap bitmap;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private float progress;

        private final int cropLeft, cropTop, width;

        /** Draw directly from the snapshot to avoid copying a full screen on the first frame. */
        Backdrop(Bitmap bitmap, int cropLeft, int cropTop, int width) {
            this.bitmap = bitmap;
            this.cropLeft = cropLeft;
            this.cropTop = cropTop;
            this.width = width;
        }

        void setProgress(float value) {
            progress = value;
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) {
            float left = -PARALLAX * width * (1f - progress);
            canvas.save();
            canvas.clipRect(getBounds());
            canvas.drawBitmap(bitmap, left - cropLeft, -cropTop, paint);
            canvas.drawColor(Color.argb((int) (DIM * (1f - progress)), 0, 0, 0));
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Use the nearest opaque background, falling back to the app's background color. */
    private static int surfaceColor(Activity activity, View view) {
        for (Object v = view.getParent(); v instanceof View; v = ((View) v).getParent()) {
            Drawable background = ((View) v).getBackground();
            if (background instanceof ColorDrawable
                    && Color.alpha(((ColorDrawable) background).getColor()) == 255) {
                return ((ColorDrawable) background).getColor();
            }
        }
        TypedValue value = new TypedValue();
        boolean night = (activity.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int fallback = night ? Color.BLACK : Color.WHITE;
        if (activity.getTheme().resolveAttribute(android.R.attr.colorBackground, value, true)
                && value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            fallback = value.data;
        }
        return SettingsPage.resolveColor(activity, "background_color", fallback) | 0xFF000000;
    }

    /**
     * Call before dialog.show() so the hardware renderer creates a translucent window.
     * Changing opacity later can leave stale frames behind the moving page.
     */
    public static void prepare(Dialog dialog) {
        if (!initialized || Build.VERSION.SDK_INT < 34) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setFormat(PixelFormat.TRANSLUCENT);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    }

    /**
     * Attach after dialog.show(). The content supplies the opaque page background
     * and the live window beneath the dialog supplies the previous page.
     */
    public static void attach(Dialog dialog, View content) {
        attach(dialog, content, () -> true);
    }

    /** A busy page can block dismissal while it scans or repairs the library. */
    public static void attach(Dialog dialog, View content, BooleanSupplier canClose) {
        if (!initialized || Build.VERSION.SDK_INT < 34 || dialog.getWindow() == null) return;
        try {
            DialogPage page = new DialogPage(dialog, content, canClose);
            page.register();
            dialogs.put(dialog, new WeakReference<>(page));
        } catch (RuntimeException error) {
            Log.w(TAG, "Predictive back unavailable for dialog", error);
        }
    }

    /**
     * Slide the sheet down with the gesture, then invoke its normal close action.
     * With the manifest opt-in, back events can bypass the dialog's key listener.
     */
    public static void attachSheet(Dialog dialog, View sheet, Runnable close) {
        if (!initialized) return;
        if (Build.VERSION.SDK_INT < 34) {
            // Android 13 delivers back without gesture progress.
            onBack(dialog, close);
            return;
        }
        dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, new OnBackAnimationCallback() {
                    @Override public void onBackProgressed(BackEvent event) {
                        if (sheet != null) sheet.setTranslationY(sheet.getHeight() * 0.2f * event.getProgress());
                    }

                    @Override public void onBackCancelled() {
                        if (sheet != null) sheet.animate().translationY(0f).setDuration(CANCEL_MS).start();
                    }

                    @Override public void onBackInvoked() {
                        close.run();
                    }
                });
    }

    /** Let pages with unsaved changes confirm before closing. */
    public static void onBack(Dialog dialog, Runnable action) {
        if (!initialized || Build.VERSION.SDK_INT < 33) return;
        OnBackInvokedCallback callback = action::run;
        dialog.getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
    }

    /** Slide a settings page out before running its back-arrow action. */
    public static void close(Dialog dialog, Runnable action) {
        WeakReference<DialogPage> reference = dialogs.get(dialog);
        DialogPage page = reference == null ? null : reference.get();
        if (page == null || !page.canClose.getAsBoolean()) {
            action.run();
            return;
        }
        if (page.closing) return;
        page.closing = true;
        page.action = action;
        page.onBackStarted(null);
        page.animateTo(1f, CLOSE_MS, true);
    }

    private static final class DialogPage implements OnBackAnimationCallback {
        private final Dialog dialog;
        private final View view;
        private final BooleanSupplier canClose;
        private final ColorDrawable scrim = new ColorDrawable(Color.TRANSPARENT);
        private ValueAnimator animator;
        private float shown;
        private int navigationColor;
        private boolean closing;
        private Runnable action;

        DialogPage(Dialog dialog, View view, BooleanSupplier canClose) {
            this.dialog = dialog;
            this.view = view;
            this.canClose = canClose;
        }

        void register() {
            Window window = dialog.getWindow();
            // A transparent window reveals the previous page behind the opaque content.
            window.setBackgroundDrawable(scrim);
            navigationColor = window.getNavigationBarColor();
            dialog.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this);
            // Replace the default dialog animation with a slide from the right.
            window.setWindowAnimations(0);
            view.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (view.getWidth() == 0) return true;
                    view.getViewTreeObserver().removeOnPreDrawListener(this);
                    window.setNavigationBarColor(Color.TRANSPARENT);
                    apply(1f);
                    animateTo(0f, OPEN_MS, false);
                    return true;
                }
            });
        }

        @Override public void onBackStarted(BackEvent event) {
            if (animator != null) animator.cancel();
            reset();
            if (!canClose.getAsBoolean()) return;
            // The content extends behind the navigation bar. Make the bar transparent during the slide.
            dialog.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }

        @Override public void onBackProgressed(BackEvent event) {
            if (canClose.getAsBoolean()) apply(event.getProgress());
        }

        @Override public void onBackCancelled() {
            animateTo(0f, CANCEL_MS, false);
        }

        @Override public void onBackInvoked() {
            if (canClose.getAsBoolean()) animateTo(1f, CLOSE_MS, true);
        }

        private void apply(float progress) {
            shown = progress;
            view.setTranslationX(view.getWidth() * progress);
            scrim.setColor(Color.argb(progress <= 0f ? 0 : (int) (DIM * (1f - progress)), 0, 0, 0));
        }

        private void animateTo(float target, long duration, boolean close) {
            if (animator != null) animator.cancel();
            float from = shown;
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(duration);
            animator.setInterpolator(motionCurve());
            animator.addUpdateListener(a -> {
                float f = (Float) a.getAnimatedValue();
                apply(from + (target - from) * f);
            });
            animator.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;
                @Override public void onAnimationCancel(Animator a) { cancelled = true; }
                @Override public void onAnimationEnd(Animator a) {
                    if (cancelled) return;
                    closing = false;
                    Runnable then = action;
                    action = null;
                    if (!close) {
                        reset();
                    } else if (then != null) {
                        then.run();
                        if (dialog.isShowing()) reset();
                    } else if (dialog.isShowing()) {
                        // Use the dialog's normal cancellation path so OnCancelListener still runs.
                        dialog.cancel();
                    }
                }
            });
            animator.start();
        }

        private void reset() {
            view.setTranslationX(0f);
            scrim.setColor(Color.TRANSPARENT);
            if (dialog.getWindow() != null) dialog.getWindow().setNavigationBarColor(navigationColor);
            shown = 0f;
        }
    }

    private static Activity unwrap(Context context) {
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private static void bounds(View view, RectF out) {
        int[] at = new int[2];
        view.getLocationInWindow(at);
        out.set(at[0], at[1], at[0] + view.getWidth(), at[1] + view.getHeight());
    }

    /** Find the topmost view drawn at a point in the window. */
    private static View topAt(View view, float x, float y) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() == 0f) return null;
        RectF area = new RectF();
        bounds(view, area);
        if (!area.contains(x, y) || !view.getLocalVisibleRect(new Rect())) return null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = topAt(group.getChildAt(i), x, y);
                if (found != null) return found;
            }
            return group.getBackground() != null || group.isClickable() ? group : null;
        }
        return view.willNotDraw() ? null : view;
    }

    /** Content is ready when the spinner is gone and the list or Compose page is populated. */
    private static boolean loaded(View page) {
        return !has(page, false) && has(page, true);
    }

    private static boolean has(View view, boolean content) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() == 0f) return false;
        String name = view.getClass().getName();
        // Ignore the playback waveform and determinate download progress bars.
        if (!content && (name.endsWith(".Loader") || view instanceof android.widget.ProgressBar
                && ((android.widget.ProgressBar) view).isIndeterminate()
                && !name.endsWith("DancingProgressBar"))) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        if (content && (name.endsWith("ComposeView") || name.endsWith("RecyclerView")
                || name.endsWith("ScrollView")) && group.getChildCount() > 0) return true;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (has(group.getChildAt(i), content)) return true;
        }
        return false;
    }

    private static final class Page implements ViewTreeObserver.OnPreDrawListener,
            View.OnAttachStateChangeListener {
        private final Activity activity;
        private final View view;
        private OnBackAnimationCallback callback;
        private ViewGroup container;
        private Drawable oldBackground;
        private Backdrop backdrop;
        private ValueAnimator animator;
        private boolean gesture, leaving, dimmed;

        private final Bitmap previous;

        private boolean enterPending;
        private ColorDrawable loadingCover;
        private Runnable loadingPoll;

        Page(Activity activity, View view, Bitmap previous, boolean enter) {
            this.enterPending = enter;
            this.activity = activity;
            this.view = view;
            this.previous = previous;
            view.addOnAttachStateChangeListener(this);
            if (view.isAttachedToWindow()) onViewAttachedToWindow(view);
        }

        @Override public void onViewAttachedToWindow(View v) {
            view.getViewTreeObserver().addOnPreDrawListener(this);
            view.getViewTreeObserver().addOnWindowFocusChangeListener(focusChanged);
            recheckSoon();
        }

        @Override public void onViewDetachedFromWindow(View v) {
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            view.getViewTreeObserver().removeOnWindowFocusChangeListener(focusChanged);
            for (Runnable recheck : rechecks) if (recheck != null) view.removeCallbacks(recheck);
            unregister();
            stopOpening();
            if (animator != null) animator.cancel();
            removeLoadingCover();
            reset();
        }

        @Override public boolean onPreDraw() {
            if (enterPending && view.getWidth() > 0) {
                if (nested()) enterPending = false;
                else enter();
            }
            update();
            return true;
        }

        // Position the page before its first frame to avoid flashing it in the center.
        private void enter() {
            enterPending = false;
            solidify();
            showPrevious();
            apply(1f);
            if (!loaded(view)) coverWhileLoading();
            slideInWhenSettled();
        }

        private Runnable opening;

        // Building a new header and list can stall the animation. Keep the page offscreen
        // until two consecutive frames render smoothly.
        private void slideInWhenSettled() {
            long started = SystemClock.uptimeMillis();
            long[] last = {started};
            int[] smooth = {0};
            opening = () -> {
                long now = SystemClock.uptimeMillis();
                smooth[0] = now - last[0] <= SMOOTH_FRAME_MS ? smooth[0] + 1 : 0;
                last[0] = now;
                long waited = now - started;
                if (waited < SETTLE_HARD_MS && (smooth[0] < 2 || waited < SETTLE_SOFT_MS && !loaded(view))) {
                    view.postOnAnimation(opening);
                    return;
                }
                slideIn(now);
            };
            view.postOnAnimation(opening);
        }

        // Limit each frame to MAX_STEP_MS so a busy frame slows the slide without a jump.
        private void slideIn(long start) {
            PathInterpolator curve = motionCurve();
            hold();
            long[] last = {start};
            long[] elapsed = {0};
            opening = () -> {
                long now = SystemClock.uptimeMillis();
                elapsed[0] += Math.min(now - last[0], MAX_STEP_MS);
                last[0] = now;
                float t = Math.min(1f, elapsed[0] / (float) OPEN_MS);
                apply(1f - curve.getInterpolation(t));
                if (t < 1f) {
                    view.postOnAnimation(opening);
                } else {
                    opening = null;
                    release();
                    reset();
                }
            };
            view.postOnAnimation(opening);
        }

        private void stopOpening() {
            if (opening != null) view.removeCallbacks(opening);
            opening = null;
            release();
        }

        private boolean held;

        // Defer layout changes from incoming playlist data during the slide.
        // Keep the page on a hardware layer so each frame only translates the image.
        private void hold() {
            if (held) return;
            held = true;
            if (view instanceof ViewGroup) ((ViewGroup) view).suppressLayout(true);
            view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }

        private void release() {
            if (!held) return;
            held = false;
            view.setLayerType(View.LAYER_TYPE_NONE, null);
            if (view instanceof ViewGroup) ((ViewGroup) view).suppressLayout(false);
        }

        /** Let the outer page handle gestures for nested pages such as pager items. */
        private boolean nested() {
            for (Object p = view.getParent(); p instanceof View; p = ((View) p).getParent()) {
                if (seen.containsKey(p)) return true;
            }
            return false;
        }

        /** Cover the page with a theme-appropriate color until the content appears. */
        private void coverWhileLoading() {
            boolean night = (android.content.res.Resources.getSystem().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            ColorDrawable cover = new ColorDrawable(night ? Color.BLACK : Color.WHITE);
            cover.setBounds(0, 0, view.getWidth(), view.getHeight());
            view.getOverlay().add(cover);
            loadingCover = cover;
            long started = SystemClock.uptimeMillis();
            loadingPoll = () -> {
                if (opening != null || !loaded(view) && SystemClock.uptimeMillis() - started < LOADING_LIMIT_MS) {
                    cover.setBounds(0, 0, view.getWidth(), view.getHeight());
                    view.postDelayed(loadingPoll, LOADING_POLL_MS);
                    return;
                }
                ValueAnimator reveal = ValueAnimator.ofInt(255, 0);
                reveal.setDuration(REVEAL_MS);
                reveal.addUpdateListener(a -> cover.setAlpha((Integer) a.getAnimatedValue()));
                reveal.addListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator a) { removeLoadingCover(); }
                });
                reveal.start();
            };
            view.postDelayed(loadingPoll, LOADING_POLL_MS);
        }

        private void removeLoadingCover() {
            if (loadingPoll != null) view.removeCallbacks(loadingPoll);
            if (loadingCover != null) view.getOverlay().remove(loadingCover);
            loadingPoll = null;
            loadingCover = null;
        }

        private void update() {
            if (gesture || leaving || !view.isAttachedToWindow()) return;
            // Avoid scanning the view tree on every frame during a slide.
            if (opening != null && callback != null) return;
            if (shouldHandle()) register(); else unregister();
        }

        // An idle Compose page may skip pre-draw after focus returns or an overlay fades.
        // Recheck so gestures are registered even if the page never redraws.
        private final ViewTreeObserver.OnWindowFocusChangeListener focusChanged = focused -> {
            if (focused) recheckSoon();
        };
        private final Runnable[] rechecks = new Runnable[RECHECK_MS.length];

        private void recheckSoon() {
            for (int i = 0; i < RECHECK_MS.length; i++) {
                if (rechecks[i] == null) {
                    boolean last = i == RECHECK_MS.length - 1;
                    rechecks[i] = () -> {
                        update();
                        if (last && callback == null && view.isAttachedToWindow() && !gesture && !leaving) {
                            Log.i(TAG, "Not registered: shown=" + view.isShown() + " width=" + view.getWidth()
                                    + " focus=" + activity.hasWindowFocus() + " covered=" + covered());
                        }
                    };
                }
                view.removeCallbacks(rechecks[i]);
                view.postDelayed(rechecks[i], RECHECK_MS[i]);
            }
        }

        /** Only the topmost page can receive gestures. Ignore pages hidden by the player or a sheet. */
        private boolean shouldHandle() {
            return view.isShown() && view.getWidth() > 0 && activity.hasWindowFocus()
                    && enabled(activity) && !nested() && !covered();
        }

        /**
         * A sufficiently large sibling above the page or an ancestor can intercept touches
         * or draw an opaque background. Ignore transparent overlays and empty containers.
         */
        private boolean covered() {
            Rect page = new Rect();
            if (!view.getGlobalVisibleRect(page)) return true;
            for (View child = view; child.getParent() instanceof ViewGroup; child = (View) child.getParent()) {
                ViewGroup parent = (ViewGroup) child.getParent();
                for (int i = parent.indexOfChild(child) + 1; i < parent.getChildCount(); i++) {
                    if (blocks(parent.getChildAt(i), page)) return true;
                }
                if (!(parent.getParent() instanceof View)) break;
            }
            return false;
        }

        private boolean blocks(View over, Rect page) {
            if (over.getVisibility() != View.VISIBLE || over.getAlpha() < 0.5f) return false;
            Rect area = new Rect();
            if (!over.getGlobalVisibleRect(area) || !area.intersect(page)) return false;
            // Skip subtrees whose visible bounds are already too small to cover the page.
            if ((long) area.width() * area.height() < 0.7f * page.width() * page.height()) return false;
            Drawable background = over.getBackground();
            if (over.isClickable() || (background != null && background.getAlpha() > 127
                    && background.getOpacity() != android.graphics.PixelFormat.TRANSPARENT)) return true;
            if (over instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) over;
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (blocks(group.getChildAt(i), page)) return true;
                }
            }
            return false;
        }

        /**
         * Compose back arrows have no separate view. Hit-test the top start corner
         * of the floating toolbar or Compose page.
         */
        private boolean isArrow(Window window, float x, float y) {
            if (callback == null || gesture || leaving || activity.getWindow() != window
                    || !view.isShown() || !activity.hasWindowFocus()) return false;
            View decor = window.getDecorView();
            float size = 68f * view.getResources().getDisplayMetrics().density;
            float fromStart = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? decor.getWidth() - x : x;
            if (fromStart > size) return false;
            android.view.WindowInsets insets = decor.getRootWindowInsets();
            float top = insets == null ? 0
                    : insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
            Context context = view.getContext();
            int id = context.getResources().getIdentifier("floating_app_bar_container", "id",
                    context.getPackageName());
            View bar = id == 0 ? null : view.findViewById(id);
            if (bar != null && bar.isShown()) {
                int[] at = new int[2];
                bar.getLocationInWindow(at);
                top = Math.max(top, at[1]);
            } else if (!view.getClass().getName().endsWith("ComposeView")
                    && !(topAt(decor, x, y) instanceof android.widget.ImageButton)) {
                return false;
            }
            return y >= top && y <= top + size;
        }

        private void close() {
            stopOpening();
            if (animator != null) animator.cancel();
            reset();
            solidify();
            showPrevious();
            leaving = true;
            animateTo(1f, CLOSE_MS, true);
        }

        private void register() {
            if (callback != null) return;
            Log.i(TAG, "Registering predictive back for " + view.getClass().getSimpleName());
            callback = new OnBackAnimationCallback() {
                @Override public void onBackStarted(BackEvent event) {
                    stopOpening();
                    if (animator != null) animator.cancel();
                    reset();
                    gesture = true;
                    solidify();
                    showPrevious();
                }

                @Override public void onBackProgressed(BackEvent event) {
                    if (gesture) apply(event.getProgress());
                }

                @Override public void onBackCancelled() {
                    gesture = false;
                    animateTo(0f, CANCEL_MS, false);
                }

                @Override public void onBackInvoked() {
                    leaving = true;
                    gesture = false;
                    animateTo(1f, CLOSE_MS, true);
                }
            };
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback);
            active = new WeakReference<>(this);
        }

        private void unregister() {
            if (callback == null) return;
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
            callback = null;
            if (active.get() == this) active.clear();
        }

        private float shown;

        /** Slide right from either edge and fade in the previous page as progress increases. */
        private void apply(float progress) {
            shown = progress;
            view.setTranslationX(view.getWidth() * progress);
            if (backdrop != null) backdrop.setProgress(progress);
        }

        private void animateTo(float target, long duration, boolean close) {
            stopOpening();
            if (animator != null) animator.cancel();
            float from = shown;
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(duration);
            animator.setInterpolator(motionCurve());
            animator.addUpdateListener(a -> {
                float f = (Float) a.getAnimatedValue();
                apply(from + (target - from) * f);
            });
            animator.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;
                @Override public void onAnimationCancel(Animator a) { cancelled = true; }
                @Override public void onAnimationEnd(Animator a) {
                    if (cancelled) return;
                    if (close) finish(); else reset();
                }
            });
            animator.start();
        }

        @SuppressWarnings("deprecation")
        private void finish() {
            unregister();
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            coverPreviousPage();
            hidePrevious();
            activity.onBackPressed();
            // Restore the page if the app handled back without closing it, for example by dismissing a sheet.
            view.postDelayed(() -> {
                if (!view.isAttachedToWindow()) return;
                leaving = false;
                reset();
                view.getViewTreeObserver().addOnPreDrawListener(this);
            }, 600);
        }

        /** Fade out the snapshot after the previous page has had time to rebuild. */
        private void coverPreviousPage() {
            if (previous == null || !(view.getParent() instanceof ViewGroup)) return;
            ViewGroup host = (ViewGroup) view.getParent();
            RectF area = new RectF();
            bounds(host, area);
            BitmapDrawable cover = new BitmapDrawable(view.getResources(), previous);
            cover.setBounds((int) -area.left, (int) -area.top,
                    (int) (previous.getWidth() - area.left), (int) (previous.getHeight() - area.top));
            host.getOverlay().add(cover);
            android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofInt(255, 0);
            fade.setStartDelay(COVER_HOLD_MS);
            fade.setDuration(COVER_FADE_MS);
            fade.addUpdateListener(a -> cover.setAlpha((Integer) a.getAnimatedValue()));
            fade.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) {
                    host.getOverlay().remove(cover);
                    dismissCover = null;
                }
            });
            dismissCover = fade::end;
            fade.start();
        }

        private Drawable ownBackground;
        private boolean solid;

        /**
         * Some pages rely on the window background. Temporarily give them an opaque
         * background to keep their text from overlapping the previous page during the slide.
         */
        private void solidify() {
            if (solid) return;
            Drawable background = view.getBackground();
            if (background instanceof ColorDrawable
                    && Color.alpha(((ColorDrawable) background).getColor()) == 255) return;
            if (background != null && background.getOpacity() == PixelFormat.OPAQUE) return;
            int left = view.getPaddingLeft(), top = view.getPaddingTop();
            int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
            Drawable fill = new ColorDrawable(surfaceColor(activity, view));
            ownBackground = background;
            solid = true;
            view.setBackground(background == null ? fill : new LayerDrawable(new Drawable[] {fill, background}));
            view.setPadding(left, top, right, bottom);
        }

        private void unsolidify() {
            if (!solid) return;
            int left = view.getPaddingLeft(), top = view.getPaddingTop();
            int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
            view.setBackground(ownBackground);
            view.setPadding(left, top, right, bottom);
            ownBackground = null;
            solid = false;
        }

        /** Reveal the previous page through the parent background as the gesture progresses. */
        private void showPrevious() {
            if (backdrop != null || dimmed || !(view.getParent() instanceof ViewGroup)) return;
            View decor = activity.getWindow().getDecorView();
            if (previous == null || previous.getWidth() != decor.getWidth()
                    || previous.getHeight() != decor.getHeight()) {
                // Use a darker background to keep the motion visible without a snapshot.
                container = (ViewGroup) view.getParent();
                oldBackground = container.getBackground();
                int color = surfaceColor(activity, view);
                container.setBackgroundColor(Color.rgb(Color.red(color) * 3 / 4,
                        Color.green(color) * 3 / 4, Color.blue(color) * 3 / 4));
                dimmed = true;
                return;
            }
            container = (ViewGroup) view.getParent();
            RectF area = new RectF();
            bounds(container, area);
            int left = Math.max(0, (int) area.left), top = Math.max(0, (int) area.top);
            int width = Math.min(container.getWidth(), previous.getWidth() - left);
            int height = Math.min(container.getHeight(), previous.getHeight() - top);
            if (width <= 0 || height <= 0) return;
            oldBackground = container.getBackground();
            backdrop = new Backdrop(previous, left, top, width);
            container.setBackground(backdrop);
        }

        private void hidePrevious() {
            if (backdrop == null && !dimmed) return;
            container.setBackground(oldBackground);
            dimmed = false;
            backdrop = null;
            oldBackground = null;
        }

        private void reset() {
            hidePrevious();
            unsolidify();
            view.setTranslationX(0f);
            shown = 0f;
        }
    }

    @Override public void onActivityResumed(Activity activity) {
        current = new WeakReference<>(activity);
        watchTouches(activity);
        watchPlayer(activity);
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {
        Window window = activity.getWindow();
        wrapped.remove(window);
        if (current.get() == activity) current.clear();
        WeakReference<PlayerBack> reference = players.remove(window);
        PlayerBack player = reference == null ? null : reference.get();
        if (player != null) player.dispose(activity);
    }
}
