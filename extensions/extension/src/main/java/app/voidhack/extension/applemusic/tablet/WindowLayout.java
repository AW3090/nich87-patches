package app.voidhack.extension.applemusic.tablet;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/** Keeps the activity's resource variants in sync with its own window, including freeform. */
public final class WindowLayout {
    private static volatile boolean topNavigationNeedsCollisionBypass;

    private WindowLayout() {}

    private static boolean wide(Context context) {
        Rect bounds = context.getSystemService(WindowManager.class).getCurrentWindowMetrics().getBounds();
        return SplitControlsPolicy.useTabletLayout(bounds.width(), bounds.height());
    }

    public static Context forWindow(Context base) {
        // Android derives orientation from rounded dp sizes. A one-pixel difference can
        // disappear there. Override just this activity's orientation in that case.
        int orientation = wide(base) ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        Configuration current = base.getResources().getConfiguration();
        topNavigationNeedsCollisionBypass = false;
        if (orientation == current.orientation) return base;
        Configuration override = new Configuration();
        override.setTo(current);
        override.orientation = orientation;
        return base.createConfigurationContext(override);
    }

    /**
     * Apple hides an action when its measured toolbar rectangle intersects the top tabs.
     * The fitted split-window row is already kept clear of that toolbar, so the stale
     * Compose intersection must be ignored only while a real fit is active.
     */
    @SuppressWarnings("unused")
    public static Object filterTopNavTabsCoordinates(Object coordinates) {
        return topNavigationNeedsCollisionBypass ? null : coordinates;
    }

    public static void fitNavigation(View root) {
        String pkg = root.getContext().getPackageName();
        View bar = root.findViewById(root.getResources().getIdentifier("top_nav_blur", "id", pkg));
        if (bar == null || !(bar.getParent() instanceof View row) || row == root) return;
        int actionBarId = root.getResources().getIdentifier("floating_app_bar_container", "id", pkg);
        int optionBlurId = root.getResources().getIdentifier("option_button_blur", "id", pkg);
        // Apple sizes the blur to the measured Compose pill. Transform its dedicated parent
        // before drawing so tab presses can still animate the two children independently.
        View.OnLayoutChangeListener fit = (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (bar.getWidth() <= 0 || root.getWidth() <= 0) return;
            row.setScaleX(1f);
            row.setScaleY(1f);
            row.setTranslationX(0f);
            row.setTranslationY(0f);
            WindowInsets window = row.getRootWindowInsets();
            Insets safe = window == null ? Insets.NONE
                    : window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            float density = row.getResources().getDisplayMetrics().density;
            float left = safe.left;
            float right = root.getWidth() - safe.right;
            int[] rootLocation = new int[2];
            int[] rowLocation = new int[2];
            int[] barLocation = new int[2];
            root.getLocationOnScreen(rootLocation);
            row.getLocationOnScreen(rowLocation);
            bar.getLocationOnScreen(barLocation);
            float barLeft = barLocation[0] - rootLocation[0];
            float barRight = barLeft + bar.getWidth();
            float barCenterY = barLocation[1] - rootLocation[1] + bar.getHeight() / 2f;
            float actionCenterY = barCenterY;
            View actionBar = actionBarId == 0 ? null : findVisible(root, actionBarId);
            List<View> actions = actionBar == null || optionBlurId == 0
                    ? List.of() : findVisibleDescendants(actionBar, optionBlurId);
            if (!actions.isEmpty()) {
                float center = root.getWidth() / 2f;
                float centerSum = 0f;
                boolean hasLeftAction = false;
                boolean hasRightAction = false;
                for (View action : actions) {
                    int[] location = new int[2];
                    action.getLocationOnScreen(location);
                    float actionLeft = location[0] - rootLocation[0];
                    float actionRight = actionLeft + action.getWidth() * action.getScaleX();
                    float actionCenter = (actionLeft + actionRight) * 0.5f;
                    if (actionCenter < center) {
                        left = Math.max(left, actionRight);
                        hasLeftAction = true;
                    } else {
                        right = Math.min(right, actionLeft);
                        hasRightAction = true;
                    }
                    centerSum += location[1] - rootLocation[1] + action.getHeight() * action.getScaleY() / 2f;
                }
                float gap = 8f * density;
                if (hasLeftAction) left += gap;
                if (hasRightAction) right -= gap;
                actionCenterY = centerSum / actions.size();
            }
            SplitControlsPolicy.NavigationFit layout;
            if (right > left) {
                layout = new SplitControlsPolicy.NavigationFit(
                        root.getWidth(), Math.round(barLeft), Math.round(barRight), left, right,
                        barCenterY, actionCenterY);
            } else {
                layout = new SplitControlsPolicy.NavigationFit(
                        root.getWidth(), Math.round(barLeft), Math.round(barRight), safe.left, safe.right,
                        density, row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            }
            row.setPivotX(barLocation[0] - rowLocation[0] + bar.getWidth() * 0.5f);
            row.setPivotY(barLocation[1] - rowLocation[1] + bar.getHeight() * 0.5f);
            row.setScaleX(layout.scale);
            row.setScaleY(layout.scale);
            row.setTranslationX(layout.offset);
            row.setTranslationY(layout.offsetY);
            topNavigationNeedsCollisionBypass = actions.size() > 0
                    && (Math.abs(layout.scale - 1f) > 0.001f
                    || Math.abs(layout.offset) > 1f
                    || Math.abs(layout.offsetY) > 1f);
        };
        root.addOnLayoutChangeListener(fit);
        bar.addOnLayoutChangeListener(fit);
        View actionBar = actionBarId == 0 ? null : findVisible(root, actionBarId);
        if (actionBar != null) actionBar.addOnLayoutChangeListener(fit);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() ->
                fit.onLayoutChange(root, root.getLeft(), root.getTop(), root.getRight(), root.getBottom(), 0, 0, 0, 0));
        fit.onLayoutChange(root, root.getLeft(), root.getTop(), root.getRight(), root.getBottom(), 0, 0, 0, 0);
    }

    private static View findVisible(View root, int id) {
        if (root.getVisibility() != View.VISIBLE || root.getWidth() <= 0 || root.getHeight() <= 0) return null;
        if (root.getId() == id) return root;
        if (root instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = findVisible(group.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<View> findVisibleDescendants(View root, int id) {
        List<View> result = new ArrayList<>();
        collectVisible(root, id, result);
        return result;
    }

    private static void collectVisible(View view, int id, List<View> result) {
        if (view.getVisibility() != View.VISIBLE || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        if (view.getId() == id) result.add(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collectVisible(group.getChildAt(i), id, result);
        }
    }

    public static void watch(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        // Apple's edge-to-edge top tabs and player draw underneath a desktop title bar.
        // Reserve just the caption and let the app handle the remaining system insets.
        View content = activity.findViewById(android.R.id.content);
        int top = content.getPaddingTop();
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            int caption = insets.getInsets(WindowInsets.Type.captionBar()).top;
            view.setPadding(view.getPaddingLeft(), top + caption, view.getPaddingRight(), view.getPaddingBottom());
            return view.onApplyWindowInsets(insets.inset(0, caption, 0, 0));
        });
        boolean initial = wide(activity);
        // Most changes already recreate MainActivity. Catch retained windows without
        // rebuilding while dragging within the same layout, or when the IME opens.
        Runnable check = () -> {
            if (decor.isAttachedToWindow() && !activity.isFinishing() && !activity.isDestroyed()
                    && !activity.isChangingConfigurations() && wide(activity) != initial) {
                activity.recreate();
            }
        };
        decor.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l == oldR - oldL && b - t == oldB - oldT) return;
            v.removeCallbacks(check);
            if (wide(activity) != initial) v.post(check);
        });
    }
}
