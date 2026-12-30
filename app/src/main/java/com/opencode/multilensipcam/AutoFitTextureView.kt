package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Choreographer
import android.view.TextureView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal enum class PreviewOrientation {
    PORTRAIT,
    LANDSCAPE,
    SQUARE
}

internal data class PreviewTransformSpec(
    val viewWidth: Int,
    val viewHeight: Int,
    val displayRotationDegrees: Int,
    val transformRotationDegrees: Int,
    val scaleX: Float,
    val scaleY: Float,
    val uv: FloatArray
) {
    fun toViewport(): PreviewViewport = PreviewViewport(viewWidth, viewHeight, uv, displayRotationDegrees)
}

internal data class ViewportResolution(
    val viewport: PreviewViewport,
    val usedFallback: Boolean
)

internal data class CompensatingTransformSpec(
    val viewWidth: Int,
    val viewHeight: Int,
    val fromDisplayRotationDegrees: Int,
    val toDisplayRotationDegrees: Int,
    val rotationDegrees: Int,
    val scaleX: Float,
    val scaleY: Float
) {
    val isIdentity: Boolean
        get() = PreviewRotationGeometry.normalizeRotationDegrees(rotationDegrees) == 0 &&
            scaleX == 1f &&
            scaleY == 1f

    /**
     * Exact analytical evaluation of Android's:
     *   postTranslate(-cx, -cy) -> postRotate(rotationDegrees) -> postScale(scaleX, scaleY) -> postTranslate(cx, cy)
     * mapping a pre-transform view coordinate `(x, y)` in `[0, viewWidth] x [0, viewHeight]`
     * to post-transform screen coordinates.
     */
    fun mapPoint(x: Float, y: Float): Pair<Float, Float> {
        val cx = viewWidth / 2f
        val cy = viewHeight / 2f
        val dx = x - cx
        val dy = y - cy
        val norm = PreviewRotationGeometry.normalizeRotationDegrees(rotationDegrees)
        val rx: Float
        val ry: Float
        when (norm) {
            0 -> {
                rx = dx
                ry = dy
            }
            90 -> {
                rx = -dy
                ry = dx
            }
            180 -> {
                rx = -dx
                ry = -dy
            }
            270 -> {
                rx = dy
                ry = -dx
            }
            else -> {
                val rad = rotationDegrees * (PI / 180.0)
                val c = cos(rad).toFloat()
                val s = sin(rad).toFloat()
                rx = dx * c - dy * s
                ry = dx * s + dy * c
            }
        }
        val sx = rx * scaleX + cx
        val sy = ry * scaleY + cy
        return Pair(
            if (sx == -0.0f) 0f else sx,
            if (sy == -0.0f) 0f else sy
        )
    }

    fun toAndroidMatrix(): Matrix {
        if (isIdentity) return Matrix()
        val cx = viewWidth / 2f
        val cy = viewHeight / 2f
        return Matrix().apply {
            postTranslate(-cx, -cy)
            if (rotationDegrees != 0) {
                postRotate(rotationDegrees.toFloat())
            }
            if (scaleX != 1f || scaleY != 1f) {
                postScale(scaleX, scaleY)
            }
            postTranslate(cx, cy)
        }
    }
}

internal enum class RotationFreezePhase {
    IDLE,
    FROZEN_AWAITING_RESIZE,
    FROZEN_RESIZED_SETTLING,
    UNFREEZING_AWAITING_BUFFER
}

internal data class RotationFreezeStep(
    val setRendererFrozen: Boolean? = null,
    val unfreezeExpectedOrientation: PreviewOrientation? = null,
    val compensatingTransform: CompensatingTransformSpec? = null,
    val resetTransformToIdentity: Boolean = false,
    val scheduleSettleFrame: Boolean = false,
    val scheduleFallbackResetFrame: Boolean = false,
    val armFailsafeTimeout: Boolean = false,
    val cancelPendingCallbacks: Boolean = false
)

/**
 * Pure state machine governing preview-only rotation freeze across 90° display transitions.
 * Freezes EGL swaps before resize, holds a compensating [TextureView] transform once resized
 * to the new orientation while the old buffer is still latched, waits [settleFrames] Choreographer
 * frames for WindowManager's transition frame to finish, then unfreezes and restores identity
 * synchronously when the first post-rotation buffer latches (with failsafe timeout protection).
 */
internal class PreviewRotationFreezeStateMachine(
    private val settleFrames: Int = DEFAULT_SETTLE_FRAMES
) {
    var phase: RotationFreezePhase = RotationFreezePhase.IDLE
        private set
    var frozenFromDegrees: Int = 0
        private set
    var frozenToDegrees: Int = 0
        private set
    var remainingSettleFrames: Int = 0
        private set
    var activeCompensatingTransform: CompensatingTransformSpec? = null
        private set
    var targetSwapReceived: Boolean = false
        private set

    val isRendererFrozen: Boolean
        get() = phase == RotationFreezePhase.FROZEN_AWAITING_RESIZE ||
            phase == RotationFreezePhase.FROZEN_RESIZED_SETTLING

    val isActive: Boolean
        get() = phase != RotationFreezePhase.IDLE

    fun beginFreeze(
        fromDisplayRotationDegrees: Int,
        toDisplayRotationDegrees: Int,
        currentViewWidth: Int = 0,
        currentViewHeight: Int = 0,
        sensorIsPortrait: Boolean = true
    ): RotationFreezeStep {
        val fromNorm = PreviewRotationGeometry.normalizeRotationDegrees(fromDisplayRotationDegrees)
        val toNorm = PreviewRotationGeometry.normalizeRotationDegrees(toDisplayRotationDegrees)

        if (phase == RotationFreezePhase.IDLE) {
            if (!PreviewRotationGeometry.isNinetyDegreeTransition(fromNorm, toNorm)) {
                return RotationFreezeStep()
            }
            if (currentViewWidth > 0 && currentViewWidth == currentViewHeight) {
                return RotationFreezeStep()
            }
            frozenFromDegrees = fromNorm
            frozenToDegrees = toNorm
            targetSwapReceived = false
            if (viewMatchesDisplayRotation(currentViewWidth, currentViewHeight, toNorm, sensorIsPortrait)) {
                val spec = PreviewRotationGeometry.computeCompensatingTransform(
                    viewWidth = currentViewWidth,
                    viewHeight = currentViewHeight,
                    fromDisplayRotationDegrees = frozenFromDegrees,
                    toDisplayRotationDegrees = frozenToDegrees
                )
                if (spec != null) {
                    phase = RotationFreezePhase.FROZEN_RESIZED_SETTLING
                    activeCompensatingTransform = spec
                    remainingSettleFrames = settleFrames.coerceAtLeast(1)
                    return RotationFreezeStep(
                        setRendererFrozen = true,
                        compensatingTransform = spec,
                        scheduleSettleFrame = true,
                        armFailsafeTimeout = true
                    )
                }
            }
            phase = RotationFreezePhase.FROZEN_AWAITING_RESIZE
            activeCompensatingTransform = null
            remainingSettleFrames = 0
            return RotationFreezeStep(
                setRendererFrozen = true,
                armFailsafeTimeout = true
            )
        }

        if (toNorm == frozenToDegrees) {
            return RotationFreezeStep()
        }

        if (!PreviewRotationGeometry.isNinetyDegreeTransition(frozenFromDegrees, toNorm)) {
            return completeToIdle(unfreezeRenderer = true)
        }

        frozenToDegrees = toNorm
        targetSwapReceived = false
        if (viewMatchesDisplayRotation(currentViewWidth, currentViewHeight, toNorm, sensorIsPortrait)) {
            val spec = PreviewRotationGeometry.computeCompensatingTransform(
                viewWidth = currentViewWidth,
                viewHeight = currentViewHeight,
                fromDisplayRotationDegrees = frozenFromDegrees,
                toDisplayRotationDegrees = frozenToDegrees
            )
            if (spec != null) {
                phase = RotationFreezePhase.FROZEN_RESIZED_SETTLING
                activeCompensatingTransform = spec
                remainingSettleFrames = settleFrames.coerceAtLeast(1)
                return RotationFreezeStep(
                    setRendererFrozen = true,
                    compensatingTransform = spec,
                    scheduleSettleFrame = true,
                    armFailsafeTimeout = true,
                    cancelPendingCallbacks = true
                )
            }
        }

        phase = RotationFreezePhase.FROZEN_AWAITING_RESIZE
        activeCompensatingTransform = null
        remainingSettleFrames = 0
        return RotationFreezeStep(
            setRendererFrozen = true,
            resetTransformToIdentity = true,
            armFailsafeTimeout = true,
            cancelPendingCallbacks = true
        )
    }

    fun onViewSizeChanged(
        viewWidth: Int,
        viewHeight: Int,
        sensorIsPortrait: Boolean = true
    ): RotationFreezeStep {
        if (phase == RotationFreezePhase.IDLE || viewWidth <= 0 || viewHeight <= 0) {
            return RotationFreezeStep()
        }
        if (!viewMatchesDisplayRotation(viewWidth, viewHeight, frozenToDegrees, sensorIsPortrait)) {
            return RotationFreezeStep()
        }
        val spec = PreviewRotationGeometry.computeCompensatingTransform(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            fromDisplayRotationDegrees = frozenFromDegrees,
            toDisplayRotationDegrees = frozenToDegrees
        ) ?: return RotationFreezeStep()

        return when (phase) {
            RotationFreezePhase.FROZEN_AWAITING_RESIZE -> {
                phase = RotationFreezePhase.FROZEN_RESIZED_SETTLING
                activeCompensatingTransform = spec
                remainingSettleFrames = settleFrames.coerceAtLeast(1)
                RotationFreezeStep(
                    compensatingTransform = spec,
                    scheduleSettleFrame = true,
                    armFailsafeTimeout = true
                )
            }
            RotationFreezePhase.FROZEN_RESIZED_SETTLING,
            RotationFreezePhase.UNFREEZING_AWAITING_BUFFER -> {
                activeCompensatingTransform = spec
                RotationFreezeStep(compensatingTransform = spec)
            }
            RotationFreezePhase.IDLE -> RotationFreezeStep()
        }
    }

    fun onSettleFrameTick(sensorIsPortrait: Boolean = true): RotationFreezeStep {
        if (phase != RotationFreezePhase.FROZEN_RESIZED_SETTLING) {
            return RotationFreezeStep()
        }
        remainingSettleFrames -= 1
        if (remainingSettleFrames > 0) {
            return RotationFreezeStep(scheduleSettleFrame = true)
        }
        phase = RotationFreezePhase.UNFREEZING_AWAITING_BUFFER
        targetSwapReceived = false
        val expectedOrientation = expectedOrientationForDegrees(frozenToDegrees, sensorIsPortrait)
        return RotationFreezeStep(
            setRendererFrozen = false,
            unfreezeExpectedOrientation = expectedOrientation,
            armFailsafeTimeout = true
        )
    }

    fun onSurfaceTextureUpdated(rendererTargetSwapCompleted: Boolean): RotationFreezeStep {
        if (phase != RotationFreezePhase.UNFREEZING_AWAITING_BUFFER) {
            return RotationFreezeStep()
        }
        if (!rendererTargetSwapCompleted && !targetSwapReceived) {
            return RotationFreezeStep()
        }
        return completeToIdle(unfreezeRenderer = false)
    }

    fun onFirstUnfrozenSwap(): RotationFreezeStep {
        if (phase != RotationFreezePhase.UNFREEZING_AWAITING_BUFFER) {
            return RotationFreezeStep()
        }
        targetSwapReceived = true
        return RotationFreezeStep(scheduleFallbackResetFrame = true)
    }

    fun onFallbackResetFrameTick(): RotationFreezeStep {
        if (phase != RotationFreezePhase.UNFREEZING_AWAITING_BUFFER || !targetSwapReceived) {
            return RotationFreezeStep()
        }
        return completeToIdle(unfreezeRenderer = false)
    }

    fun onFailsafeTimeout(): RotationFreezeStep {
        if (phase == RotationFreezePhase.IDLE) {
            return RotationFreezeStep()
        }
        return completeToIdle(unfreezeRenderer = true)
    }

    fun cancelIfTargetDiffers(currentDisplayRotationDegrees: Int): RotationFreezeStep {
        if (phase == RotationFreezePhase.IDLE) {
            return RotationFreezeStep()
        }
        val currentNorm = PreviewRotationGeometry.normalizeRotationDegrees(currentDisplayRotationDegrees)
        if (currentNorm == frozenToDegrees) {
            return RotationFreezeStep()
        }
        if (!PreviewRotationGeometry.isNinetyDegreeTransition(frozenFromDegrees, currentNorm)) {
            return completeToIdle(unfreezeRenderer = true)
        }
        return RotationFreezeStep()
    }

    fun reset(): RotationFreezeStep {
        if (phase == RotationFreezePhase.IDLE) {
            return RotationFreezeStep()
        }
        return completeToIdle(unfreezeRenderer = true)
    }

    private fun completeToIdle(unfreezeRenderer: Boolean): RotationFreezeStep {
        phase = RotationFreezePhase.IDLE
        remainingSettleFrames = 0
        activeCompensatingTransform = null
        targetSwapReceived = false
        return RotationFreezeStep(
            setRendererFrozen = if (unfreezeRenderer) false else null,
            resetTransformToIdentity = true,
            cancelPendingCallbacks = true
        )
    }

    private fun viewMatchesDisplayRotation(
        viewWidth: Int,
        viewHeight: Int,
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0 || viewWidth == viewHeight) return false
        val actual = PreviewRotationGeometry.orientationOf(viewWidth, viewHeight)
        val expected = expectedOrientationForDegrees(displayRotationDegrees, sensorIsPortrait)
        return actual == expected
    }

    private fun expectedOrientationForDegrees(
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean
    ): PreviewOrientation {
        val landscape = PreviewRotationGeometry.isLandscapeRotationDegrees(displayRotationDegrees)
        return if (landscape == sensorIsPortrait) {
            PreviewOrientation.LANDSCAPE
        } else {
            PreviewOrientation.PORTRAIT
        }
    }

    companion object {
        const val DEFAULT_SETTLE_FRAMES = 2
        const val FAILSAFE_TIMEOUT_MS = 320L
    }
}

/**
 * Pure geometry and orientation-consistency rules shared by [AutoFitTextureView],
 * [PreviewGlRenderer], [FrostedGlassOverlayView], and [MainActivity].
 */
internal object PreviewRotationGeometry {
    private const val SURFACE_ROTATION_90 = 1
    private const val SURFACE_ROTATION_270 = 3
    private const val CONFIG_ORIENTATION_PORTRAIT = 1
    private const val CONFIG_ORIENTATION_LANDSCAPE = 2
    private const val PANE_SIZE_TOLERANCE_PX = 2

    private val IDENTITY_UV = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

    fun normalizeRotationDegrees(degrees: Int): Int = ((degrees % 360) + 360) % 360

    fun isLandscapeRotationDegrees(degrees: Int): Boolean {
        val norm = normalizeRotationDegrees(degrees)
        return norm == 90 || norm == 270
    }

    fun isNinetyDegreeTransition(
        fromDisplayRotationDegrees: Int,
        toDisplayRotationDegrees: Int
    ): Boolean {
        return isLandscapeRotationDegrees(fromDisplayRotationDegrees) !=
            isLandscapeRotationDegrees(toDisplayRotationDegrees)
    }

    /**
     * Signed rotation delta in (-180, 180] needed to keep a frozen buffer rendered at
     * [fromDisplayRotationDegrees] upright inside a view rotated to [toDisplayRotationDegrees].
     */
    fun compensatingRotationDegrees(
        fromDisplayRotationDegrees: Int,
        toDisplayRotationDegrees: Int
    ): Int {
        var delta = (normalizeRotationDegrees(fromDisplayRotationDegrees) -
            normalizeRotationDegrees(toDisplayRotationDegrees)) % 360
        if (delta > 180) delta -= 360
        if (delta <= -180) delta += 360
        return delta
    }

    /**
     * Computes the exact compensating [TextureView] transform that keeps a frozen buffer rendered
     * for [fromDisplayRotationDegrees] upright and un-squashed inside a resized
     * `[viewWidth] x [viewHeight]` view targeting [toDisplayRotationDegrees].
     */
    fun computeCompensatingTransform(
        viewWidth: Int,
        viewHeight: Int,
        fromDisplayRotationDegrees: Int,
        toDisplayRotationDegrees: Int
    ): CompensatingTransformSpec? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val fromNorm = normalizeRotationDegrees(fromDisplayRotationDegrees)
        val toNorm = normalizeRotationDegrees(toDisplayRotationDegrees)
        val delta = compensatingRotationDegrees(fromNorm, toNorm)
        val swapped = delta == 90 || delta == -90
        val scaleX = if (swapped) viewWidth.toFloat() / viewHeight.toFloat() else 1f
        val scaleY = if (swapped) viewHeight.toFloat() / viewWidth.toFloat() else 1f
        return CompensatingTransformSpec(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            fromDisplayRotationDegrees = fromNorm,
            toDisplayRotationDegrees = toNorm,
            rotationDegrees = delta,
            scaleX = scaleX,
            scaleY = scaleY
        )
    }

    fun orientationOf(width: Int, height: Int): PreviewOrientation {
        return when {
            width < height -> PreviewOrientation.PORTRAIT
            width > height -> PreviewOrientation.LANDSCAPE
            else -> PreviewOrientation.SQUARE
        }
    }

    fun orientationsCompatible(a: PreviewOrientation, b: PreviewOrientation): Boolean {
        return a == b || a == PreviewOrientation.SQUARE || b == PreviewOrientation.SQUARE
    }

    fun expectedOrientation(
        ratioWidth: Int,
        ratioHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean = true
    ): PreviewOrientation {
        if (bufferWidth == bufferHeight || (ratioWidth > 0 && ratioWidth == ratioHeight)) {
            return PreviewOrientation.SQUARE
        }
        val displayDeg = normalizeRotationDegrees(displayRotationDegrees)
        val swapped = displayDeg == 90 || displayDeg == 270
        val displayExpected = if (swapped == sensorIsPortrait) {
            PreviewOrientation.LANDSCAPE
        } else {
            PreviewOrientation.PORTRAIT
        }
        if (ratioWidth > 0 && ratioHeight > 0) {
            val ratioExpected = orientationOf(ratioWidth, ratioHeight)
            // If aspect ratio and display rotation temporarily disagree (e.g. separate setter calls),
            // require the actual view to match BOTH; returning ratioExpected here when they agree
            // keeps behavior deterministic.
            if (ratioExpected != displayExpected) {
                return displayExpected
            }
        }
        return displayExpected
    }

    fun isTransformCompatibleWithView(
        viewWidth: Int,
        viewHeight: Int,
        ratioWidth: Int,
        ratioHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean = true
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val actual = orientationOf(viewWidth, viewHeight)
        if (bufferWidth > 0 && bufferHeight > 0 && bufferWidth != bufferHeight) {
            val displayExpected = expectedOrientation(
                ratioWidth = ratioWidth,
                ratioHeight = ratioHeight,
                bufferWidth = bufferWidth,
                bufferHeight = bufferHeight,
                displayRotationDegrees = displayRotationDegrees,
                sensorIsPortrait = sensorIsPortrait
            )
            if (!orientationsCompatible(actual, displayExpected)) {
                return false
            }
        }
        if (ratioWidth > 0 && ratioHeight > 0 && ratioWidth != ratioHeight) {
            val ratioExpected = orientationOf(ratioWidth, ratioHeight)
            if (!orientationsCompatible(actual, ratioExpected)) {
                return false
            }
        }
        return true
    }

    fun computeTransformIfCompatible(
        viewWidth: Int,
        viewHeight: Int,
        ratioWidth: Int,
        ratioHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean = true,
        rawTransform: Boolean = false,
        adjustmentRotationDegrees: Int = 0,
        adjustmentScale: Float = 1f,
        adjustmentStretchX: Float = 1f,
        adjustmentStretchY: Float = 1f
    ): PreviewTransformSpec? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        if (rawTransform || bufferWidth <= 0 || bufferHeight <= 0) {
            return PreviewTransformSpec(
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                displayRotationDegrees = normalizeRotationDegrees(displayRotationDegrees),
                transformRotationDegrees = 0,
                scaleX = 1f,
                scaleY = 1f,
                uv = IDENTITY_UV.copyOf()
            )
        }
        if (!isTransformCompatibleWithView(
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                ratioWidth = ratioWidth,
                ratioHeight = ratioHeight,
                bufferWidth = bufferWidth,
                bufferHeight = bufferHeight,
                displayRotationDegrees = displayRotationDegrees,
                sensorIsPortrait = sensorIsPortrait
            )
        ) {
            return null
        }

        val viewW = viewWidth.toFloat()
        val viewH = viewHeight.toFloat()
        val displayDeg = normalizeRotationDegrees(displayRotationDegrees)
        val transformRotation = -displayDeg + adjustmentRotationDegrees
        val swapped = displayDeg == 90 || displayDeg == 270
        val baseW = if (swapped) viewH else viewW
        val baseH = if (swapped) viewW else viewH
        val scaleX = (viewW / baseW) * adjustmentScale * adjustmentStretchX
        val scaleY = (viewH / baseH) * adjustmentScale * adjustmentStretchY
        if (scaleX == 0f || scaleY == 0f) return null

        val uv = computeNormalizedUv(
            viewW = viewW,
            viewH = viewH,
            transformRotationDegrees = transformRotation,
            scaleX = scaleX,
            scaleY = scaleY
        )
        return PreviewTransformSpec(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            displayRotationDegrees = displayDeg,
            transformRotationDegrees = transformRotation,
            scaleX = scaleX,
            scaleY = scaleY,
            uv = uv
        )
    }

    /**
     * Exact analytical inverse of:
     *   translate(-cx, -cy) -> rotate(transformRotationDegrees) -> scale(scaleX, scaleY) -> translate(cx, cy)
     * evaluated at the 4 GL quad corners (BL, BR, TL, TR) and normalized to OpenGL texture coordinates.
     */
    fun computeNormalizedUv(
        viewW: Float,
        viewH: Float,
        transformRotationDegrees: Int,
        scaleX: Float,
        scaleY: Float
    ): FloatArray {
        val cx = viewW / 2f
        val cy = viewH / 2f
        val normRot = normalizeRotationDegrees(transformRotationDegrees)
        val cosT: Float
        val sinT: Float
        when (normRot) {
            0 -> {
                cosT = 1f; sinT = 0f
            }
            90 -> {
                cosT = 0f; sinT = 1f
            }
            180 -> {
                cosT = -1f; sinT = 0f
            }
            270 -> {
                cosT = 0f; sinT = -1f
            }
            else -> {
                val rad = transformRotationDegrees * (PI / 180.0)
                cosT = cos(rad).toFloat()
                sinT = sin(rad).toFloat()
            }
        }

        // Screen coordinates (y down): BL(0, h), BR(w, h), TL(0, 0), TR(w, 0)
        val cornersX = floatArrayOf(0f, viewW, 0f, viewW)
        val cornersY = floatArrayOf(viewH, viewH, 0f, 0f)
        val uv = FloatArray(8)
        for (i in 0 until 4) {
            val dx = (cornersX[i] - cx) / scaleX
            val dy = (cornersY[i] - cy) / scaleY
            // Inverse rotate by -transformRotationDegrees
            val rx = dx * cosT + dy * sinT + cx
            val ry = -dx * sinT + dy * cosT + cy
            val u = rx / viewW
            val v = 1f - ry / viewH
            uv[i * 2] = if (u == -0.0f) 0f else u
            uv[i * 2 + 1] = if (v == -0.0f) 0f else v
        }
        return uv
    }

    /**
     * Resolves an orientation-consistent viewport for the actual EGL surface `(surfaceWidth, surfaceHeight)`.
     * Never applies a landscape UV transform onto a portrait surface or vice versa.
     */
    fun resolveViewportForSurface(
        state: PreviewViewportState,
        surfaceWidth: Int,
        surfaceHeight: Int,
        allowFallback: Boolean = true
    ): ViewportResolution? {
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return null
        val surfaceOrientation = orientationOf(surfaceWidth, surfaceHeight)

        val primary = state.active
        if (primary != null && orientationsCompatible(primary.orientation, surfaceOrientation)) {
            val matched = adaptViewportToSurface(primary, surfaceWidth, surfaceHeight)
            return ViewportResolution(viewport = matched, usedFallback = false)
        }

        if (allowFallback) {
            val fallback = state.fallback
            if (fallback != null && orientationsCompatible(fallback.orientation, surfaceOrientation)) {
                val matched = adaptViewportToSurface(fallback, surfaceWidth, surfaceHeight)
                return ViewportResolution(viewport = matched, usedFallback = true)
            }
        }
        return null
    }

    private fun adaptViewportToSurface(
        viewport: PreviewViewport,
        surfaceWidth: Int,
        surfaceHeight: Int
    ): PreviewViewport {
        if (viewport.width == surfaceWidth && viewport.height == surfaceHeight) {
            return viewport
        }
        return PreviewViewport(
            width = surfaceWidth,
            height = surfaceHeight,
            uv = viewport.uv,
            displayRotationDegrees = viewport.displayRotationDegrees
        )
    }

    fun arePanesCompatibleWithSurface(
        panesPreviewWidth: Int,
        panesPreviewHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int
    ): Boolean {
        if (panesPreviewWidth <= 0 || panesPreviewHeight <= 0 || surfaceWidth <= 0 || surfaceHeight <= 0) {
            return false
        }
        if (!orientationsCompatible(
                orientationOf(panesPreviewWidth, panesPreviewHeight),
                orientationOf(surfaceWidth, surfaceHeight)
            )
        ) {
            return false
        }
        return abs(panesPreviewWidth - surfaceWidth) <= PANE_SIZE_TOLERANCE_PX &&
            abs(panesPreviewHeight - surfaceHeight) <= PANE_SIZE_TOLERANCE_PX
    }

    /**
     * When [DisplayManager.DisplayListener.onDisplayChanged] fires for a 90° rotation before the
     * Activity configuration/window has actually resized to the new orientation, defer layout
     * reconfiguration until [MainActivity.onConfigurationChanged] or the root view resize arrives.
     * 180° flips (0° ↔ 180° and 90° ↔ 270°) already match orientation and apply immediately.
     */
    fun shouldDeferDisplayRotationSync(
        newRotation: Int,
        appliedLayoutRotation: Int,
        configOrientation: Int,
        rootWidth: Int,
        rootHeight: Int,
        inMultiWindowMode: Boolean
    ): Boolean {
        if (appliedLayoutRotation == -1 || inMultiWindowMode) return false
        val newIsLandscape = newRotation == SURFACE_ROTATION_90 || newRotation == SURFACE_ROTATION_270
        val configIsLandscape = configOrientation == CONFIG_ORIENTATION_LANDSCAPE
        val configIsPortrait = configOrientation == CONFIG_ORIENTATION_PORTRAIT
        if (!configIsLandscape && !configIsPortrait) return false
        if (newIsLandscape == configIsLandscape) return false
        if (rootWidth > 0 && rootHeight > 0 && rootWidth != rootHeight) {
            val rootIsLandscape = rootWidth > rootHeight
            if (rootIsLandscape == newIsLandscape) return false
        }
        return true
    }
}

/**
 * Exact aspect-preserving WYSIWYG camera viewfinder.
 * Measures to the largest rectangle matching [ratioWidth]:[ratioHeight] that fits inside its parent
 * without cropping, and applies exact rotation + aspect-preserving scaling for all 4 OS display
 * rotations (0°, 90°, 180°, 270°).
 */
class AutoFitTextureView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : TextureView(context, attrs, defStyleAttr) {
    var onCameraReady: (() -> Unit)? = null
    var onCameraDetached: (() -> Unit)? = null
    var cameraTexture: SurfaceTexture? = null
        private set

    private var renderer: PreviewGlRenderer? = null
    private val freezeMachine = PreviewRotationFreezeStateMachine()
    private var freezeGeneration = 0
    private val failsafeTimeoutRunnable = Runnable {
        applyFreezeStep(freezeMachine.onFailsafeTimeout())
    }
    private val settleFrameCallback = Choreographer.FrameCallback {
        applyFreezeStep(freezeMachine.onSettleFrameTick(sensorIsPortrait))
    }
    private val fallbackResetFrameCallback = Choreographer.FrameCallback {
        applyFreezeStep(freezeMachine.onFallbackResetFrameTick())
    }

    internal var glassPaneSnapshot: GlassPaneSnapshot = GlassPaneSnapshot.EMPTY
        set(value) {
            if (field == value) return
            field = value
            val gl = renderer ?: return
            gl.paneSnapshot = value
            if (!freezeMachine.isRendererFrozen) {
                gl.requestRender()
            }
        }

    var displayPaused = false
        set(value) {
            val wasPaused = field
            field = value
            renderer?.paused = value
            if (wasPaused && !value && !freezeMachine.isRendererFrozen) {
                renderer?.requestRender()
            }
        }

    init {
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                cancelPendingFreezeCallbacks()
                freezeMachine.reset()
                freezeGeneration += 1
                val gl = PreviewGlRenderer(surface, resources.displayMetrics.density)
                renderer = gl
                gl.paneSnapshot = glassPaneSnapshot
                gl.paused = displayPaused
                setTransform(Matrix())
                applyPreviewTransform(viewWidth = width, viewHeight = height, requestGlRender = false)
                gl.start { input ->
                    // Ignore callbacks from a surface already replaced by rotation.
                    if (renderer !== gl) return@start
                    if (input == null) {
                        // Unsupported or lost EGL context. Let Camera2 draw directly with tint only.
                        cancelPendingFreezeCallbacks()
                        freezeMachine.reset()
                        freezeGeneration += 1
                        if (cameraTexture != null) onCameraDetached?.invoke()
                        renderer = null
                        applyPreviewTransform(requestGlRender = false)
                    }
                    cameraTexture = input ?: surface
                    onCameraReady?.invoke()
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                cancelPendingFreezeCallbacks()
                freezeMachine.reset()
                freezeGeneration += 1
                cameraTexture = null
                onCameraDetached?.invoke()
                val gl = renderer ?: return true
                renderer = null
                gl.close()
                return false // The GL thread releases the output after disconnecting EGL.
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyPreviewTransform(
                    viewWidth = width,
                    viewHeight = height,
                    requestGlRender = !freezeMachine.isRendererFrozen
                )
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (freezeMachine.phase == RotationFreezePhase.UNFREEZING_AWAITING_BUFFER) {
                    val ready = renderer?.unfrozenTargetSwapCompleted == true
                    applyFreezeStep(freezeMachine.onSurfaceTextureUpdated(ready))
                }
            }
        }
    }

    private var ratioWidth = 9
    private var ratioHeight = 16
    private var bufferWidth = 0
    private var bufferHeight = 0
    private var displayRotationDegrees = 0
    private var sensorIsPortrait = true
    private var adjustmentRotationDegrees = 0
    private var adjustmentScale = 1f
    private var adjustmentStretchX = 1f
    private var adjustmentStretchY = 1f
    private var fillParent = false
    private var rawTransform = false

    fun beginRotationFreeze(
        fromDisplayRotationDegrees: Int,
        toDisplayRotationDegrees: Int
    ) {
        if (renderer == null || rawTransform) return
        if (bufferWidth > 0 && bufferWidth == bufferHeight) return
        if (ratioWidth > 0 && ratioWidth == ratioHeight) return
        val step = freezeMachine.beginFreeze(
            fromDisplayRotationDegrees = fromDisplayRotationDegrees,
            toDisplayRotationDegrees = toDisplayRotationDegrees,
            currentViewWidth = width,
            currentViewHeight = height,
            sensorIsPortrait = sensorIsPortrait
        )
        applyFreezeStep(step)
    }

    fun cancelRotationFreezeIfNeeded(currentDisplayRotationDegrees: Int) {
        if (!freezeMachine.isActive) return
        applyFreezeStep(freezeMachine.cancelIfTargetDiffers(currentDisplayRotationDegrees))
    }

    fun setFillParent(fill: Boolean) {
        if (fillParent == fill) return
        fillParent = fill
        requestLayout()
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    fun setRawTransform(raw: Boolean) {
        if (rawTransform == raw) return
        rawTransform = raw
        if (raw && freezeMachine.isActive) {
            applyFreezeStep(freezeMachine.reset())
        }
        requestLayout()
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    fun setAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (ratioWidth == width && ratioHeight == height) return
        ratioWidth = width
        ratioHeight = height
        requestLayout()
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    fun configurePreview(bufferWidth: Int, bufferHeight: Int, displayRotationDegrees: Int) {
        this.bufferWidth = bufferWidth
        this.bufferHeight = bufferHeight
        this.displayRotationDegrees = displayRotationDegrees
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    fun configurePresentation(
        aspectWidth: Int,
        aspectHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        displayRotationDegrees: Int,
        sensorIsPortrait: Boolean = true
    ) {
        val aspectChanged = aspectWidth > 0 && aspectHeight > 0 &&
            (ratioWidth != aspectWidth || ratioHeight != aspectHeight)
        if (aspectChanged) {
            ratioWidth = aspectWidth
            ratioHeight = aspectHeight
        }
        this.bufferWidth = bufferWidth
        this.bufferHeight = bufferHeight
        this.displayRotationDegrees = displayRotationDegrees
        this.sensorIsPortrait = sensorIsPortrait
        if (aspectChanged) {
            requestLayout()
        }
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    fun setPreviewAdjustment(
        rotationDegrees: Int,
        scale: Float,
        stretchX: Float,
        stretchY: Float
    ) {
        adjustmentRotationDegrees = rotationDegrees.coerceIn(-180, 180)
        adjustmentScale = scale.coerceIn(0.25f, 4f)
        adjustmentStretchX = stretchX.coerceIn(0.25f, 4f)
        adjustmentStretchY = stretchY.coerceIn(0.25f, 4f)
        applyPreviewTransform(requestGlRender = !freezeMachine.isRendererFrozen)
    }

    override fun onDetachedFromWindow() {
        cancelPendingFreezeCallbacks()
        if (freezeMachine.isActive) {
            applyFreezeStep(freezeMachine.reset())
        }
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val vw = MeasureSpec.getSize(widthMeasureSpec)
        val vh = MeasureSpec.getSize(heightMeasureSpec)

        if (fillParent || rawTransform || ratioWidth <= 0 || ratioHeight <= 0 || vw <= 0 || vh <= 0) {
            setMeasuredDimension(vw, vh)
            return
        }

        // Largest exact ratioWidth:ratioHeight rectangle fitting inside viewfinder (zero crop, zero skew).
        if (vw.toLong() * ratioHeight <= vh.toLong() * ratioWidth) {
            setMeasuredDimension(vw, (vw.toLong() * ratioHeight / ratioWidth).toInt())
        } else {
            setMeasuredDimension((vh.toLong() * ratioWidth / ratioHeight).toInt(), vh)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val frozenBeforeResize = freezeMachine.isRendererFrozen
        // Publish the matching viewport BEFORE super.onSizeChanged calls setDefaultBufferSize(w, h)
        // so the GL thread always has both the old (fallback) and new (active) viewports available
        // across the buffer-size handoff without a single mismatched frame.
        if (renderer != null) {
            applyPreviewTransform(viewWidth = w, viewHeight = h, requestGlRender = false)
        }
        super.onSizeChanged(w, h, oldw, oldh)
        if (renderer != null && freezeMachine.isActive) {
            applyFreezeStep(freezeMachine.onViewSizeChanged(w, h, sensorIsPortrait))
        }
        applyPreviewTransform(
            viewWidth = w,
            viewHeight = h,
            requestGlRender = !frozenBeforeResize && !freezeMachine.isRendererFrozen
        )
    }

    private fun cancelPendingFreezeCallbacks() {
        removeCallbacks(failsafeTimeoutRunnable)
        Choreographer.getInstance().removeFrameCallback(settleFrameCallback)
        Choreographer.getInstance().removeFrameCallback(fallbackResetFrameCallback)
    }

    private fun applyFreezeStep(step: RotationFreezeStep) {
        if (step.cancelPendingCallbacks) {
            cancelPendingFreezeCallbacks()
        }
        step.compensatingTransform?.let { spec ->
            setTransform(spec.toAndroidMatrix())
        }
        if (step.resetTransformToIdentity && renderer != null) {
            setTransform(Matrix())
        }
        when (step.setRendererFrozen) {
            true -> {
                freezeGeneration += 1
                renderer?.setRotationFrozen(true)
            }
            false -> {
                val gl = renderer
                val expected = step.unfreezeExpectedOrientation
                if (gl != null &&
                    expected != null &&
                    freezeMachine.phase == RotationFreezePhase.UNFREEZING_AWAITING_BUFFER
                ) {
                    val token = ++freezeGeneration
                    gl.setRotationFrozen(
                        frozen = false,
                        expectedOrientation = expected,
                        onFirstUnfrozenSwap = {
                            if (token == freezeGeneration) {
                                invalidate()
                                applyFreezeStep(freezeMachine.onFirstUnfrozenSwap())
                            }
                        }
                    )
                } else {
                    freezeGeneration += 1
                    gl?.setRotationFrozen(false)
                }
            }
            null -> Unit
        }
        if (step.scheduleSettleFrame) {
            Choreographer.getInstance().removeFrameCallback(settleFrameCallback)
            Choreographer.getInstance().postFrameCallback(settleFrameCallback)
        }
        if (step.scheduleFallbackResetFrame) {
            Choreographer.getInstance().removeFrameCallback(fallbackResetFrameCallback)
            Choreographer.getInstance().postFrameCallback(fallbackResetFrameCallback)
        }
        if (step.armFailsafeTimeout) {
            removeCallbacks(failsafeTimeoutRunnable)
            postDelayed(failsafeTimeoutRunnable, PreviewRotationFreezeStateMachine.FAILSAFE_TIMEOUT_MS)
        }
    }

    private fun applyPreviewTransform(
        viewWidth: Int = width,
        viewHeight: Int = height,
        requestGlRender: Boolean = true
    ) {
        val spec = PreviewRotationGeometry.computeTransformIfCompatible(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            ratioWidth = ratioWidth,
            ratioHeight = ratioHeight,
            bufferWidth = bufferWidth,
            bufferHeight = bufferHeight,
            displayRotationDegrees = displayRotationDegrees,
            sensorIsPortrait = sensorIsPortrait,
            rawTransform = rawTransform,
            adjustmentRotationDegrees = adjustmentRotationDegrees,
            adjustmentScale = adjustmentScale,
            adjustmentStretchX = adjustmentStretchX,
            adjustmentStretchY = adjustmentStretchY
        ) ?: return

        val gl = renderer
        if (gl == null) {
            val centerX = spec.viewWidth / 2f
            val centerY = spec.viewHeight / 2f
            val matrix = Matrix().apply {
                postTranslate(-centerX, -centerY)
                if (spec.transformRotationDegrees != 0) {
                    postRotate(spec.transformRotationDegrees.toFloat())
                }
                if (spec.scaleX != 1f || spec.scaleY != 1f) {
                    postScale(spec.scaleX, spec.scaleY)
                }
                postTranslate(centerX, centerY)
            }
            setTransform(matrix)
            return
        }

        val currentActive = gl.viewportState.active
        val unchanged = currentActive != null &&
            currentActive.width == spec.viewWidth &&
            currentActive.height == spec.viewHeight &&
            currentActive.displayRotationDegrees == spec.displayRotationDegrees &&
            currentActive.uv.contentEquals(spec.uv)
        if (unchanged) {
            if (requestGlRender) gl.requestRender()
            return
        }
        gl.publishViewport(spec.toViewport(), requestRender = requestGlRender)
    }
}
