package app.voidhack.extension.applemusic.tablet;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;

import androidx.constraintlayout.widget.ConstraintLayout;

/**
 * Keeps the fixed-width tablet collection header usable in a narrow split window.
 *
 * Apple Music's w600dp header reserves a 300dp cover and a 160dp play button. The
 * resulting layout needs about 684dp before the title and action group can coexist.
 * ConstraintLayout still solves the original geometry at that width, while this
 * wrapper scales the solved tree into the actual window. Scaling during dispatch
 * keeps text, artwork and action buttons aligned, and the inverse event transform
 * keeps the native binding click targets in the same places as the pixels.
 */
public final class AdaptiveCollectionHeader extends ConstraintLayout {
    // 300dp artwork + 32dp gutter + 288dp action group + 32dp trailing margin.
    // Measuring at this width keeps the title and playback actions intact before the
    // complete header is uniformly fitted to a split window.
    private static final float DESIGN_WIDTH_DP = 684f;

    private final Matrix inverseTouch = new Matrix();
    private float contentScale = 1f;
    private int contentWidth;
    private final int[] location = new int[2];
    private int miniPlayerId = View.NO_ID;
    private int miniBlurId;
    private int viewportHeight;

    // RecyclerView can measure a detached header. Retain the settled bounds for the next
    // measure even if the list temporarily detaches the header during that pass.
    private final ViewTreeObserver.OnGlobalLayoutListener checkViewport = () -> {
        if (contentWidth <= 0) return;
        int height = visibleViewportHeight();
        if (height != viewportHeight) {
            viewportHeight = height;
            requestLayout();
        }
    };

    public AdaptiveCollectionHeader(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(false);
        setClipToPadding(false);
    }

    public AdaptiveCollectionHeader(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setClipChildren(false);
        setClipToPadding(false);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(checkViewport);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(checkViewport);
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int mode = MeasureSpec.getMode(widthSpec);
        int available = MeasureSpec.getSize(widthSpec);
        if (mode == MeasureSpec.UNSPECIFIED || available <= 0) {
            contentScale = 1f;
            contentWidth = 0;
            super.onMeasure(widthSpec, heightSpec);
            return;
        }

        float density = getResources().getDisplayMetrics().density;
        int designWidth = Math.max(available, Math.round(DESIGN_WIDTH_DP * density));
        float widthScale = available / (float) designWidth;
        contentWidth = designWidth;
        int virtualWidthSpec = MeasureSpec.makeMeasureSpec(designWidth, MeasureSpec.EXACTLY);
        int heightMode = MeasureSpec.getMode(heightSpec);
        int virtualHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        super.onMeasure(virtualWidthSpec, virtualHeightSpec);
        int virtualHeight = getMeasuredHeight();
        if (viewportHeight == 0) viewportHeight = visibleViewportHeight();
        int heightLimit = heightMode == MeasureSpec.UNSPECIFIED
                ? viewportHeight : Math.min(viewportHeight, MeasureSpec.getSize(heightSpec));
        contentScale = virtualHeight > 0 && heightLimit > 0
                ? Math.min(widthScale, heightLimit / (float) virtualHeight) : widthScale;
        int scaledHeight = Math.max(1, Math.round(virtualHeight * contentScale));
        int resolvedWidth = resolveSize(available, widthSpec);
        int resolvedHeight = resolveSize(scaledHeight, heightSpec);
        setMeasuredDimension(resolvedWidth, resolvedHeight);
    }

    private int visibleViewportHeight() {
        View root = getRootView();
        WindowInsets insets = getRootWindowInsets();
        Insets system = insets == null ? Insets.NONE
                : insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        if (root == this || root.getHeight() <= 0) {
            WindowManager manager = getContext().getSystemService(WindowManager.class);
            if (manager == null) return Integer.MAX_VALUE;
            return Math.max(1, manager.getCurrentWindowMetrics().getBounds().height() - system.top - system.bottom);
        }

        getLocationInWindow(location);
        int headerTop = location[1];
        root.getLocationInWindow(location);
        int windowTop = location[1] + system.top;
        int windowBottom = location[1] + root.getHeight() - system.bottom;
        if (miniPlayerId == View.NO_ID) {
            String pkg = getContext().getPackageName();
            miniPlayerId = getResources().getIdentifier("mini_player_content", "id", pkg);
            miniBlurId = getResources().getIdentifier("mini_player_blur", "id", pkg);
        }
        // Liquid Glass hides the blur while leaving the actual mini-player controls visible.
        int miniPlayerTop = Math.min(visibleTop(root, miniPlayerId), visibleTop(root, miniBlurId));
        return SplitControlsPolicy.headerViewportHeight(windowTop, windowBottom, headerTop, miniPlayerTop);
    }

    private int visibleTop(View root, int id) {
        View view = id == 0 ? null : root.findViewById(id);
        if (view == null || !view.isShown() || view.getHeight() <= 0) return Integer.MAX_VALUE;
        view.getLocationInWindow(location);
        return location[1];
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (contentScale == 1f || contentWidth <= 0) {
            super.dispatchDraw(canvas);
            return;
        }
        int save = canvas.save();
        canvas.scale(contentScale, contentScale);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (contentScale == 1f || contentWidth <= 0) return super.dispatchTouchEvent(event);
        MotionEvent transformed = MotionEvent.obtain(event);
        inverseTouch.reset();
        inverseTouch.setScale(1f / contentScale, 1f / contentScale);
        transformed.transform(inverseTouch);
        try {
            return super.dispatchTouchEvent(transformed);
        } finally {
            transformed.recycle();
        }
    }
}
