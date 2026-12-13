package app.voidhack.extension.applemusic.menus;

import org.junit.Before;
import org.junit.Test;

import static app.voidhack.extension.applemusic.menus.BottomBarMinimizePolicy.State.EXPANDED;
import static app.voidhack.extension.applemusic.menus.BottomBarMinimizePolicy.State.MINIMIZED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class BottomBarMinimizePolicyTest {
    private enum Tab { HOME, LIBRARY, SEARCH }
    private final BottomBarMinimizePolicy<Tab> bar = new BottomBarMinimizePolicy<>();

    @Before public void showPlayer() {
        bar.updateTabs(Tab.HOME, null, Tab.SEARCH);
        bar.setMiniPlayerVisible(true);
    }

    @Test public void onlyNetDownwardTravelAwayFromTheTopCounts() {
        bar.onScroll(100f, true);
        bar.onScroll(27.5f, false);
        bar.onScroll(-4f, false);
        bar.onScroll(24f, false);
        assertEquals(EXPANDED, bar.state());
        bar.onScroll(0.5f, false);
        assertEquals(MINIMIZED, bar.state());
    }

    @Test public void pausesAndSmallReversalsKeepTheCompactRow() {
        bar.onScroll(200f, false);
        for (int i = 0; i < 4; i++) {
            bar.onScroll(-20f, false);
            bar.onScroll(21f, false);
        }
        bar.onScroll(0f, false);
        assertEquals(MINIMIZED, bar.state());
    }

    @Test public void sustainedUpwardTravelExpandsAwayFromTheTop() {
        bar.onScroll(100f, false);
        bar.onScroll(-31f, false);
        assertEquals(MINIMIZED, bar.state());
        bar.onScroll(-1f, false);
        assertEquals(EXPANDED, bar.state());
    }

    @Test public void settlingAtTheTopAlwaysExpands() {
        bar.onScroll(80f, false);
        bar.onScroll(0f, true);
        assertEquals(EXPANDED, bar.state());
    }

    @Test public void changingTabsClearsPartialTravelButRedrawingDoesNot() {
        bar.onScroll(47f, false);
        bar.updateTabs(Tab.LIBRARY, null, Tab.SEARCH);
        bar.onScroll(1f, false);
        assertEquals(EXPANDED, bar.state());
        assertFalse(bar.updateTabs(Tab.LIBRARY, null, Tab.SEARCH));
        bar.onScroll(47f, false);
        assertEquals(MINIMIZED, bar.state());
        bar.updateTabs(Tab.HOME, null, Tab.SEARCH);
        assertEquals(EXPANDED, bar.state());
        assertSame(Tab.HOME, bar.leftTab());
    }

    @Test public void openingTheSheetResetsTravelAndIgnoresListMotion() {
        bar.onScroll(60f, false);
        bar.setSheetCollapsed(false);
        assertEquals(EXPANDED, bar.state());
        bar.onScroll(90f, false);
        bar.setSheetCollapsed(true);
        bar.onScroll(47f, false);
        assertEquals(EXPANDED, bar.state());
        bar.onScroll(1f, false);
        assertEquals(MINIMIZED, bar.state());
    }

    @Test public void losingTheQueueRestoresNavigation() {
        bar.onScroll(90f, false);
        bar.setMiniPlayerVisible(false);
        bar.onScroll(90f, false);
        assertEquals(EXPANDED, bar.state());
        bar.setMiniPlayerVisible(true);
        bar.onScroll(1f, false);
        assertEquals(EXPANDED, bar.state());
    }

    @Test public void disablingExpandsAndDiscardsFlings() {
        bar.onScroll(90f, false);
        bar.setEnabled(false);
        bar.onScroll(90f, false);
        assertEquals(EXPANDED, bar.state());
        bar.setEnabled(true);
        bar.onScroll(1f, false);
        assertEquals(EXPANDED, bar.state());
    }

    @Test public void fixedTabSurvivesTabChangesAndFallsBackWhenUnavailable() {
        bar.updateTabs(Tab.HOME, Tab.LIBRARY, Tab.SEARCH);
        assertSame(Tab.LIBRARY, bar.leftTab());
        assertSame(Tab.SEARCH, bar.rightTab());
        bar.updateTabs(Tab.SEARCH, Tab.LIBRARY, Tab.SEARCH);
        assertSame(Tab.LIBRARY, bar.leftTab());
        assertNull(bar.rightTab());
        bar.updateTabs(Tab.SEARCH, null, Tab.SEARCH);
        assertSame(Tab.SEARCH, bar.leftTab());
        assertNull(bar.rightTab());
    }

    @Test public void searchIsNeverDuplicatedOrRestoredWhenHidden() {
        bar.updateTabs(Tab.LIBRARY, Tab.SEARCH, Tab.SEARCH);
        assertSame(Tab.SEARCH, bar.leftTab());
        assertNull(bar.rightTab());
        bar.updateTabs(Tab.LIBRARY, null, null);
        assertSame(Tab.LIBRARY, bar.leftTab());
        assertNull(bar.rightTab());
    }
}
