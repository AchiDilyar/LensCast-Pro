package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.TextureView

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
    private var ratioWidth = 9
    private var ratioHeight = 16
    private var bufferWidth = 0
    private var bufferHeight = 0
    private var displayRotationDegrees = 0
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
        post { applyPreviewTransform() }
    }

    fun setRawTransform(raw: Boolean) {
        if (rawTransform == raw) return
        rawTransform = raw
        requestLayout()
        post { applyPreviewTransform() }
    }

    fun setAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (ratioWidth == width && ratioHeight == height) return
        ratioWidth = width
        ratioHeight = height
        requestLayout()
        post { applyPreviewTransform() }
    }

    fun configurePreview(bufferWidth: Int, bufferHeight: Int, displayRotationDegrees: Int) {
        this.bufferWidth = bufferWidth
        this.bufferHeight = bufferHeight
        this.displayRotationDegrees = displayRotationDegrees
        post { applyPreviewTransform() }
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
        post { applyPreviewTransform() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val vw = MeasureSpec.getSize(widthMeasureSpec)
        val vh = MeasureSpec.getSize(heightMeasureSpec)

        if (fillParent || rawTransform || ratioWidth <= 0 || ratioHeight <= 0 || vw <= 0 || vh <= 0) {
            setMeasuredDimension(vw, vh)
            return
        }

        // Largest exact ratioWidth:ratioHeight rectangle fitting inside viewfinder (zero crop, zero skew).
        if (vw * ratioHeight <= vh * ratioWidth) {
            setMeasuredDimension(vw, vw * ratioHeight / ratioWidth)
        } else {
            setMeasuredDimension(vh * ratioWidth / ratioHeight, vh)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyPreviewTransform()
    }

    private fun applyPreviewTransform() {
        if (width <= 0 || height <= 0 || bufferWidth <= 0 || bufferHeight <= 0) {
            return
        }
        if (rawTransform) {
            setTransform(Matrix())
            return
        }

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val centerX = viewW / 2f
        val centerY = viewH / 2f

        val displayDeg = ((displayRotationDegrees % 360) + 360) % 360
        val transformRotation = -displayDeg + adjustmentRotationDegrees
        val swapped = displayDeg == 90 || displayDeg == 270
        val baseW = if (swapped) viewH else viewW
        val baseH = if (swapped) viewW else viewH
        val scaleX = (viewW / baseW) * adjustmentScale * adjustmentStretchX
        val scaleY = (viewH / baseH) * adjustmentScale * adjustmentStretchY

        val matrix = Matrix().apply {
            postTranslate(-centerX, -centerY)
            if (transformRotation != 0) {
                postRotate(transformRotation.toFloat())
            }
            postScale(scaleX, scaleY)
            postTranslate(centerX, centerY)
        }
        setTransform(matrix)
    }
}
