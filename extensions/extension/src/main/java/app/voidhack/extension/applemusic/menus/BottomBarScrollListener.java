package app.voidhack.extension.applemusic.menus;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

final class BottomBarScrollListener extends RecyclerView.OnScrollListener {
    private final BottomBarMinimizer controller;
    private final View host;
    private final Rect hit = new Rect();
    private final int slop;
    private View target;
    private float downX;
    private float downY;
    private float lastY;
    private boolean vertical;
    private boolean released;
    private boolean couldScrollDown;
    private int pendingDy;

    BottomBarScrollListener(BottomBarMinimizer controller, View host) {
        this.controller = controller;
        this.host = host;
        slop = ViewConfiguration.get(host.getContext()).getScaledTouchSlop();
    }

    private void add(RecyclerView list) { list.addOnScrollListener(this); }
    private void remove(RecyclerView list) { list.removeOnScrollListener(this); }

    void reset() {
        if (target instanceof RecyclerView list) remove(list);
        target = null;
        vertical = released = false;
        pendingDy = 0;
    }

    private View scrollableAt(View view, int touchX, int touchY) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f
                || !view.getGlobalVisibleRect(hit) || !hit.contains(touchX, touchY)) return null;
        if (view instanceof ViewGroup group) {
            for (int index = group.getChildCount() - 1; index >= 0; index--) {
                View child = scrollableAt(group.getChildAt(index), touchX, touchY);
                if (child != null) return child;
            }
        }
        return view.canScrollVertically(1) || view.canScrollVertically(-1) ? view : null;
    }

    void afterTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            downX = event.getX();
            lastY = downY = event.getY();
            if (controller.excluded((int) downX, (int) downY)) return;
            target = scrollableAt(host, (int) downX, (int) downY);
            if (target instanceof RecyclerView list) add(list);
            if (target != null) couldScrollDown = target.canScrollVertically(1);
        } else if (target != null) {
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1 || !target.isShown()) {
                reset();
            } else if (action == MotionEvent.ACTION_UP) {
                released = true;
                if (!vertical) reset();
                else checkTop();
            } else if (action == MotionEvent.ACTION_MOVE) {
                float delta = lastY - event.getY();
                if (!vertical) {
                    float horizontal = Math.abs(downX - event.getX());
                    float distance = Math.abs(downY - event.getY());
                    if (Math.max(horizontal, distance) <= slop) return;
                    if (distance <= horizontal) {
                        reset();
                        return;
                    }
                    vertical = true;
                    delta -= Math.copySign(slop, delta);
                }
                lastY = event.getY();
                if (target instanceof RecyclerView) {
                    if (pendingDy != 0) controller.scroll(target, pendingDy, !target.canScrollVertically(-1));
                    pendingDy = 0;
                } else {
                    boolean atTop = !target.canScrollVertically(-1);
                    boolean canScrollDown = target.canScrollVertically(1);
                    if (delta < 0f || couldScrollDown) controller.scroll(target, delta, atTop);
                    couldScrollDown = canScrollDown;
                }
            }
        }
    }

    void checkTop() {
        if (target == null) return;
        if (!target.isShown()) reset();
        else if (released && !target.canScrollVertically(-1) && target.canScrollVertically(1)) {
            controller.scroll(target, 0f, true);
            reset();
        }
    }

    @Override public void onScrolled(RecyclerView list, int deltaX, int deltaY) {
        if (list != target || !list.isShown()) return;
        if (!vertical) pendingDy += deltaY;
        else controller.scroll(list, deltaY, !list.canScrollVertically(-1));
    }

    @Override public void onScrollStateChanged(RecyclerView list, int state) {
        if (list == target && vertical && state == RecyclerView.SCROLL_STATE_IDLE) {
            controller.scroll(list, 0f, !list.canScrollVertically(-1));
        }
    }
}
