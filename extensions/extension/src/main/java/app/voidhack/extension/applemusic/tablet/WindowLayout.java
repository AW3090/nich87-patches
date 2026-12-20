package app.voidhack.extension.applemusic.tablet;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

/** Keeps the activity's resource variants in sync with its own window, including freeform. */
public final class WindowLayout {
    private WindowLayout() {}

    private static boolean wide(Context context) {
        Rect bounds = context.getSystemService(WindowManager.class).getCurrentWindowMetrics().getBounds();
        return SplitControlsPolicy.useTabletLayout(bounds.width(), bounds.height());
    }

    public static Context forWindow(Context base) {
        // Android derives orientation from rounded dp sizes. A one-pixel difference can
        // disappear there. Override just this activity's orientation in that case.
        int orientation = wide(base) ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        if (orientation == base.getResources().getConfiguration().orientation) return base;
        Configuration override = new Configuration();
        override.orientation = orientation;
        return base.createConfigurationContext(override);
    }

    public static void fitNavigation(View root) {
        String pkg = root.getContext().getPackageName();
        View bar = root.findViewById(root.getResources().getIdentifier("top_nav_blur", "id", pkg));
        if (bar == null || !(bar.getParent() instanceof View row) || row == root) return;
        // Apple sizes the blur to the measured Compose pill. Transform its dedicated parent
        // before drawing so tab presses can still animate the two children independently.
        View.OnLayoutChangeListener fit = (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (bar.getWidth() <= 0 || root.getWidth() <= 0) return;
            WindowInsets window = row.getRootWindowInsets();
            Insets safe = window == null ? Insets.NONE
                    : window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            SplitControlsPolicy.NavigationFit layout = new SplitControlsPolicy.NavigationFit(
                    root.getWidth(), row.getLeft() + bar.getLeft(), row.getLeft() + bar.getRight(), safe.left, safe.right,
                    row.getResources().getDisplayMetrics().density, row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            row.setPivotX((bar.getLeft() + bar.getRight()) * 0.5f);
            row.setPivotY((bar.getTop() + bar.getBottom()) * 0.5f);
            row.setScaleX(layout.scale);
            row.setScaleY(layout.scale);
            row.setTranslationX(layout.offset);
        };
        root.addOnLayoutChangeListener(fit);
        bar.addOnLayoutChangeListener(fit);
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
