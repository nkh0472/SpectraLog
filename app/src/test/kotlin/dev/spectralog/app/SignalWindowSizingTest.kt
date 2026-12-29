package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM coverage for the floating signal-generator window sizing: default size,
 * both-axis drag clamps, scroll view cap and stored-size round trip.
 */
class SignalWindowSizingTest {
    private val density = 2.625f // 420 dpi phone
    private val screenWidth = 1080
    private val screenHeight = 2400

    @Test
    fun firstOpenIsACompactPanelInsteadOfFullWidthAndHeight() {
        // Width: 320 dp floating panel, not the 1028 px full width.
        val maxWidth = SignalWindowSizing.maxWidthPx(screenWidth, density)
        assertEquals(1028, maxWidth)
        assertEquals(840, SignalWindowSizing.defaultWidthPx(screenWidth, density))
        assertEquals(840, SignalWindowSizing.initialWidthPx(0, screenWidth, density))

        // Height: min(62% of screen, 560 dp) instead of the whole available height.
        val maxHeight = SignalWindowSizing.maxPanelHeightPx(screenHeight, density)
        assertEquals(2075, maxHeight)
        assertEquals(1470, SignalWindowSizing.defaultHeightCapPx(screenHeight, density))
        assertEquals(1470, SignalWindowSizing.initialHeightCapPx(0, screenHeight, density))
        assertTrue(
            SignalWindowSizing.initialHeightCapPx(0, screenHeight, density) < maxHeight,
        )
    }

    @Test
    fun stretchGoalTallPanelNeverCoversTheWholeScreen() {
        val maxHeight = SignalWindowSizing.maxPanelHeightPx(screenHeight, density)
        // A stored height larger than the screen clamps to the screen limit.
        assertEquals(maxHeight, SignalWindowSizing.initialHeightCapPx(5000, screenHeight, density))
        // A stored width larger than the screen clamps to the side margins.
        assertEquals(1028, SignalWindowSizing.initialWidthPx(5000, screenWidth, density))
        // Smaller than the minimum clamps up.
        assertEquals(630, SignalWindowSizing.initialWidthPx(100, screenWidth, density))
        assertEquals(315, SignalWindowSizing.initialHeightCapPx(100, screenHeight, density))
    }

    @Test
    fun draggingTheCornerHandleUpShrinksAndDownGrowsThePanel() {
        val content = 2000
        val available = SignalWindowSizing.maxPanelHeightPx(screenHeight, density)
        val startCap = SignalWindowSizing.initialHeightCapPx(0, screenHeight, density)
        val startVisible = SignalWindowSizing.visiblePanelHeightPx(startCap, content, available)
        assertEquals(1470, startVisible)

        // Drag up 400 px: the panel becomes shorter (not just narrower).
        val shorter = SignalWindowSizing.clampPanelHeightPx(
            heightPx = startVisible - 400,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(1070, shorter)
        assertEquals(
            1070,
            SignalWindowSizing.visiblePanelHeightPx(shorter, content, available),
        )

        // Drag down 300 px from there: the panel grows again.
        val taller = SignalWindowSizing.clampPanelHeightPx(
            heightPx = shorter + 300,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(1370, taller)
        assertEquals(
            1370,
            SignalWindowSizing.visiblePanelHeightPx(taller, content, available),
        )
    }

    @Test
    fun shrinkingBelowContentHeightKeepsTheCapSoTheContentScrolls() {
        val content = 2000
        val available = SignalWindowSizing.maxPanelHeightPx(screenHeight, density)
        val small = SignalWindowSizing.clampPanelHeightPx(
            heightPx = 700,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(700, small)
        // The scroll view is capped at 700 px while its content is 2000 px:
        // the viewport shrinks and the content scrolls instead of being held open.
        assertEquals(
            700,
            SignalWindowSizing.scrollHeightLimitPx(
                capPx = small,
                availablePx = available,
                bounded = true,
            ),
        )
        assertEquals(
            700,
            SignalWindowSizing.scrollHeightLimitPx(
                capPx = small,
                availablePx = 0,
                bounded = false,
            ),
        )
        assertEquals(700, SignalWindowSizing.visiblePanelHeightPx(small, content, available))
        assertTrue(SignalWindowSizing.visiblePanelHeightPx(small, content, available) < content)

        // The minimum height is the floor of the drag.
        val floor = SignalWindowSizing.clampPanelHeightPx(
            heightPx = 10,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(315, floor)
        assertEquals(315, SignalWindowSizing.visiblePanelHeightPx(floor, content, available))
    }

    @Test
    fun growingNeverCreatesADeadZoneBeyondTheContentHeight() {
        val content = 1200
        val available = SignalWindowSizing.maxPanelHeightPx(screenHeight, density)
        // Dragging way down clamps at the content height, not the screen limit.
        val capped = SignalWindowSizing.clampPanelHeightPx(
            heightPx = 2500,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(content, capped)
        assertEquals(content, SignalWindowSizing.visiblePanelHeightPx(capped, content, available))
        // From the fully grown state, dragging up shrinks immediately.
        val shrunk = SignalWindowSizing.clampPanelHeightPx(
            heightPx = content - 150,
            screenHeightPx = screenHeight,
            density = density,
            contentHeightPx = content,
        )
        assertEquals(content - 150, shrunk)
        // A content shorter than the minimum still yields a usable panel.
        assertEquals(
            315,
            SignalWindowSizing.clampPanelHeightPx(
                heightPx = 900,
                screenHeightPx = screenHeight,
                density = density,
                contentHeightPx = 200,
            ),
        )
    }

    @Test
    fun visibleHeightAlsoRespectsWhatTheParentOffers() {
        // The panel wraps to its content when the cap is larger.
        assertEquals(
            600,
            SignalWindowSizing.visiblePanelHeightPx(
                capPx = 1470,
                contentHeightPx = 600,
                availablePx = 2075,
            ),
        )
        // A parent offering less than the cap wins (small landscape host).
        assertEquals(
            800,
            SignalWindowSizing.visiblePanelHeightPx(
                capPx = 1470,
                contentHeightPx = 2000,
                availablePx = 800,
            ),
        )
        // Degenerate input never produces a negative height.
        assertEquals(0, SignalWindowSizing.visiblePanelHeightPx(0, 0, 0))
    }

    @Test
    fun rotationReclampsTheStoredSizeToTheNewScreen() {
        // Portrait 1080x2400 -> landscape 2400x1080; the activity handles the
        // configuration change in place, so the stored px size is re-clamped.
        val landscapeHeight = SignalWindowSizing.clampPanelHeightPx(
            heightPx = 1470,
            screenHeightPx = 1080,
            density = density,
        )
        assertEquals(755, landscapeHeight)
        assertEquals(
            2100,
            SignalWindowSizing.clampWidthPx(2100, screenWidthPx = 2400, density = density),
        )
        // Back to portrait: a width saved in landscape clamps to the portrait max.
        assertEquals(
            1028,
            SignalWindowSizing.clampWidthPx(2100, screenWidthPx = 1080, density = density),
        )
    }

    @Test
    fun storedSizeRoundTripsThroughDp() {
        val density = 3f
        val widthPx = 1000
        val heightPx = 900
        val widthDp = SignalWindowSizing.toDp(widthPx, density)
        val heightDp = SignalWindowSizing.toDp(heightPx, density)
        assertEquals(333, widthDp)
        assertEquals(300, heightDp)
        // 1000 px / 3 = 333.3 dp -> 333 dp -> 999 px (stored sizes are dp-rounded).
        assertEquals(
            999,
            SignalWindowSizing.initialWidthPx(widthDp, screenWidthPx = 1440, density = density),
        )
        assertEquals(
            heightPx,
            SignalWindowSizing.initialHeightCapPx(heightDp, screenHeightPx = 3200, density = density),
        )
        // Zero density is tolerated (never divides by zero).
        assertEquals(0, SignalWindowSizing.toDp(widthPx, 0f))
    }

    @Test
    fun tinyScreenNeverYieldsDegenerateBounds() {
        val density = 2f
        // 250 dp wide screen: the side margins would leave less than 240 dp, so
        // the minimum width wins and every drag stays on that single width.
        assertEquals(480, SignalWindowSizing.maxWidthPx(500, density))
        assertEquals(480, SignalWindowSizing.defaultWidthPx(500, density))
        assertEquals(480, SignalWindowSizing.clampWidthPx(100, 500, density))
        assertEquals(480, SignalWindowSizing.clampWidthPx(10000, 500, density))

        // 400 dp tall screen: the panel height floor equals the screen limit.
        assertEquals(240, SignalWindowSizing.maxPanelHeightPx(400, density))
        assertEquals(240, SignalWindowSizing.defaultHeightCapPx(400, density))
        assertEquals(240, SignalWindowSizing.clampPanelHeightPx(1000, 400, density))
        assertEquals(240, SignalWindowSizing.clampPanelHeightPx(10, 400, density))
    }
}
