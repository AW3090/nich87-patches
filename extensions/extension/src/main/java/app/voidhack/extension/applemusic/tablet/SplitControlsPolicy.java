package app.voidhack.extension.applemusic.tablet;

/** Pure-JVM layout and immersive system-bar policies for split-view Now Playing. */
public final class SplitControlsPolicy {
    public static final float NATIVE_TOP_INSET = 0.08f;
    public static final float COMPACT_TOP_INSET = 0.015625f;
    public static final float TABLET_TOP_INSET = 0.24f;

    /** Matches View.SYSTEM_UI_FLAG_HIDE_NAVIGATION (0x2). */
    public static final int FLAG_HIDE_NAVIGATION = 0x0002;

    /** Matches View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION (0x1002). */
    public static final int FLAG_LYRICS_IMMERSIVE = 0x1002;

    private SplitControlsPolicy() {}

    public static boolean useTabletLayout(int width, int height) {
        return width > height;
    }

    /** All coordinates are window-relative, with system insets already removed. */
    public static int headerViewportHeight(int windowTop, int windowBottom, int headerTop, int miniPlayerTop) {
        int top = Math.max(windowTop, headerTop);
        int bottom = miniPlayerTop > top ? Math.min(windowBottom, miniPlayerTop) : windowBottom;
        return Math.max(1, bottom - top);
    }

    /** Reserve Back, Share and More even if Compose has already removed one of them. */
    public static final class NavigationRegion {
        private final float gap;
        private final int width;
        private float left;
        private float right;

        public NavigationRegion(int width, int insetLeft, int insetRight, float density, boolean rtl) {
            gap = 8f * density;
            this.width = width;
            left = insetLeft + (rtl ? 96f : 48f) * density + gap;
            right = width - insetRight - (rtl ? 48f : 96f) * density - gap;
        }

        public void includeAction(float actionLeft, float actionRight) {
            if (actionLeft + actionRight < width) {
                left = Math.max(left, actionRight + gap);
            } else {
                right = Math.min(right, actionLeft - gap);
            }
        }
    }

    /** Keep the pill centered whenever possible, then shift it before shrinking it. */
    public static final class NavigationFit {
        public final float scale;
        public final float scaleX;
        public final float scaleY;
        public final float offset;
        public final float offsetY;
        public final boolean clearsActions;

        public NavigationFit(int width, int left, int right, int insetLeft, int insetRight,
                             float density, boolean rtl) {
            this(left, right, new NavigationRegion(width, insetLeft, insetRight, density, rtl),
                    0f, 0f, 0f, 0f);
        }

        public NavigationFit(int left, int right, NavigationRegion region,
                             float barCenterY, float actionCenterY, float barHeight, float actionHeight) {
            this(region.width, left, right, region.left, region.right,
                    barCenterY, actionCenterY, barHeight, actionHeight);
        }

        /** Fits the pill between the measured floating actions instead of guessed dp margins. */
        public NavigationFit(int width, int left, int right, float availableLeft, float availableRight,
                             float barCenterY, float actionCenterY, float barHeight, float actionHeight) {
            availableLeft = Math.max(0f, availableLeft);
            availableRight = Math.min(width, availableRight);
            float size = right - left;
            if (size <= 0f) {
                scale = 1f;
                scaleX = 1f;
                scaleY = barHeight > 0f && actionHeight > 0f ? actionHeight / barHeight : 1f;
                offset = 0f;
                offsetY = actionCenterY - barCenterY;
                clearsActions = false;
                return;
            }
            float fitted = Math.min(size, Math.max(1f, availableRight - availableLeft));
            scale = fitted / size;
            scaleX = scale;
            scaleY = barHeight > 0f && actionHeight > 0f ? actionHeight / barHeight : 1f;
            offset = Math.max(availableLeft, Math.min(left, availableRight - fitted))
                    + (fitted - size) / 2f - left;
            offsetY = actionCenterY - barCenterY;
            float center = (left + right) / 2f + offset;
            float halfWidth = size * scaleX / 2f;
            clearsActions = center - halfWidth >= availableLeft - 0.001f
                    && center + halfWidth <= availableRight + 0.001f;
        }

        /** Compatibility constructor for callers that only need horizontal fitting. */
        public NavigationFit(int width, int left, int right, float availableLeft, float availableRight,
                             float barCenterY, float actionCenterY) {
            this(width, left, right, availableLeft, availableRight,
                    barCenterY, actionCenterY, 0f, 0f);
        }
    }

    public static boolean protectsCollapseStart(boolean hitsSing, int smallestWidthDp,
            boolean windowInLandscape, java.util.function.BooleanSupplier hitsLowerControls) {
        return hitsSing || (smallestWidthDp >= 600 && windowInLandscape && hitsLowerControls.getAsBoolean());
    }

    /** Visible root-relative bounds of the tablet controls column below transport. */
    public static final class CollapseZone {
        private int left;
        private int right;
        private final int bottom;
        private int transportBottom = Integer.MIN_VALUE;
        private int actionTop = Integer.MAX_VALUE;

        public CollapseZone(int left, int right, int bottom) {
            this.left = left;
            this.right = right;
            this.bottom = bottom;
        }

        public void includeHorizontalSpan(int left, int right) {
            this.left = Math.min(this.left, left);
            this.right = Math.max(this.right, right);
        }

        public void includeSplitColumn(boolean rtl, int pageLeft, int pageRight,
                int columnLeft, int columnRight) {
            includeHorizontalSpan(rtl ? columnLeft : pageLeft, rtl ? pageRight : columnRight);
        }

        public void includeTransportBottom(int bottom) {
            transportBottom = Math.max(transportBottom, bottom);
        }

        public void includeActionTop(int top) {
            actionTop = Math.min(actionTop, top);
        }

        public boolean contains(int x, int y) {
            int top = transportBottom == Integer.MIN_VALUE ? actionTop : transportBottom;
            return x >= left && x < right && y >= top && y < bottom;
        }
    }

    /** Returns the timed-lyrics top inset fraction for the current viewport. */
    public static float lyricsTopInsetFraction(
            boolean splitInstalled, int smallestScreenWidthDp, int screenWidthDp) {
        if (!splitInstalled) return NATIVE_TOP_INSET;
        if (smallestScreenWidthDp >= 600 && screenWidthDp >= 720) {
            return TABLET_TOP_INSET;
        }
        return COMPACT_TOP_INSET;
    }

    /**
     * Computes updated {@code decorView.getSystemUiVisibility()} flags matching Apple Music's own
     * lyrics immersive toggle ({@code f1.g(..., LYRICS)} / {@code PlayerLyricsViewFragment.x2}).
     */
    public static int applySystemNavHidden(int currentFlags, boolean hide) {
        boolean isHidden = (currentFlags & FLAG_HIDE_NAVIGATION) == FLAG_HIDE_NAVIGATION;
        if (hide) {
            return isHidden ? currentFlags : (currentFlags | FLAG_LYRICS_IMMERSIVE);
        }
        return isHidden ? (currentFlags & ~FLAG_LYRICS_IMMERSIVE) : currentFlags;
    }
}
