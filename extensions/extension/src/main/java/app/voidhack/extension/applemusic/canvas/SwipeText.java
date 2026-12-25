package app.voidhack.extension.applemusic.canvas;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import java.util.ArrayList;
import java.util.List;

/**
 * Cho tên bài và nghệ sĩ trôi theo ngón tay khi vuốt chuyển bài. Chữ bị cắt trong đúng khoảng chỗ
 * của nó (từ lề trái tới cụm nút bên phải) nên không đè lên ảnh bìa hay nút bấm.
 */
final class SwipeText {
    private final List<View> texts = new ArrayList<>();
    private final List<float[]> origin = new ArrayList<>(); // translationX, alpha, khoảng nhìn thấy
    private final List<Rect> clips = new ArrayList<>();
    private ValueAnimator animator;
    private float offset, range = 1f;

    /** limit là view nằm bên phải chữ (cụm nút); không có thì dùng bề rộng của chính chữ. */
    void capture(View limit, View... views) {
        release();
        int[] at = new int[2], limitAt = new int[2];
        if (limit != null) limit.getLocationOnScreen(limitAt);
        for (View view : views) {
            if (view == null || !view.isShown() || view.getWidth() == 0) continue;
            view.getLocationOnScreen(at);
            float window = limit != null && limit.isShown() && limitAt[0] > at[0]
                    ? limitAt[0] - at[0] : view.getWidth();
            texts.add(view);
            origin.add(new float[] {view.getTranslationX(), view.getAlpha(), window});
            clips.add(view.getClipBounds());
            range = Math.max(range, window);
        }
    }

    void move(float x) {
        stop();
        set(x);
    }

    /** Huỷ cú vuốt: chữ quay về chỗ cũ. */
    void settle() {
        animate(offset, 0f, 0, 220, true);
    }

    /** Chữ của bài cũ trôi hẳn ra theo hướng vuốt. */
    void leave(boolean next) {
        animate(offset, next ? -range : range, 0, 100, false);
    }

    /** Chữ (đã là bài mới) trôi vào từ phía đối diện. */
    void enter(boolean next) {
        stop();
        float from = next ? range : -range;
        set(from);
        animate(from, 0f, 0, 160, true);
    }

    /** Trả chữ về nguyên trạng ngay lập tức. */
    void release() {
        stop();
        for (int i = 0; i < texts.size(); i++) restore(i);
        texts.clear();
        origin.clear();
        clips.clear();
        offset = 0f;
        range = 1f;
    }

    private void restore(int i) {
        View view = texts.get(i);
        view.setTranslationX(origin.get(i)[0]);
        view.setAlpha(origin.get(i)[1]);
        view.setClipBounds(clips.get(i));
    }

    private void set(float x) {
        offset = x;
        for (int i = 0; i < texts.size(); i++) {
            if (x == 0f) {
                restore(i);
                continue;
            }
            View view = texts.get(i);
            float[] was = origin.get(i);
            view.setTranslationX(was[0] + x);
            view.setAlpha(was[1] * (1f - 0.85f * Math.min(1f, Math.abs(x) / range)));
            int height = view.getHeight();
            // Toạ độ cắt tính theo view, nên phải trừ lại quãng đã dời.
            view.setClipBounds(new Rect(Math.round(-x), -height, Math.round(was[2] - x), height * 2));
        }
    }

    private void animate(float from, float to, long delay, long duration, boolean done) {
        stop();
        if (texts.isEmpty()) return;
        animator = ValueAnimator.ofFloat(from, to);
        animator.setStartDelay(delay);
        animator.setDuration(duration);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> set((Float) a.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override public void onAnimationCancel(Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(Animator a) {
                if (!cancelled && done) release();
            }
        });
        animator.start();
    }

    private void stop() {
        if (animator != null) animator.cancel();
        animator = null;
    }
}
