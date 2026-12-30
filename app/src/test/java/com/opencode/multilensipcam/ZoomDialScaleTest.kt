package com.opencode.multilensipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ZoomDialScaleTest {

    @Test
    fun labelsEnforceAtMostOneDecimalPlaceAndTrimZeroes() {
        assertEquals("0.6×", PreviewZoom.label(0.6f))
        assertEquals("0.6×", PreviewZoom.label(0.64f))
        assertEquals("0.7×", PreviewZoom.label(0.67f))
        assertEquals("1×", PreviewZoom.label(1.0f))
        assertEquals("1×", PreviewZoom.label(1.04f))
        assertEquals("1.1×", PreviewZoom.label(1.06f))
        assertEquals("1.5×", PreviewZoom.label(1.5f))
        assertEquals("2×", PreviewZoom.label(2.0f))
        assertEquals("3×", PreviewZoom.label(3.0f))
        assertEquals("6×", PreviewZoom.label(6.0f))
        assertEquals("9.9×", PreviewZoom.label(9.94f))
        assertEquals("10×", PreviewZoom.label(9.96f))
        assertEquals("10×", PreviewZoom.label(10.0f))

        // NativePreviewZoom compact formatter matches PreviewZoom.label precision
        assertEquals("0.7×", NativePreviewZoom.formatCompactZoom(0.67f, withSuffix = true))
        assertEquals("0.7", NativePreviewZoom.formatCompactZoom(0.67f, withSuffix = false))
        assertEquals("1×", NativePreviewZoom.formatCompactZoom(1.04f, withSuffix = true))
        assertEquals("10×", NativePreviewZoom.formatCompactZoom(9.96f, withSuffix = true))
    }

    @Test
    fun zoomToDialPositionAndInverseMatchExactAnchorsAndRoundTrip() {
        val expected = listOf(
            0.5f to -1f,
            0.6f to 0f,
            0.7f to 1f,
            1.0f to 4f,
            1.5f to 9f,
            2.0f to 14f,
            2.4f to 16f,
            3.0f to 19f,
            4.5f to 22f,
            6.0f to 25f,
            8.5f to 30f,
            10.0f to 33f
        )

        for ((zoom, expectedPos) in expected) {
            val pos = PreviewZoom.zoomToDialPosition(zoom)
            assertEquals("zoomToDialPosition($zoom)", expectedPos, pos, 1e-4f)
            assertEquals("dialPositionToZoom($expectedPos)", zoom, PreviewZoom.dialPositionToZoom(pos), 1e-4f)
        }

        // Dense round-trip sweep across [0.5, 10.0]
        var z = 0.5f
        while (z <= 10.0f + 1e-4f) {
            val pos = PreviewZoom.zoomToDialPosition(z)
            val recovered = PreviewZoom.dialPositionToZoom(pos)
            assertEquals("Round-trip failed for $z", z, recovered, 1e-4f)
            z += 0.05f
        }
    }

    @Test
    fun buildDialTicksFor06To10Has100PercentUniformDensityAndExactMajorAlignment() {
        val ticks = PreviewZoom.buildDialTicks(0.6f, 10f)
        assertEquals(34, ticks.size)

        // Every adjacent tick pair must be separated by exactly 1.0 dial unit
        for (i in 0 until ticks.size - 1) {
            val delta = ticks[i + 1].position - ticks[i].position
            assertTrue(
                "Non-uniform tick spacing between ${ticks[i]} and ${ticks[i + 1]}: $delta",
                abs(delta - 1f) < 1e-4f
            )
        }

        // Every tick must map 1-to-1 with dialPositionToZoom and have strictly ascending zoom
        for (i in ticks.indices) {
            val tick = ticks[i]
            assertEquals(tick.zoom, PreviewZoom.dialPositionToZoom(tick.position), 1e-4f)
            if (i > 0) {
                assertTrue(tick.zoom > ticks[i - 1].zoom)
            }
            if (!tick.isMajor) {
                assertNull(tick.label)
            }
        }

        // Major ticks land at exact [0.6, 1, 2, 3, 6, 10] with exact labels
        val majors = ticks.filter { it.isMajor }
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 6f, 10f), majors.map { it.zoom })
        assertEquals(listOf("0.6×", "1×", "2×", "3×", "6×", "10×"), majors.map { it.label })
        assertEquals(listOf(0f, 4f, 14f, 19f, 25f, 33f), majors.map { it.position })
    }

    @Test
    fun buildDialTicksHandlesExtrapolatedUltrawideNonIntegerMinAndCappedMax() {
        // min = 0.5f adds uniform minor tick at -1f below 0.6x major
        val wideTicks = PreviewZoom.buildDialTicks(0.5f, 20f)
        assertEquals(35, wideTicks.size)
        assertEquals(0.5f, wideTicks.first().zoom, 1e-4f)
        assertEquals(-1f, wideTicks.first().position, 1e-4f)
        assertEquals(false, wideTicks.first().isMajor)
        assertEquals(10f, wideTicks.last().zoom, 1e-4f)
        for (i in 0 until wideTicks.size - 1) {
            assertEquals(1f, wideTicks[i + 1].position - wideTicks[i].position, 1e-4f)
        }

        // Non-0.6 ultrawide min = 0.68f (pos 0.8) must skip cramped minor tick at pos 1.0 (0.7f)
        val nonStandardMinTicks = PreviewZoom.buildDialTicks(0.68f, 6f)
        assertEquals(0.68f, nonStandardMinTicks.first().zoom, 1e-4f)
        assertEquals(true, nonStandardMinTicks.first().isMajor)
        assertEquals("0.7×", nonStandardMinTicks.first().label)
        for (i in 0 until nonStandardMinTicks.size - 1) {
            val spacing = nonStandardMinTicks[i + 1].position - nonStandardMinTicks[i].position
            assertTrue("Cramped tick pair detected with spacing $spacing", spacing >= 0.35f)
        }

        // Invalid or degenerate ranges return empty
        assertTrue(PreviewZoom.buildDialTicks(1f, 1f).isEmpty())
        assertTrue(PreviewZoom.buildDialTicks(0f, 10f).isEmpty())
    }

    @Test
    fun dragMovesExactlyOneTickPerTickSpacingDpAndIsReversibleAndClamped() {
        val step = PreviewZoom.TICK_SPACING_DP

        // 0.6 -> 0.7 -> 1.0
        assertEquals(0.7f, PreviewZoom.drag(0.6f, step, 0.6f, 10f), 1e-4f)
        assertEquals(1.0f, PreviewZoom.drag(0.6f, 4f * step, 0.6f, 10f), 1e-4f)

        // 1.0 -> 1.1 and 1.0 -> 2.0 (10 ticks)
        assertEquals(1.1f, PreviewZoom.drag(1.0f, step, 0.6f, 10f), 1e-4f)
        val at2x = PreviewZoom.drag(1.0f, 10f * step, 0.6f, 10f)
        assertEquals(2.0f, at2x, 1e-4f)
        assertEquals(1.0f, PreviewZoom.drag(at2x, -10f * step, 0.6f, 10f), 1e-4f)

        // 2.0 -> 2.2 (1 tick in [2, 3]) and 2.0 -> 3.0 (5 ticks)
        assertEquals(2.2f, PreviewZoom.drag(2.0f, step, 0.6f, 10f), 1e-4f)
        assertEquals(3.0f, PreviewZoom.drag(2.0f, 5f * step, 0.6f, 10f), 1e-4f)

        // 3.0 -> 3.5 (1 tick in [3, 6]) and 3.0 -> 6.0 (6 ticks)
        assertEquals(3.5f, PreviewZoom.drag(3.0f, step, 0.6f, 10f), 1e-4f)
        assertEquals(6.0f, PreviewZoom.drag(3.0f, 6f * step, 0.6f, 10f), 1e-4f)

        // 6.0 -> 6.5 (1 tick in [6, 10]) and 6.0 -> 10.0 (8 ticks)
        assertEquals(6.5f, PreviewZoom.drag(6.0f, step, 0.6f, 10f), 1e-4f)
        assertEquals(10.0f, PreviewZoom.drag(6.0f, 8f * step, 0.6f, 10f), 1e-4f)

        // Clamping at boundaries
        assertEquals(0.6f, PreviewZoom.drag(1.0f, -500f, 0.6f, 10f), 1e-4f)
        assertEquals(10.0f, PreviewZoom.drag(3.0f, 500f, 0.6f, 10f), 1e-4f)
    }

    @Test
    fun interpolateZoomUsesPerceptualLogScaleWithExactEndpointsAndMonotonicity() {
        // Exact endpoints (including out-of-range fractions)
        assertEquals(0.6f, PreviewZoom.interpolateZoom(0.6f, 6f, 0f), 0f)
        assertEquals(0.6f, PreviewZoom.interpolateZoom(0.6f, 6f, -0.25f), 0f)
        assertEquals(6f, PreviewZoom.interpolateZoom(0.6f, 6f, 1f), 0f)
        assertEquals(6f, PreviewZoom.interpolateZoom(0.6f, 6f, 1.5f), 0f)

        // Geometric midpoint: 1x -> 4x at 0.5 == 2x, and 4x -> 1x at 0.5 == 2x
        assertEquals(2f, PreviewZoom.interpolateZoom(1f, 4f, 0.5f), 1e-5f)
        assertEquals(2f, PreviewZoom.interpolateZoom(4f, 1f, 0.5f), 1e-5f)
        // Equal ratios remain exact
        assertEquals(3f, PreviewZoom.interpolateZoom(3f, 3f, 0.5f), 0f)

        // Strictly monotonic zoom-in (0.6x -> 6x) and zoom-out (6x -> 0.6x)
        var prevIn = PreviewZoom.interpolateZoom(0.6f, 6f, 0f)
        var prevOut = PreviewZoom.interpolateZoom(6f, 0.6f, 0f)
        for (step in 1..20) {
            val f = step / 20f
            val curIn = PreviewZoom.interpolateZoom(0.6f, 6f, f)
            val curOut = PreviewZoom.interpolateZoom(6f, 0.6f, f)
            assertTrue("Expected zoom-in to increase at f=$f ($prevIn -> $curIn)", curIn > prevIn)
            assertTrue("Expected zoom-out to decrease at f=$f ($prevOut -> $curOut)", curOut < prevOut)
            prevIn = curIn
            prevOut = curOut
        }
        assertEquals(6f, prevIn, 0f)
        assertEquals(0.6f, prevOut, 0f)

        // Logarithmic midpoint of 0.6 -> 6 is sqrt(3.6) ~= 1.8973666 (not linear 3.3)
        assertEquals(1.8973666f, PreviewZoom.interpolateZoom(0.6f, 6f, 0.5f), 1e-4f)
    }

    @Test
    fun transitionDurationMsIsZeroForSameOrInvalidAndScalesClampedWithin180To340() {
        // Zero duration when unchanged (within 0.005) or non-positive inputs
        assertEquals(0L, PreviewZoom.transitionDurationMs(1f, 1f))
        assertEquals(0L, PreviewZoom.transitionDurationMs(1f, 1.004f))
        assertEquals(0L, PreviewZoom.transitionDurationMs(0f, 3f))
        assertEquals(0L, PreviewZoom.transitionDurationMs(1f, -1f))

        // Shorter for small hops (0.6 -> 1), longer for medium (1 -> 3), longest/clamped for wide (0.6 -> 6)
        val dSmall = PreviewZoom.transitionDurationMs(0.6f, 1f)
        val dMedium = PreviewZoom.transitionDurationMs(1f, 3f)
        val dWide = PreviewZoom.transitionDurationMs(0.6f, 6f)
        val dTiny = PreviewZoom.transitionDurationMs(1f, 1.01f)
        val dHuge = PreviewZoom.transitionDurationMs(0.5f, 10f)

        assertTrue("dSmall=$dSmall should be in [180, 340]", dSmall in 180L..340L)
        assertTrue("dMedium=$dMedium should be in [180, 340]", dMedium in 180L..340L)
        assertTrue("dWide=$dWide should be in [180, 340]", dWide in 180L..340L)
        assertTrue("dSmall ($dSmall) < dMedium ($dMedium)", dSmall < dMedium)
        assertTrue("dMedium ($dMedium) < dWide ($dWide)", dMedium < dWide)

        // Direction symmetry
        assertEquals(dSmall, PreviewZoom.transitionDurationMs(1f, 0.6f))
        assertEquals(dWide, PreviewZoom.transitionDurationMs(6f, 0.6f))

        // Clamped bounds
        assertTrue("dTiny=$dTiny >= 180", dTiny >= 180L)
        assertEquals(340L, dHuge)
    }

    @Test
    fun resolveButtonDisplayLocksTargetLabelDuringClickAnimationAndShowsLiveZoomOtherwise() {
        val stops = listOf(0.6f, 1f, 3f, 6f)

        // During click-to-zoom animation (1x -> 6x) at intermediate ratio 2.4f:
        // target 6x is immediately selected with static "6×", others show static labels (zero "2.4×" ticking).
        val animatingStates = NativePreviewZoom.resolveButtonDisplay(
            stops = stops,
            ratio = 2.4f,
            animatingTargetStop = 6f
        )
        assertEquals(
            listOf(
                NativePreviewZoom.ZoomStopButtonState(0.6f, selected = false, label = "0.6"),
                NativePreviewZoom.ZoomStopButtonState(1f, selected = false, label = "1"),
                NativePreviewZoom.ZoomStopButtonState(3f, selected = false, label = "3"),
                NativePreviewZoom.ZoomStopButtonState(6f, selected = true, label = "6×")
            ),
            animatingStates
        )

        // Click-to-zoom back to already-active bucket (1.5x -> 1x) at intermediate ratio 1.3f:
        // shows static "1×" without ticking "1.3×".
        val animatingToSameBucket = NativePreviewZoom.resolveButtonDisplay(
            stops = stops,
            ratio = 1.3f,
            animatingTargetStop = 1f
        )
        assertEquals(
            listOf(
                NativePreviewZoom.ZoomStopButtonState(0.6f, selected = false, label = "0.6"),
                NativePreviewZoom.ZoomStopButtonState(1f, selected = true, label = "1×"),
                NativePreviewZoom.ZoomStopButtonState(3f, selected = false, label = "3"),
                NativePreviewZoom.ZoomStopButtonState(6f, selected = false, label = "6")
            ),
            animatingToSameBucket
        )

        // Outside button-click animation (e.g., pinch or dial drag) at ratio 2.4f:
        // active stop 1x is selected and displays live zoom "2.4×".
        val liveStates = NativePreviewZoom.resolveButtonDisplay(
            stops = stops,
            ratio = 2.4f,
            animatingTargetStop = null
        )
        assertEquals(
            listOf(
                NativePreviewZoom.ZoomStopButtonState(0.6f, selected = false, label = "0.6"),
                NativePreviewZoom.ZoomStopButtonState(1f, selected = true, label = "2.4×"),
                NativePreviewZoom.ZoomStopButtonState(3f, selected = false, label = "3"),
                NativePreviewZoom.ZoomStopButtonState(6f, selected = false, label = "6")
            ),
            liveStates
        )
    }
}
