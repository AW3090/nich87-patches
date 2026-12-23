package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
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
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.WeakHashMap;

/** Vuốt ngang để chuyển bài, và làm mờ trình phát khi kéo xuống. */
final class PlayerGestures implements ViewTreeObserver.OnPreDrawListener {
    static WeakReference<MediaSession> session = new WeakReference<>(null);
    static CanvasStage stage;
    private static final WeakHashMap<Activity, PlayerGestures> INSTALLED = new WeakHashMap<>();

    private final WeakReference<Activity> activity;
    private float startX, startY, lastAlpha = 1f;
    private boolean candidate, swiping;
    private View moving, sheet;
    private final List<View> handles = new ArrayList<>();
    private static final long HOLD_MS = 350, TICK_MS = 350;
    private Window.Callback app;
    private boolean holding;
    /** Ngón tay đang đặt ở vùng giữ để tua. */
    static boolean holdArmed;
    private int side, ticks;
    private long target, seekFrom;
    private boolean lyricTap, lyricsButtonTap;
    private SeekBadge badge;
    private final Runnable hold = this::startSeek;
    private final Runnable tick = this::seek;
    private final TitleBlock titles = new TitleBlock();
    private long nextSearch;
    static int enterFrom;
    static long enterAt;

    static void install(Activity a) {
        if (INSTALLED.containsKey(a)) return;
        PlayerGestures g = new PlayerGestures(a);
        INSTALLED.put(a, g);
        a.getWindow().getDecorView().getViewTreeObserver().addOnPreDrawListener(g);
        Window window = a.getWindow();
        Window.Callback original = window.getCallback();
        g.app = original;
        window.setCallback((Window.Callback) Proxy.newProxyInstance(Window.Callback.class.getClassLoader(),
            new Class<?>[] {Window.Callback.class}, (self, method, args) -> {
                if (method.getName().equals("dispatchTouchEvent")) {
                    MotionEvent event = (MotionEvent) args[0];
                    boolean started = !g.swiping && !g.holding;
                    if (g.swipe(event)) {
                        // Báo cho app huỷ thao tác đang dở khi đã nhận ra cú vuốt ngang.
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
                }
                try {
                    return method.invoke(original, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }));
    }

    private PlayerGestures(Activity a) {
        activity = new WeakReference<>(a);
    }

    private static View find(Activity a, String name) {
        int id = Ids.of(a, name);
        return id == 0 ? null : a.findViewById(id);
    }

    // 0 là trình phát mở hết, càng lớn là càng kéo xuống sâu.
    private static float pulled(View root) {
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        return at[1] / (float) Math.max(root.getHeight(), 1);
    }

    private boolean inArtworkArea(Activity a, MotionEvent e) {
        if (session.get() == null) return false;
        View root = find(a, "player_root"), artwork = find(a, "artwork_container");
        if (root == null || artwork == null || !artwork.isShown() || pulled(root) > 0.02f) return false;
        View title = find(a, "title");
        float bottom = root.getHeight() * 0.6f;
        if (title != null && title.isShown()) {
            int[] at = new int[2];
            title.getLocationOnScreen(at);
            bottom = at[1];
        }
        return e.getRawY() > 90 * a.getResources().getDisplayMetrics().density && e.getRawY() < bottom;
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
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = e.getRawX();
                startY = e.getRawY();
                swiping = false;
                decor.removeCallbacks(hold);
                holdArmed = false;
                lyricTap = TitleBlock.onLyric(startX, startY);
                lyricsButtonTap = overLyricsButton(a, startX, startY);
                boolean inside = inArtworkArea(a, e);
                candidate = inside;
                side = startX < decor.getWidth() * 0.25f ? -1 : startX > decor.getWidth() * 0.75f ? 1 : 0;
                if (inside && side != 0 && CanvasSettings.preferences(a).getBoolean("hold_seek", true))
                {
                    holdArmed = true;
                    decor.postDelayed(hold, HOLD_MS);
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                candidate = false;
                decor.removeCallbacks(hold);
                return swiping;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(dx, dy) > ViewConfiguration.get(a).getScaledTouchSlop()) decor.removeCallbacks(hold);
                if (candidate && !swiping) {
                    int slop = ViewConfiguration.get(a).getScaledTouchSlop();
                    if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) candidate = false;
                    else if (Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        swiping = true;
                        moving = find(a, "fullplayerSongImage");
                    }
                }
                if (swiping) {
                    if (moving != null) moving.setTranslationX(dx);
                    if (stage != null) stage.slide(dx);
                }
                return swiping;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                decor.removeCallbacks(hold);
                if (lyricsButtonTap) {
                    lyricsButtonTap = false;
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - e.getDownTime() < 500
                            && Math.hypot(dx, dy) <= ViewConfiguration.get(a).getScaledTouchSlop()) {
                        // Canvas thu nhỏ vào ảnh bìa trước, rồi mới mở tab lời.
                        decor.post(() -> stage.shrinkThen(() -> openLyrics(a)));
                        return true;
                    }
                }
                if (lyricTap) {
                    lyricTap = false;
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - e.getDownTime() < 500
                            && Math.hypot(dx, dy) <= ViewConfiguration.get(a).getScaledTouchSlop()) {
                        // Nuốt cú chạm này (app nhận lệnh huỷ) rồi mới chạm vào nút lời.
                        decor.post(() -> openLyrics(a));
                        return true;
                    }
                }
                if (!swiping) return false;
                MediaSession current = session.get();
                if (e.getActionMasked() == MotionEvent.ACTION_UP && current != null
                        && Math.abs(dx) > a.getWindow().getDecorView().getWidth() * 0.2f) {
                    change(a, current, dx < 0);
                } else {
                    if (moving != null) moving.animate().translationX(0f).setDuration(220);
                    if (stage != null) stage.settle();
                }
                moving = null;
                swiping = false;
                return true;
            default:
                return swiping;
        }
    }

    // Chạm đúng nút lời đang nhìn thấy khi Canvas đang tràn màn hình.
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

    // Bấm nút lời của màn hình Now Playing (player_lyrics, không phải lyrics_button của mini player).
    private void openLyrics(Activity a) {
        View button = onScreen(a.getWindow().getDecorView(), id(a, "player_lyrics"));
        if (button == null) {
            report(a, "no player_lyrics");
            return;
        }
        if (!button.performClick()) report(a, "no click listener");
    }

    private static void report(Activity a, String what) {
        android.util.Log.w("Canvas", "open lyrics failed: " + what);
        android.widget.Toast.makeText(a, "Canvas lyrics: " + what, android.widget.Toast.LENGTH_LONG).show();
    }

    private static int id(Activity a, String name) {
        return Ids.of(a, name);
    }

    // Có thể có nhiều nút cùng id, chỉ lấy nút thật sự nằm trong màn hình.
    private static View onScreen(View view, int id) {
        if (id != 0 && view.getId() == id && view.isShown() && view.getGlobalVisibleRect(new android.graphics.Rect()))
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
        if (a == null || current == null || swiping) return;
        PlaybackState state = current.getController().getPlaybackState();
        if (state == null) return;
        target = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING)
            target += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        holding = true;
        candidate = false;
        ticks = 0;
        // Huỷ thao tác đang dở của app để không bật menu nhấn giữ.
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

    // Càng giữ lâu tua càng nhanh: 5 giây mỗi nhịp, sau đó 10 giây.
    private void seek() {
        MediaSession current = session.get();
        if (!holding || current == null || badge == null) return;
        MediaMetadata song = current.getController().getMetadata();
        long length = song == null ? 0 : song.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long before = target;
        target = Math.max(0, target + side * (ticks++ < 6 ? 5000 : 10000));
        if (length > 0) target = Math.min(target, Math.max(0, length - 1000));
        current.getController().getTransportControls().seekTo(target);
        // Rung nhẹ mỗi nhịp; chạm đầu hoặc cuối bài thì thôi.
        if (ticks > 1 && target != before) badge.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        badge.show(Math.round(Math.abs(target - seekFrom) / 1000.0));
        badge.postDelayed(tick, TICK_MS);
    }

    private void stopSeek() {
        holding = false;
        if (badge == null) return;
        SeekBadge gone = badge;
        badge = null;
        gone.removeCallbacks(tick);
        gone.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            if (gone.getParent() != null) ((ViewGroup) gone.getParent()).removeView(gone);
        });
    }

    // Trượt bài cũ ra hẳn rồi mới chuyển, bài mới trượt vào từ phía bên kia.
    private void change(Activity a, MediaSession current, boolean next) {
        int width = a.getWindow().getDecorView().getWidth();
        int out = next ? -width : width;
        View card = moving;
        if (card != null) card.animate().translationX(out).setDuration(180);
        if (stage != null) stage.leave(out);
        a.getWindow().getDecorView().postDelayed(() -> {
            MediaController.TransportControls controls = current.getController().getTransportControls();
            enterFrom = next ? 1 : -1;
            enterAt = SystemClock.uptimeMillis();
            if (next) controls.skipToNext(); else controls.skipToPrevious();
            if (card != null) {
                card.setTranslationX(-out);
                card.animate().translationX(0f).setStartDelay(60).setDuration(260)
                    .withEndAction(() -> card.animate().setStartDelay(0));
            }
            // Bài không đổi (chỉ phát lại từ đầu) thì đưa Canvas cũ về chỗ.
            a.getWindow().getDecorView().postDelayed(() -> { if (stage != null) stage.settle(); }, 500);
        }, 190);
    }

    // Giữ thanh trắng dưới vùng camera.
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

    // Tìm theo hình dạng: nhỏ, dẹt, nằm giữa và sát mép trên. Có thể là View hoặc ảnh trong khung rộng.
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
        if (sheet == null || !sheet.isAttachedToWindow()) sheet = sheetOf(root);
        float down = pulled(root);
        placeHandle(a, down < 0.01f);
        // Đang kéo thu nhỏ thì không tính lại vị trí tên bài và lời: chúng đi theo player.
        if (root instanceof ViewGroup && down < 0.01f) titles.update(a, (ViewGroup) root);
        // Mờ dần khi kéo, rồi rõ lại trước khi thu thành mini player.
        float alpha = down <= 0.01f ? 1f : Math.min(1f, Math.max(1f - down, (down - 0.6f) / 0.2f));
        if (alpha != lastAlpha) {
            sheet.setAlpha(alpha);
            lastAlpha = alpha;
        }
        return true;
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
