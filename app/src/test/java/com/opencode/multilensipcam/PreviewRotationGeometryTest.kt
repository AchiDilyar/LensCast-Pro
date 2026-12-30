package com.opencode.multilensipcam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class PreviewRotationGeometryTest {

    companion object {
        private const val SURFACE_ROTATION_0 = 0
        private const val SURFACE_ROTATION_90 = 1
        private const val SURFACE_ROTATION_180 = 2
        private const val SURFACE_ROTATION_270 = 3
        private const val CONFIG_PORTRAIT = 1
        private const val CONFIG_LANDSCAPE = 2

        private const val PORTRAIT_W = 1080
        private const val PORTRAIT_H = 1920
        private const val LANDSCAPE_W = 1920
        private const val LANDSCAPE_H = 1080
        private const val BUFFER_W = 1920
        private const val BUFFER_H = 1080
        private const val EPS = 1e-5f
    }

    @Test
    fun rejectsLandscapeRotationOnPortraitViewAndPortraitRotationOnLandscapeView() {
        // Exact bug reproduction: rotating 0° -> 90° while AutoFitTextureView is still 1080x1920.
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 90
            )
        )
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 270
            )
        )
        // Even if ratioWidth/ratioHeight wasn't updated yet (configurePreview called before setAspectRatio).
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 90
            )
        )
        // Reverse: 0° / 180° must never be applied to a landscape view.
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 0
            )
        )
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 180
            )
        )
        // Half-updated state: ratio updated to landscape while displayRotation is still 0°.
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 0
            )
        )
    }

    @Test
    fun verifiesAspectPreservationAndExactUvGeometryForAllFourRotations() {
        // 0° Portrait (1080x1920)
        val rot0 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 0
            )
        )
        assertEquals(0, rot0.transformRotationDegrees)
        assertEquals(1f, rot0.scaleX, EPS)
        assertEquals(1f, rot0.scaleY, EPS)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), rot0.uv, EPS)
        assertUnsquashedUvGeometry(rot0, naturalTextureW = 9f, naturalTextureH = 16f)

        // 90° Landscape CCW (1920x1080)
        val rot90 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 90
            )
        )
        assertEquals(-90, rot90.transformRotationDegrees)
        assertEquals(16f / 9f, rot90.scaleX, EPS)
        assertEquals(9f / 16f, rot90.scaleY, EPS)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f), rot90.uv, EPS)
        assertUnsquashedUvGeometry(rot90, naturalTextureW = 9f, naturalTextureH = 16f)

        // 180° Portrait Upside-Down (1080x1920)
        val rot180 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 180
            )
        )
        assertEquals(-180, rot180.transformRotationDegrees)
        assertEquals(1f, rot180.scaleX, EPS)
        assertEquals(1f, rot180.scaleY, EPS)
        assertArrayEquals(floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f), rot180.uv, EPS)
        assertUnsquashedUvGeometry(rot180, naturalTextureW = 9f, naturalTextureH = 16f)

        // 270° Landscape CW (1920x1080)
        val rot270 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 270
            )
        )
        assertEquals(-270, rot270.transformRotationDegrees)
        assertEquals(16f / 9f, rot270.scaleX, EPS)
        assertEquals(9f / 16f, rot270.scaleY, EPS)
        assertArrayEquals(floatArrayOf(1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f), rot270.uv, EPS)
        assertUnsquashedUvGeometry(rot270, naturalTextureW = 9f, naturalTextureH = 16f)
    }

    @Test
    fun preservesValidViewportDuringPreResizeAndSwitchesAtomicallyForZeroToNinetyAndBack() {
        val vp0 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 0
            )
        ).toViewport()
        var state = PreviewViewportState().withPublished(vp0)

        // Step 1: 0° -> 90° requested while View is still portrait (1080x1920).
        val premature90 = PreviewRotationGeometry.computeTransformIfCompatible(
            PORTRAIT_W, PORTRAIT_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 90
        )
        assertNull(premature90)
        // Existing portrait viewport remains active (no black frame, no squashed frame).
        val preResizeFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H)
        )
        assertFalse(preResizeFrame.usedFallback)
        assertEquals(0, preResizeFrame.viewport.displayRotationDegrees)
        assertEquals(PORTRAIT_W, preResizeFrame.viewport.width)
        assertEquals(PORTRAIT_H, preResizeFrame.viewport.height)

        // Step 2: onSizeChanged(1920, 1080) publishes vp90 before setDefaultBufferSize finishes.
        val vp90 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                LANDSCAPE_W, LANDSCAPE_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 90
            )
        ).toViewport()
        state = state.withPublished(vp90)

        // If GL thread wakes up while EGL surface is STILL 1080x1920, it seamlessly uses fallback vp0.
        val laggingEglFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H, allowFallback = true)
        )
        assertTrue(laggingEglFrame.usedFallback)
        assertEquals(0, laggingEglFrame.viewport.displayRotationDegrees)
        assertEquals(PORTRAIT_W, laggingEglFrame.viewport.width)
        assertEquals(PORTRAIT_H, laggingEglFrame.viewport.height)

        // As soon as EGL surface resizes to 1920x1080, active vp90 is immediately used.
        val resizedEglFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H, allowFallback = true)
        )
        assertFalse(resizedEglFrame.usedFallback)
        assertEquals(90, resizedEglFrame.viewport.displayRotationDegrees)
        assertEquals(LANDSCAPE_W, resizedEglFrame.viewport.width)
        assertEquals(LANDSCAPE_H, resizedEglFrame.viewport.height)

        // Step 3: 90° -> 0° back to portrait.
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                LANDSCAPE_W, LANDSCAPE_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 0
            )
        )
        val stillLandscapeFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H)
        )
        assertEquals(90, stillLandscapeFrame.viewport.displayRotationDegrees)

        state = state.withPublished(vp0)
        val laggingBackFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H, allowFallback = true)
        )
        assertTrue(laggingBackFrame.usedFallback)
        assertEquals(90, laggingBackFrame.viewport.displayRotationDegrees)

        val settledPortraitFrame = requireNotNull(
            PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H, allowFallback = true)
        )
        assertFalse(settledPortraitFrame.usedFallback)
        assertEquals(0, settledPortraitFrame.viewport.displayRotationDegrees)
    }

    @Test
    fun handlesAllRemainingRotationTransitionsCleanly() {
        val vp0 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 0
            )
        ).toViewport()
        val vp180 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 180
            )
        ).toViewport()
        val vp90 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                LANDSCAPE_W, LANDSCAPE_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 90
            )
        ).toViewport()
        val vp270 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                LANDSCAPE_W, LANDSCAPE_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 270
            )
        ).toViewport()

        // 0° -> 180° (portrait aspect unchanged -> immediate switch, no fallback needed)
        var state = PreviewViewportState().withPublished(vp0)
        state = state.withPublished(vp180)
        assertNull(state.fallback)
        val res180 = requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H))
        assertFalse(res180.usedFallback)
        assertEquals(180, res180.viewport.displayRotationDegrees)

        // 0° -> 270° (portrait -> landscape CW)
        state = PreviewViewportState().withPublished(vp0)
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 270
            )
        )
        state = state.withPublished(vp270)
        assertEquals(
            0,
            requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H)).viewport.displayRotationDegrees
        )
        assertEquals(
            270,
            requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H)).viewport.displayRotationDegrees
        )

        // 270° -> 0° (landscape CW -> portrait)
        state = state.withPublished(vp0)
        assertEquals(
            270,
            requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H)).viewport.displayRotationDegrees
        )
        assertEquals(
            0,
            requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H)).viewport.displayRotationDegrees
        )

        // 90° -> 270° (landscape flip -> immediate switch, no fallback needed)
        state = PreviewViewportState().withPublished(vp90)
        state = state.withPublished(vp270)
        assertNull(state.fallback)
        val res270 = requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, LANDSCAPE_W, LANDSCAPE_H))
        assertFalse(res270.usedFallback)
        assertEquals(270, res270.viewport.displayRotationDegrees)
    }

    @Test
    fun neverReusesStaleOppositeFallbackAfterSettling() {
        val vp270 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                LANDSCAPE_W, LANDSCAPE_H, LANDSCAPE_W, LANDSCAPE_H, BUFFER_W, BUFFER_H, 270
            )
        ).toViewport()
        val vp0 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 0
            )
        ).toViewport()

        // Rotate 270° -> 0°, and settle on 0°.
        val state = PreviewViewportState().withPublished(vp270).withPublished(vp0)
        val settled = requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, PORTRAIT_W, PORTRAIT_H))
        assertFalse(settled.usedFallback)

        // If EGL surface later resizes to landscape BEFORE configurePresentation(90) runs,
        // allowFallback is false because state.active === settledActive: must return null
        // rather than drawing squashed vp0 OR upside-down stale vp270.
        assertNull(
            PreviewRotationGeometry.resolveViewportForSurface(
                state = state,
                surfaceWidth = LANDSCAPE_W,
                surfaceHeight = LANDSCAPE_H,
                allowFallback = false
            )
        )
    }

    @Test
    fun adaptsSameOrientationViewportDimensionsToActualEglSurface() {
        val vp0 = requireNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                PORTRAIT_W, PORTRAIT_H, PORTRAIT_W, PORTRAIT_H, BUFFER_W, BUFFER_H, 0
            )
        ).toViewport()
        val state = PreviewViewportState().withPublished(vp0)

        // Slight height change (e.g. inset change) within same portrait orientation
        val res = requireNotNull(PreviewRotationGeometry.resolveViewportForSurface(state, 1080, 1916))
        assertFalse(res.usedFallback)
        assertEquals(1080, res.viewport.width)
        assertEquals(1916, res.viewport.height)
        assertArrayEquals(vp0.uv, res.viewport.uv, EPS)
    }

    @Test
    fun glassPanesRejectedWhenSurfaceOrientationOrSizeMismatches() {
        // Exact match -> accepted
        assertTrue(PreviewRotationGeometry.arePanesCompatibleWithSurface(1080, 1920, 1080, 1920))
        assertTrue(PreviewRotationGeometry.arePanesCompatibleWithSurface(1920, 1080, 1920, 1080))
        // 1-2px rounding tolerance -> accepted
        assertTrue(PreviewRotationGeometry.arePanesCompatibleWithSurface(1080, 1920, 1080, 1919))
        // Orientation mismatch (portrait panes on landscape surface or vice versa) -> rejected
        assertFalse(PreviewRotationGeometry.arePanesCompatibleWithSurface(1080, 1920, 1920, 1080))
        assertFalse(PreviewRotationGeometry.arePanesCompatibleWithSurface(1920, 1080, 1080, 1920))
        // Large size mismatch in same orientation -> rejected
        assertFalse(PreviewRotationGeometry.arePanesCompatibleWithSurface(800, 1422, 1080, 1920))
        // Uninitialized dimensions -> rejected
        assertFalse(PreviewRotationGeometry.arePanesCompatibleWithSurface(0, 0, 1080, 1920))
    }

    @Test
    fun displayRotationDeferLogicPreventsPrematureNinetyDegreeFlipWhileAllowing180DegreeFlips() {
        // Premature onDisplayChanged for 0° -> 90° while config & root are still portrait -> DEFER.
        assertTrue(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_90,
                appliedLayoutRotation = SURFACE_ROTATION_0,
                configOrientation = CONFIG_PORTRAIT,
                rootWidth = 1080,
                rootHeight = 2400,
                inMultiWindowMode = false
            )
        )
        // Premature onDisplayChanged for 90° -> 0° while config & root are still landscape -> DEFER.
        assertTrue(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_0,
                appliedLayoutRotation = SURFACE_ROTATION_90,
                configOrientation = CONFIG_LANDSCAPE,
                rootWidth = 2400,
                rootHeight = 1080,
                inMultiWindowMode = false
            )
        )
        // Once config updates to landscape -> DO NOT defer.
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_90,
                appliedLayoutRotation = SURFACE_ROTATION_0,
                configOrientation = CONFIG_LANDSCAPE,
                rootWidth = 1080,
                rootHeight = 2400,
                inMultiWindowMode = false
            )
        )
        // Once root view has already resized to landscape -> DO NOT defer.
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_90,
                appliedLayoutRotation = SURFACE_ROTATION_0,
                configOrientation = CONFIG_PORTRAIT,
                rootWidth = 2400,
                rootHeight = 1080,
                inMultiWindowMode = false
            )
        )
        // 90° -> 270° (180° flip) -> config is already landscape -> DO NOT defer!
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_270,
                appliedLayoutRotation = SURFACE_ROTATION_90,
                configOrientation = CONFIG_LANDSCAPE,
                rootWidth = 2400,
                rootHeight = 1080,
                inMultiWindowMode = false
            )
        )
        // 0° -> 180° (180° flip) -> config is already portrait -> DO NOT defer!
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_180,
                appliedLayoutRotation = SURFACE_ROTATION_0,
                configOrientation = CONFIG_PORTRAIT,
                rootWidth = 1080,
                rootHeight = 2400,
                inMultiWindowMode = false
            )
        )
        // Initial startup (appliedLayoutRotation == -1) -> NEVER defer.
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_90,
                appliedLayoutRotation = -1,
                configOrientation = CONFIG_PORTRAIT,
                rootWidth = 1080,
                rootHeight = 2400,
                inMultiWindowMode = false
            )
        )
        // Multi-window mode -> NEVER defer.
        assertFalse(
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = SURFACE_ROTATION_90,
                appliedLayoutRotation = SURFACE_ROTATION_0,
                configOrientation = CONFIG_PORTRAIT,
                rootWidth = 1080,
                rootHeight = 2400,
                inMultiWindowMode = true
            )
        )
    }

    @Test
    fun supportsSquareBuffersAndLandscapeNativeSensors() {
        // 1:1 square buffer works in all 4 rotations.
        for (deg in listOf(0, 90, 180, 270)) {
            val spec = PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = 1080,
                viewHeight = 1080,
                ratioWidth = 1080,
                ratioHeight = 1080,
                bufferWidth = 1080,
                bufferHeight = 1080,
                displayRotationDegrees = deg
            )
            assertNotNull("Expected square buffer to be valid at $deg°", spec)
        }

        // Landscape-native sensor (sensorIsPortrait = false): 0° expects landscape, 90° expects portrait.
        assertNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = LANDSCAPE_W,
                viewHeight = LANDSCAPE_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 0,
                sensorIsPortrait = false
            )
        )
        assertNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = LANDSCAPE_W,
                ratioHeight = LANDSCAPE_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 0,
                sensorIsPortrait = false
            )
        )
        assertNotNull(
            PreviewRotationGeometry.computeTransformIfCompatible(
                viewWidth = PORTRAIT_W,
                viewHeight = PORTRAIT_H,
                ratioWidth = PORTRAIT_W,
                ratioHeight = PORTRAIT_H,
                bufferWidth = BUFFER_W,
                bufferHeight = BUFFER_H,
                displayRotationDegrees = 90,
                sensorIsPortrait = false
            )
        )
    }

    @Test
    fun compensatingTransformMapsAllFourPhysicalCornersExactlyForAllEightNinetyDegreeTransitions() {
        // Physical phone corners encoded as (shortEdge, longEdge):
        //   Earpiece-Left = "EL", Earpiece-Right = "ER", UsbC-Left = "UL", UsbC-Right = "UR".
        // For each display rotation, the 4 screen corners (TL, TR, BL, BR) sit on these physical corners:
        val physicalCornersByRotation = mapOf(
            0 to listOf("EL", "ER", "UL", "UR"),     // TOP=Earpiece, BOTTOM=USB-C, LEFT=L, RIGHT=R
            90 to listOf("ER", "UR", "EL", "UL"),    // LEFT=Earpiece, RIGHT=USB-C, TOP=R, BOTTOM=L
            180 to listOf("UR", "UL", "ER", "EL"),   // TOP=USB-C, BOTTOM=Earpiece, LEFT=R, RIGHT=L
            270 to listOf("UL", "EL", "UR", "ER")    // LEFT=USB-C, RIGHT=Earpiece, TOP=L, BOTTOM=R
        )

        data class TransitionCase(
            val fromDeg: Int,
            val toDeg: Int,
            val newW: Int,
            val newH: Int,
            val expectedRotation: Int
        )

        val cases = listOf(
            TransitionCase(0, 90, LANDSCAPE_W, LANDSCAPE_H, -90),
            TransitionCase(90, 0, PORTRAIT_W, PORTRAIT_H, 90),
            TransitionCase(0, 270, LANDSCAPE_W, LANDSCAPE_H, 90),
            TransitionCase(270, 0, PORTRAIT_W, PORTRAIT_H, -90),
            TransitionCase(90, 180, PORTRAIT_W, PORTRAIT_H, -90),
            TransitionCase(180, 90, LANDSCAPE_W, LANDSCAPE_H, 90),
            TransitionCase(270, 180, PORTRAIT_W, PORTRAIT_H, 90),
            TransitionCase(180, 270, LANDSCAPE_W, LANDSCAPE_H, -90),
            // Also verify non-16:9 (4:3 / 3:4) aspect ratios.
            TransitionCase(0, 90, 1440, 1080, -90),
            TransitionCase(90, 0, 1080, 1440, 90)
        )

        for (c in cases) {
            assertTrue(
                "Expected ${c.fromDeg}°->${c.toDeg}° to be a 90° transition",
                PreviewRotationGeometry.isNinetyDegreeTransition(c.fromDeg, c.toDeg)
            )
            val spec = requireNotNull(
                PreviewRotationGeometry.computeCompensatingTransform(
                    viewWidth = c.newW,
                    viewHeight = c.newH,
                    fromDisplayRotationDegrees = c.fromDeg,
                    toDisplayRotationDegrees = c.toDeg
                )
            )
            assertEquals("rotation for ${c.fromDeg}°->${c.toDeg}°", c.expectedRotation, spec.rotationDegrees)
            assertEquals("scaleX for ${c.fromDeg}°->${c.toDeg}°", c.newW.toFloat() / c.newH.toFloat(), spec.scaleX, EPS)
            assertEquals("scaleY for ${c.fromDeg}°->${c.toDeg}°", c.newH.toFloat() / c.newW.toFloat(), spec.scaleY, EPS)

            val w = c.newW.toFloat()
            val h = c.newH.toFloat()
            // Pre-transform view corners represent the frozen buffer's (TL, TR, BL, BR).
            val preCorners = listOf(0f to 0f, w to 0f, 0f to h, w to h)
            val fromPhysical = requireNotNull(physicalCornersByRotation[c.fromDeg])
            val toPhysical = requireNotNull(physicalCornersByRotation[c.toDeg])
            val toScreenByPhysical = mapOf(
                toPhysical[0] to (0f to 0f), // TL
                toPhysical[1] to (w to 0f),  // TR
                toPhysical[2] to (0f to h),  // BL
                toPhysical[3] to (w to h)    // BR
            )

            for (i in 0 until 4) {
                val (px, py) = preCorners[i]
                val (mx, my) = spec.mapPoint(px, py)
                val physicalLabel = fromPhysical[i]
                val (expectedX, expectedY) = requireNotNull(toScreenByPhysical[physicalLabel])
                assertEquals(
                    "Mapped X mismatch for ${c.fromDeg}°->${c.toDeg}° corner $i ($physicalLabel)",
                    expectedX,
                    mx,
                    1e-3f
                )
                assertEquals(
                    "Mapped Y mismatch for ${c.fromDeg}°->${c.toDeg}° corner $i ($physicalLabel)",
                    expectedY,
                    my,
                    1e-3f
                )
            }
        }
    }

    @Test
    fun ninetyDegreeTransitionPredicateRejects180DegreeFlipsAndSameOrientation() {
        assertFalse(PreviewRotationGeometry.isNinetyDegreeTransition(0, 0))
        assertFalse(PreviewRotationGeometry.isNinetyDegreeTransition(0, 180))
        assertFalse(PreviewRotationGeometry.isNinetyDegreeTransition(180, 0))
        assertFalse(PreviewRotationGeometry.isNinetyDegreeTransition(90, 270))
        assertFalse(PreviewRotationGeometry.isNinetyDegreeTransition(270, 90))
        assertNull(PreviewRotationGeometry.computeCompensatingTransform(0, 1080, 0, 90))
        assertNull(PreviewRotationGeometry.computeCompensatingTransform(1920, 0, 0, 90))
    }

    @Test
    fun rotationFreezeStateMachineCompletesHappyPathWithFallbackProtection() {
        val machine = PreviewRotationFreezeStateMachine(settleFrames = 2)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertFalse(machine.isRendererFrozen)

        // 1. onDisplayChanged detects 0° -> 90° while view is still portrait (1080x1920).
        val startStep = machine.beginFreeze(
            fromDisplayRotationDegrees = 0,
            toDisplayRotationDegrees = 90,
            currentViewWidth = PORTRAIT_W,
            currentViewHeight = PORTRAIT_H
        )
        assertEquals(RotationFreezePhase.FROZEN_AWAITING_RESIZE, machine.phase)
        assertTrue(machine.isRendererFrozen)
        assertEquals(true, startStep.setRendererFrozen)
        assertTrue(startStep.armFailsafeTimeout)
        assertNull(startStep.compensatingTransform)

        // Duplicate beginFreeze from onConfigurationChanged for same target is idempotent.
        val dupStep = machine.beginFreeze(0, 90, PORTRAIT_W, PORTRAIT_H)
        assertNull(dupStep.setRendererFrozen)
        assertEquals(RotationFreezePhase.FROZEN_AWAITING_RESIZE, machine.phase)

        // Pre-resize size change (still portrait) is ignored.
        val preResizeStep = machine.onViewSizeChanged(PORTRAIT_W, PORTRAIT_H - 4)
        assertNull(preResizeStep.compensatingTransform)
        assertEquals(RotationFreezePhase.FROZEN_AWAITING_RESIZE, machine.phase)

        // 2. onSizeChanged fires with new landscape size (1920x1080): applies compensating matrix & schedules frame 1.
        val resizeStep = machine.onViewSizeChanged(LANDSCAPE_W, LANDSCAPE_H)
        assertEquals(RotationFreezePhase.FROZEN_RESIZED_SETTLING, machine.phase)
        assertTrue(machine.isRendererFrozen)
        val comp = requireNotNull(resizeStep.compensatingTransform)
        assertEquals(-90, comp.rotationDegrees)
        assertEquals(16f / 9f, comp.scaleX, EPS)
        assertEquals(9f / 16f, comp.scaleY, EPS)
        assertTrue(resizeStep.scheduleSettleFrame)
        assertTrue(resizeStep.armFailsafeTimeout)

        // Minor inset resize while settling updates matrix without resetting frame count.
        val insetStep = machine.onViewSizeChanged(LANDSCAPE_W - 2, LANDSCAPE_H)
        assertNotNull(insetStep.compensatingTransform)
        assertFalse(insetStep.scheduleSettleFrame)
        assertEquals(2, machine.remainingSettleFrames)

        // 3. Choreographer frame 1 -> still frozen, schedules frame 2.
        val frame1 = machine.onSettleFrameTick()
        assertEquals(RotationFreezePhase.FROZEN_RESIZED_SETTLING, machine.phase)
        assertTrue(machine.isRendererFrozen)
        assertTrue(frame1.scheduleSettleFrame)
        assertNull(frame1.setRendererFrozen)

        // 4. Choreographer frame 2 -> unfreezes renderer while keeping compensating matrix until new buffer latches!
        val frame2 = machine.onSettleFrameTick()
        assertEquals(RotationFreezePhase.UNFREEZING_AWAITING_BUFFER, machine.phase)
        assertFalse(machine.isRendererFrozen)
        assertEquals(false, frame2.setRendererFrozen)
        assertEquals(PreviewOrientation.LANDSCAPE, frame2.unfreezeExpectedOrientation)
        assertFalse(frame2.resetTransformToIdentity)
        assertTrue(frame2.armFailsafeTimeout)

        // 5. If EGL flushes a fallback old-orientation buffer first, onSurfaceTextureUpdated(false) MUST keep compensating transform!
        val fallbackLatch = machine.onSurfaceTextureUpdated(rendererTargetSwapCompleted = false)
        assertEquals(RotationFreezePhase.UNFREEZING_AWAITING_BUFFER, machine.phase)
        assertFalse(fallbackLatch.resetTransformToIdentity)
        assertNotNull(machine.activeCompensatingTransform)

        // 6. Once target landscape buffer swaps & latches, onSurfaceTextureUpdated(true) resets transform synchronously!
        val targetLatch = machine.onSurfaceTextureUpdated(rendererTargetSwapCompleted = true)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertFalse(machine.isActive)
        assertTrue(targetLatch.resetTransformToIdentity)
        assertTrue(targetLatch.cancelPendingCallbacks)
        assertNull(machine.activeCompensatingTransform)
    }

    @Test
    fun rotationFreezeStateMachineResetsViaFallbackFrameAfterFirstUnfrozenSwap() {
        val machine = PreviewRotationFreezeStateMachine(settleFrames = 1)
        machine.beginFreeze(90, 0, LANDSCAPE_W, LANDSCAPE_H)
        machine.onViewSizeChanged(PORTRAIT_W, PORTRAIT_H)
        val unfreeze = machine.onSettleFrameTick()
        assertEquals(false, unfreeze.setRendererFrozen)
        assertEquals(PreviewOrientation.PORTRAIT, unfreeze.unfreezeExpectedOrientation)

        // Simulate onFirstUnfrozenSwap arriving when onSurfaceTextureUpdated didn't reset yet.
        val swapStep = machine.onFirstUnfrozenSwap()
        assertTrue(swapStep.scheduleFallbackResetFrame)
        assertEquals(RotationFreezePhase.UNFREEZING_AWAITING_BUFFER, machine.phase)

        val fallbackTick = machine.onFallbackResetFrameTick()
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertTrue(fallbackTick.resetTransformToIdentity)
        assertTrue(fallbackTick.cancelPendingCallbacks)
    }

    @Test
    fun rotationFreezeStateMachineFailsafeTimeoutAlwaysRecoversFromEveryPhase() {
        // Phase 1: FROZEN_AWAITING_RESIZE
        run {
            val machine = PreviewRotationFreezeStateMachine()
            machine.beginFreeze(0, 90, PORTRAIT_W, PORTRAIT_H)
            assertEquals(RotationFreezePhase.FROZEN_AWAITING_RESIZE, machine.phase)
            val timeout = machine.onFailsafeTimeout()
            assertEquals(RotationFreezePhase.IDLE, machine.phase)
            assertFalse(machine.isRendererFrozen)
            assertEquals(false, timeout.setRendererFrozen)
            assertTrue(timeout.resetTransformToIdentity)
            assertTrue(timeout.cancelPendingCallbacks)
        }

        // Phase 2: FROZEN_RESIZED_SETTLING
        run {
            val machine = PreviewRotationFreezeStateMachine()
            machine.beginFreeze(0, 270, PORTRAIT_W, PORTRAIT_H)
            machine.onViewSizeChanged(LANDSCAPE_W, LANDSCAPE_H)
            assertEquals(RotationFreezePhase.FROZEN_RESIZED_SETTLING, machine.phase)
            val timeout = machine.onFailsafeTimeout()
            assertEquals(RotationFreezePhase.IDLE, machine.phase)
            assertFalse(machine.isRendererFrozen)
            assertEquals(false, timeout.setRendererFrozen)
            assertTrue(timeout.resetTransformToIdentity)
            assertTrue(timeout.cancelPendingCallbacks)
        }

        // Phase 3: UNFREEZING_AWAITING_BUFFER
        run {
            val machine = PreviewRotationFreezeStateMachine(settleFrames = 1)
            machine.beginFreeze(270, 0, LANDSCAPE_W, LANDSCAPE_H)
            machine.onViewSizeChanged(PORTRAIT_W, PORTRAIT_H)
            machine.onSettleFrameTick()
            assertEquals(RotationFreezePhase.UNFREEZING_AWAITING_BUFFER, machine.phase)
            val timeout = machine.onFailsafeTimeout()
            assertEquals(RotationFreezePhase.IDLE, machine.phase)
            assertEquals(false, timeout.setRendererFrozen)
            assertTrue(timeout.resetTransformToIdentity)
            assertTrue(timeout.cancelPendingCallbacks)
        }
    }

    @Test
    fun rotationFreezeStateMachineHandlesCancellationRapidSpinsAndNonNinetyTransitions() {
        // 180° flip and square view must never freeze.
        val machine = PreviewRotationFreezeStateMachine()
        assertFalse(machine.beginFreeze(0, 180, PORTRAIT_W, PORTRAIT_H).setRendererFrozen == true)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertFalse(machine.beginFreeze(0, 90, 1080, 1080).setRendererFrozen == true)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)

        // Cancelled rotation before resize: 0° -> 90° deferred, then tilted back to 0°.
        machine.beginFreeze(0, 90, PORTRAIT_W, PORTRAIT_H)
        assertEquals(RotationFreezePhase.FROZEN_AWAITING_RESIZE, machine.phase)
        val cancel = machine.cancelIfTargetDiffers(0)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertEquals(false, cancel.setRendererFrozen)
        assertTrue(cancel.resetTransformToIdentity)
        assertTrue(cancel.cancelPendingCallbacks)

        // Rapid spin 0° -> 90° (resized) -> 270° while still frozen on 0° buffer:
        // must keep frozenFromDegrees = 0 and recompute compensating transform for 0° -> 270° (+90°).
        machine.beginFreeze(0, 90, PORTRAIT_W, PORTRAIT_H)
        machine.onViewSizeChanged(LANDSCAPE_W, LANDSCAPE_H)
        val spin270 = machine.beginFreeze(90, 270, LANDSCAPE_W, LANDSCAPE_H)
        assertEquals(RotationFreezePhase.FROZEN_RESIZED_SETTLING, machine.phase)
        assertEquals(0, machine.frozenFromDegrees)
        assertEquals(270, machine.frozenToDegrees)
        assertEquals(90, requireNotNull(spin270.compensatingTransform).rotationDegrees)

        // Rapid spin continuing to 180° (same portrait orientation as frozen 0° buffer) cancels freeze cleanly.
        val spin180 = machine.beginFreeze(270, 180, LANDSCAPE_W, LANDSCAPE_H)
        assertEquals(RotationFreezePhase.IDLE, machine.phase)
        assertEquals(false, spin180.setRendererFrozen)
        assertTrue(spin180.resetTransformToIdentity)
    }

    /**
     * Verifies that the UV quad:
     * 1. Covers the full unit texture square [0, 1] x [0, 1] with positive orientation (no mirroring, no crop).
     * 2. Preserves exact 1:1 physical aspect ratio (pixels per texture unit on X == pixels per texture unit on Y).
     */
    private fun assertUnsquashedUvGeometry(
        spec: PreviewTransformSpec,
        naturalTextureW: Float,
        naturalTextureH: Float
    ) {
        val uv = spec.uv
        val blU = uv[0]; val blV = uv[1]
        val brU = uv[2]; val brV = uv[3]
        val tlU = uv[4]; val tlV = uv[5]
        val trU = uv[6]; val trV = uv[7]

        // Parallelogram consistency: TR == BR + (TL - BL)
        assertEquals(brU + (tlU - blU), trU, EPS)
        assertEquals(brV + (tlV - blV), trV, EPS)

        // Signed area in UV space must be +1.0 (unmirrored, uncropped unit square).
        val duX = brU - blU
        val dvX = brV - blV
        val duY = tlU - blU
        val dvY = tlV - blV
        val det = duX * dvY - dvX * duY
        assertEquals(1f, det, EPS)

        // Physical texture spans along screen X and screen Y axes.
        val texSpanAlongScreenX = hypot(duX * naturalTextureW, dvX * naturalTextureH)
        val texSpanAlongScreenY = hypot(duY * naturalTextureW, dvY * naturalTextureH)
        val pxPerTexUnitX = spec.viewWidth / texSpanAlongScreenX
        val pxPerTexUnitY = spec.viewHeight / texSpanAlongScreenY
        assertTrue(
            "Expected non-squashed aspect ratio (pxPerUnitX=$pxPerTexUnitX vs pxPerUnitY=$pxPerTexUnitY)",
            abs(pxPerTexUnitX / pxPerTexUnitY - 1f) < 1e-4f
        )
    }
}
