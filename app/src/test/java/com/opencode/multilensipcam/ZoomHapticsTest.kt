package com.opencode.multilensipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomHapticsTest {

    @Test
    fun stopButtonHapticSkipsCurrentStopAndFiresForDifferentStops() {
        // Already at the clicked stop (exact or within 0.01x rounding tolerance) -> NO haptic
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(1.0f, 1.0f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(0.6f, 0.6f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(3.0f, 3.0f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(6.0f, 6.0f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(0.602f, 0.6f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(0.995f, 1.0f))
        assertFalse(PreviewZoom.shouldTriggerStopHaptic(3.009f, 3.0f))

        // Switching to a different zoom ratio -> YES haptic
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(1.0f, 0.6f))
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(1.0f, 3.0f))
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(1.0f, 6.0f))
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(1.5f, 1.0f))
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(1.02f, 1.0f))
        assertTrue(PreviewZoom.shouldTriggerStopHaptic(10.0f, 6.0f))
    }

    @Test
    fun crossingDetentsUpwardAndDownwardTriggersAt06_1_2_3_6() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.5f, maxZoom = 10f, currentRatio = 0.5f)
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 6f), tracker.activeDetents)
        assertEquals(10f, tracker.maxBoundary)

        // Sweep upward from 0.5x across 0.6, 1, 2, 3, 6
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.55f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.61f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.85f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(1.02f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(1.50f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(1.90f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.02f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.50f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.90f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(3.05f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(4.5f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(6.05f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(8.0f))

        // Sweep downward from 8.0x across 6, 3, 2, 1, 0.6
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(6.3f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(5.95f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(4.0f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.95f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.3f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(1.98f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(1.5f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.98f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.75f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.59f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.50f))
    }

    @Test
    fun crossing2xDetentWithJitterFiresOncePerDirection() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 1.5f)

        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(1.9f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.0f))
        // Jitter within 2x hysteresis band [1.95, 2.05] must not re-fire
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(1.98f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.03f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.0f))

        // Exit cleanly above band, then cross downward across 2x -> fires once
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.15f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(1.99f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.01f))
    }

    @Test
    fun clampedUltrawide06DetentTriggersOnceAndRearmsAfterBackingOff() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 1.0f)

        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.8f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.6f))
        // Staying clamped at 0.6x or tiny jitter must not repeat
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.6f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.608f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.6f))

        // Move clearly above hysteresis band (> 0.615) and return to 0.6x
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.65f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.6f))
    }

    @Test
    fun maxZoom10xTriggersOnceDoesNotRepeatWhileClampedAndRearmsAfterBackoff() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 6.5f)

        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.5f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.95f))
        // Reaching 10x fires MAX_ZOOM_REACHED once
        assertEquals(ZoomHapticEvent.MAX_ZOOM_REACHED, tracker.onZoomChanged(10.0f))

        // Staying clamped at 10x or slight jitter must NOT fire again
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(10.0f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.99f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.82f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(10.0f))

        // Backing off clearly below 10x (<= 9.75x) re-arms, then re-reaching 10x fires again
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.6f))
        assertEquals(ZoomHapticEvent.MAX_ZOOM_REACHED, tracker.onZoomChanged(10.0f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(10.0f))
    }

    @Test
    fun startingOnDetentOrMaxDoesNotFalselyTriggerWhenMovingAway() {
        val tracker = ZoomDetentTracker()
        for (startDetent in listOf(0.6f, 1f, 2f, 3f, 6f)) {
            tracker.configure(minZoom = 0.5f, maxZoom = 10f, currentRatio = startDetent)
            assertEquals(
                "Moving slightly above $startDetent should not trigger",
                ZoomHapticEvent.NONE,
                tracker.onZoomChanged(startDetent * 1.01f)
            )
            assertEquals(
                "Moving further above $startDetent should not trigger",
                ZoomHapticEvent.NONE,
                tracker.onZoomChanged(startDetent * 1.15f)
            )

            tracker.reset(startDetent)
            assertEquals(
                "Moving slightly below $startDetent should not trigger",
                ZoomHapticEvent.NONE,
                tracker.onZoomChanged(startDetent * 0.99f)
            )
            assertEquals(
                "Moving further below $startDetent should not trigger",
                ZoomHapticEvent.NONE,
                tracker.onZoomChanged(startDetent * 0.85f)
            )
        }

        // Starting already at 10x must not fire while remaining at 10x
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 10f)
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(10f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(9.9f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(10f))
    }

    @Test
    fun jitterAroundDetentFiresOnlyOnceUntilCleanlyLeavingBand() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 2.5f)

        // First crossing of 3.0x fires once
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(3.01f))
        // Rapid jitter within hysteresis band [2.925, 3.075] does not re-trigger
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.98f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(3.02f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(2.95f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(3.05f))

        // Deliberately exit above band (> 3.075), then cross downward -> fires again
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(3.15f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.99f))
    }

    @Test
    fun respectsUltrawideSlightlyAbove06AndCamerasWithout10x() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.7f, maxZoom = 8f, currentRatio = 1.0f)
        assertEquals(listOf(0.7f, 1f, 2f, 3f, 6f), tracker.activeDetents)
        assertNull(tracker.maxBoundary)

        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(0.7f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(0.7f))

        // Reaches upper cap 8x (< 10x) -> no MAX_ZOOM_REACHED
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(1.2f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.2f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(3.2f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(6.2f))
        assertEquals(ZoomHapticEvent.NONE, tracker.onZoomChanged(8.0f))
    }

    @Test
    fun fastSwipeStraightTo10xEmitsMaxAndRearmsIntermediateDetents() {
        val tracker = ZoomDetentTracker()
        tracker.configure(minZoom = 0.6f, maxZoom = 10f, currentRatio = 1.0f)

        // Single jump 1.0 -> 10.0 prioritizes MAX_ZOOM_REACHED
        assertEquals(ZoomHapticEvent.MAX_ZOOM_REACHED, tracker.onZoomChanged(10.0f))
        // Coming back down still fires 6x, 3x, and 2x properly
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(5.9f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(2.9f))
        assertEquals(ZoomHapticEvent.DETENT_TICK, tracker.onZoomChanged(1.9f))
    }
}
