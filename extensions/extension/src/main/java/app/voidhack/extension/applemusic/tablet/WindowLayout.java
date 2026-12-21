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
        boolean useTabletLayout = wide(base);
        // Compose can build the floating app bar before the first View layout pass. Set the
        // bypass while MainActivity is still attaching its window so Share and the other
        // option buttons are not removed by Apple's stale pre-fit collision check.
        topNavigationNeedsCollisionBypass = useTabletLayout;
        int orientation = useTabletLayout
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        Configuration current = base.getResources().getConfiguration();
        if (orientation == current.orientation) return base;
        Configuration override = new Configuration();
        override.setTo(current);
        override.orientation = orientation;
        return base.createConfigurationContext(override);
    }

    /**
     * Apple hides an action when its measured toolbar rectangle intersects the top tabs.
     * The fitted split-window row is already kept clear of that toolbar, so ignore the
     * stale Compose intersection while a real fit is active.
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
            SplitControlsPolicy.NavigationRegion region = new SplitControlsPolicy.NavigationRegion(
                    root.getWidth(), safe.left, safe.right, density,
                    row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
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
            View actionBar = actionBarId == 0 ? null : findVisibleDescendants(root, actionBarId).stream()
                    .findFirst().orElse(null);
            List<View> actions = actionBar == null || optionBlurId == 0
                    ? List.of() : findVisibleDescendants(actionBar, optionBlurId);
            float actionHeight = 0f;
            if (!actions.isEmpty()) {
                float centerSum = 0f;
                int[] location = new int[2];
                for (View action : actions) {
                    action.getLocationOnScreen(location);
                    float start = location[0] - rootLocation[0];
                    float end = start + action.getWidth() * action.getScaleX();
                    region.includeAction(Math.min(start, end), Math.max(start, end));
                    float height = action.getHeight() * action.getScaleY();
                    centerSum += location[1] - rootLocation[1] + height / 2f;
                    actionHeight += Math.abs(height);
                }
                actionCenterY = centerSum / actions.size();
                actionHeight /= actions.size();
            }
            SplitControlsPolicy.NavigationFit layout = new SplitControlsPolicy.NavigationFit(
                    Math.round(barLeft), Math.round(barRight), region,
                    barCenterY, actionCenterY, bar.getHeight(), actionHeight);
            row.setPivotX(barLocation[0] - rowLocation[0] + bar.getWidth() * 0.5f);
            row.setPivotY(barLocation[1] - rowLocation[1] + bar.getHeight() * 0.5f);
            row.setScaleX(layout.scaleX);
            row.setScaleY(layout.scaleY);
            row.setTranslationX(layout.offset);
            row.setTranslationY(layout.offsetY);
            // Compose still tests the unscaled row. A missing Share must be able to return
            // even when the fitted pill no longer needs a translation after a resize.
            topNavigationNeedsCollisionBypass = layout.clearsActions;
        };
        root.addOnLayoutChangeListener(fit);
        bar.addOnLayoutChangeListener(fit);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() ->
                fit.onLayoutChange(root, root.getLeft(), root.getTop(), root.getRight(), root.getBottom(), 0, 0, 0, 0));
        fit.onLayoutChange(root, root.getLeft(), root.getTop(), root.getRight(), root.getBottom(), 0, 0, 0, 0);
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
