package app.voidhack.extension.applemusic.tablet;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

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
    private static final float DESIGN_WIDTH_DP = 652f;

    private final Matrix inverseTouch = new Matrix();
    private float contentScale = 1f;
    private int contentWidth;
    private int contentHeight;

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

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int mode = MeasureSpec.getMode(widthSpec);
        int available = MeasureSpec.getSize(widthSpec);
        if (mode == MeasureSpec.UNSPECIFIED || available <= 0) {
            contentScale = 1f;
            contentWidth = 0;
            contentHeight = 0;
            super.onMeasure(widthSpec, heightSpec);
            return;
        }

        float density = getResources().getDisplayMetrics().density;
        int designWidth = Math.max(available, Math.round(DESIGN_WIDTH_DP * density));
        float widthScale = available / (float) designWidth;
        contentWidth = designWidth;
        int virtualWidthSpec = MeasureSpec.makeMeasureSpec(designWidth, MeasureSpec.EXACTLY);
        int heightMode = MeasureSpec.getMode(heightSpec);
        int virtualHeightSpec = heightMode == MeasureSpec.EXACTLY
                ? heightSpec : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        super.onMeasure(virtualWidthSpec, virtualHeightSpec);
        int virtualHeight = getMeasuredHeight();
        contentHeight = virtualHeight;
        float heightScale = 1f;
        if (heightMode == MeasureSpec.AT_MOST && virtualHeight > 0) {
            heightScale = Math.min(1f, available / (float) virtualHeight);
        }
        contentScale = Math.min(widthScale, heightScale);
        int scaledHeight = Math.max(1, Math.round(virtualHeight * contentScale));
        int resolvedWidth = resolveSize(available, widthSpec);
        int resolvedHeight = heightMode == MeasureSpec.EXACTLY
                ? available : resolveSize(scaledHeight, heightSpec);
        setMeasuredDimension(resolvedWidth, resolvedHeight);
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
