package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.AttributeSet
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
    internal var glassPaneSnapshot: GlassPaneSnapshot = GlassPaneSnapshot.EMPTY
        set(value) {
            if (field == value) return
            field = value
            val gl = renderer ?: return
            gl.paneSnapshot = value
            gl.requestRender()
        }

    var displayPaused = false
        set(value) {
            val wasPaused = field
            field = value
            renderer?.paused = value
            if (wasPaused && !value) {
                renderer?.requestRender()
            }
        }

    init {
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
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
                        if (cameraTexture != null) onCameraDetached?.invoke()
                        renderer = null
                        applyPreviewTransform(requestGlRender = false)
                    }
                    cameraTexture = input ?: surface
                    onCameraReady?.invoke()
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                cameraTexture = null
                onCameraDetached?.invoke()
                val gl = renderer ?: return true
                renderer = null
                gl.close()
                return false // The GL thread releases the output after disconnecting EGL.
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyPreviewTransform(viewWidth = width, viewHeight = height, requestGlRender = true)
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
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

    fun setFillParent(fill: Boolean) {
        if (fillParent == fill) return
        fillParent = fill
        requestLayout()
        applyPreviewTransform(requestGlRender = true)
    }

    fun setRawTransform(raw: Boolean) {
        if (rawTransform == raw) return
        rawTransform = raw
        requestLayout()
        applyPreviewTransform(requestGlRender = true)
    }

    fun setAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (ratioWidth == width && ratioHeight == height) return
        ratioWidth = width
        ratioHeight = height
        requestLayout()
        applyPreviewTransform(requestGlRender = true)
    }

    fun configurePreview(bufferWidth: Int, bufferHeight: Int, displayRotationDegrees: Int) {
        this.bufferWidth = bufferWidth
        this.bufferHeight = bufferHeight
        this.displayRotationDegrees = displayRotationDegrees
        applyPreviewTransform(requestGlRender = true)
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
        applyPreviewTransform(requestGlRender = true)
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
        applyPreviewTransform(requestGlRender = true)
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
        // Publish the matching viewport BEFORE super.onSizeChanged calls setDefaultBufferSize(w, h)
        // so the GL thread always has both the old (fallback) and new (active) viewports available
        // across the buffer-size handoff without a single mismatched frame.
        if (renderer != null) {
            applyPreviewTransform(viewWidth = w, viewHeight = h, requestGlRender = false)
        }
        super.onSizeChanged(w, h, oldw, oldh)
        applyPreviewTransform(viewWidth = w, viewHeight = h, requestGlRender = true)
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
