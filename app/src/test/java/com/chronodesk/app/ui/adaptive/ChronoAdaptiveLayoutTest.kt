package com.chronodesk.app.ui.adaptive

import com.chronodesk.app.data.model.ClockSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChronoAdaptiveLayoutTest {

    @Test
    fun `vivo X Fold3 outer cover screen portrait classifies as OUTER_PORTRAIT compact width`() {
        // 1172x2748 @ 520dpi (3.25x) => 361x846dp
        val layout = resolveChronoWindowLayout(widthDp = 361f, heightDp = 846f, density = 3.25f)
        assertEquals(ChronoScreenFormFactor.OUTER_PORTRAIT, layout.formFactor)
        assertTrue(layout.isPortraitStack)
        assertTrue(layout.isCompactWidth)
        assertFalse(layout.isFoldableInner)
        assertFalse(layout.isInnerDashboard)
        assertFalse(layout.isTabletop)
    }

    @Test
    fun `vivo X Fold3 outer cover screen landscape classifies as COMPACT_LANDSCAPE compact height`() {
        // 2748x1172 @ 520dpi (3.25x) => 846x361dp
        val layout = resolveChronoWindowLayout(widthDp = 846f, heightDp = 361f, density = 3.25f)
        assertEquals(ChronoScreenFormFactor.COMPACT_LANDSCAPE, layout.formFactor)
        assertTrue(layout.isCompactHeight)
        assertFalse(layout.isCompactWidth)
        assertFalse(layout.isPortraitStack)
        assertFalse(layout.isFoldableInner)
    }

    @Test
    fun `vivo X Fold3 inner unfolded screen classifies as INNER_SQUARE in both natural and rotated orientations`() {
        // Natural unfolded: 2200x2480 @ 520dpi => 677x763dp (after 32dp top cutout => 677x731dp)
        val naturalInner = resolveChronoWindowLayout(widthDp = 677f, heightDp = 731f, density = 3.25f)
        assertEquals(ChronoScreenFormFactor.INNER_SQUARE, naturalInner.formFactor)
        assertTrue(naturalInner.isFoldableInner)
        assertTrue(naturalInner.isInnerDashboard)
        assertFalse(naturalInner.isCompactHeight)
        assertFalse(naturalInner.isCompactWidth)
        assertFalse(naturalInner.isPortraitStack)

        // Rotated unfolded: 2480x2200 @ 520dpi => 763x677dp
        val rotatedInner = resolveChronoWindowLayout(widthDp = 763f, heightDp = 677f, density = 3.25f)
        assertEquals(ChronoScreenFormFactor.INNER_SQUARE, rotatedInner.formFactor)
        assertTrue(rotatedInner.isFoldableInner)
        assertTrue(rotatedInner.isInnerDashboard)
        assertFalse(rotatedInner.isTabletop)
    }

    @Test
    fun `vivo X Fold3 horizontal half-opened posture activates TABLETOP with hinge bounds`() {
        val hinge = HingePosture(
            isHalfOpenedHorizontal = true,
            hingeBoundsTopPx = 1080,
            hingeBoundsBottomPx = 1120
        )
        val layout = resolveChronoWindowLayout(
            widthDp = 763f,
            heightDp = 677f,
            hingePosture = hinge,
            density = 3.25f
        )
        assertEquals(ChronoScreenFormFactor.TABLETOP, layout.formFactor)
        assertTrue(layout.isTabletop)
        assertTrue(layout.isInnerDashboard)
        assertNotNull(layout.topPaneHeightDp)
        assertEquals(1080f / 3.25f, layout.topPaneHeightDp ?: 0f, 0.5f)
        assertTrue("hingeGapDp should be at least 12dp", layout.hingeGapDp >= 12f)
    }

    @Test
    fun `standard phones Xiaomi 6 and Xiaomi 11 stay COMPACT_LANDSCAPE with zero regression`() {
        val mi6 = resolveChronoWindowLayout(widthDp = 640f, heightDp = 360f, density = 3.0f)
        assertEquals(ChronoScreenFormFactor.COMPACT_LANDSCAPE, mi6.formFactor)
        assertTrue(mi6.isCompactHeight)
        assertTrue(mi6.isCompactWidth)
        assertFalse(mi6.isFoldableInner)

        val mi11 = resolveChronoWindowLayout(widthDp = 914f, heightDp = 411f, density = 3.5f)
        assertEquals(ChronoScreenFormFactor.COMPACT_LANDSCAPE, mi11.formFactor)
        assertFalse(mi11.isCompactHeight)
        assertFalse(mi11.isCompactWidth)
        assertFalse(mi11.isFoldableInner)
    }

    @Test
    fun `ClockSettings orientationMode normalizes AUTO LANDSCAPE PORTRAIT safely`() {
        assertEquals("AUTO", ClockSettings().normalizedOrientationMode)
        assertEquals("LANDSCAPE", ClockSettings(orientationMode = "landscape").normalizedOrientationMode)
        assertEquals("PORTRAIT", ClockSettings(orientationMode = " PORTRAIT ").normalizedOrientationMode)
        assertEquals("AUTO", ClockSettings(orientationMode = "INVALID").normalizedOrientationMode)
    }
}
