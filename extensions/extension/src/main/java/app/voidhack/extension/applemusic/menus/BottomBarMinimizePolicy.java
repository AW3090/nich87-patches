package app.voidhack.extension.applemusic.menus;

final class BottomBarMinimizePolicy<T> {
    enum State { EXPANDED, MINIMIZED }

    private State state = State.EXPANDED;
    private boolean enabled = true;
    private boolean miniPlayerVisible;
    private boolean sheetCollapsed = true;
    private float distance;
    private T active;
    private T left;
    private T right;

    State state() { return state; }
    T leftTab() { return left; }
    T rightTab() { return right; }

    // Only live menu items are passed here. Identity changes when the app rebuilds its tabs.
    boolean updateTabs(T selected, T fixed, T search) {
        T nextLeft = fixed != null ? fixed : selected;
        T nextRight = search == selected || search == nextLeft ? null : search;
        if (active == selected && left == nextLeft && right == nextRight) return false;
        active = selected;
        left = nextLeft;
        right = nextRight;
        expand();
        return true;
    }

    boolean canMinimize() {
        return enabled && active != null && miniPlayerVisible && sheetCollapsed;
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) expand();
    }

    void setMiniPlayerVisible(boolean visible) {
        miniPlayerVisible = visible;
        if (!visible) expand();
    }

    void setSheetCollapsed(boolean collapsed) {
        sheetCollapsed = collapsed;
        if (!collapsed) expand();
    }

    void expand() {
        state = State.EXPANDED;
        distance = 0f;
    }

    void onScroll(float deltaDp, boolean atTop) {
        if (!canMinimize()) return;
        if (atTop) {
            expand();
        } else if (state == State.EXPANDED) {
            distance = Math.max(0f, distance + deltaDp);
            if (distance >= 48f) {
                state = State.MINIMIZED;
                distance = 0f;
            }
        } else {
            distance = Math.max(0f, distance - deltaDp);
            if (distance >= 32f) expand();
        }
    }
}
