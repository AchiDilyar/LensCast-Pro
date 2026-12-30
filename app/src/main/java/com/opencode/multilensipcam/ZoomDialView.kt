package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

enum class DialEdge {
    BOTTOM,
    RIGHT,
    LEFT,
    TOP
}

/**
 * Logarithmic arc zoom wheel above the viewfinder guides and glass.
 * Supports pinning to all 4 display edges ([DialEdge.BOTTOM], [DialEdge.RIGHT],
 * [DialEdge.LEFT], [DialEdge.TOP]) for seamless system-camera rotation under `fullSensor`.
 * The frosted glass wheel backdrop is painted by [FrostedGlassOverlayView] via [getWheelBounds];
 * this view draws the crisp 1px arc rim, isolated tick/numeral layer with transparent DST_OUT
 * feathered knockout behind the readout, and the amber center pointer & readout on top.
 */
class ZoomDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onWheelVisibilityChanged: (() -> Unit)? = null

    private data class WheelGeometry(
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val readoutX: Float,
        val readoutY: Float,
        val labelInsetDp: Float
    )

    private val dp = resources.displayMetrics.density
    private val amber = 0xFFFF8A1F.toInt()
    private val rimColor = 0x2CFFFFFF
    private val minorTickColor = 0x66FFFFFF
    private val majorTickColor = 0xD9FFFFFF.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()

    private val wheelRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = rimColor
        strokeWidth = 1f * dp
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    private val knockoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private val maskRadiusPx = 34f * dp
    private var cachedMaskCx = Float.NaN
    private var cachedMaskCy = Float.NaN

    private var marks = emptyList<Pair<Float, String>>()
    private var value = 1f
    private var readout = "1×"
    private var expanded = false
    private var edge = DialEdge.BOTTOM

    fun setEdge(edge: DialEdge) {
        if (this.edge == edge) return
        this.edge = edge
        cachedMaskCx = Float.NaN
        cachedMaskCy = Float.NaN
        invalidate()
        if (expanded) onWheelVisibilityChanged?.invoke()
    }

    fun setLandscape(landscape: Boolean) {
        setEdge(if (landscape) DialEdge.RIGHT else DialEdge.BOTTOM)
    }

    /** Retained as a no-op under true OS-level fullSensor rotation (labels are always upright). */
    fun setLabelRotation(@Suppress("UNUSED_PARAMETER") degrees: Float) = Unit

    fun setLimits(low: Float, high: Float) {
        val cappedHigh = minOf(high, MAX_DIAL_ZOOM)
        val wasEmpty = marks.isEmpty()
        if (low <= 0f || cappedHigh <= low) {
            marks = emptyList()
        } else {
            val ultrawide = if (low in 0.6f..0.99f) low else 0.6f
            val fixedMarks = listOf(ultrawide, 1f, 2f, 3f, 6f, 10f)
            marks = fixedMarks
                .filter { it in low..cappedHigh }
                .distinct()
                .sorted()
                .map { ln(it) to PreviewZoom.label(it) }
        }
        invalidate()
        if (expanded && wasEmpty != marks.isEmpty()) {
            onWheelVisibilityChanged?.invoke()
        }
    }

    fun render(ratio: Float, showWheel: Boolean) {
        val clamped = ratio.coerceIn(0.1f, MAX_DIAL_ZOOM)
        val visibilityChanged = expanded != showWheel
        if (!visibilityChanged && value == clamped) return
        value = clamped
        expanded = showWheel
        readout = PreviewZoom.label(value)
        invalidate()
        if (visibilityChanged) {
            onWheelVisibilityChanged?.invoke()
        }
    }

    fun getWheelBounds(bounds: RectF): Boolean {
        if (!expanded || marks.isEmpty() || width <= 0 || height <= 0) return false
        val g = computeWheelGeometry()
        bounds.set(g.cx - g.radius, g.cy - g.radius, g.cx + g.radius, g.cy + g.radius)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!expanded || marks.isEmpty()) return
        val g = computeWheelGeometry()
        when (edge) {
            DialEdge.BOTTOM -> drawWheelOverlay(canvas, g) { r, a -> g.cx + r * sin(a) to g.cy - r * cos(a) }
            DialEdge.RIGHT -> drawWheelOverlay(canvas, g) { r, a -> g.cx - r * cos(a) to g.cy - r * sin(a) }
            DialEdge.LEFT -> drawWheelOverlay(canvas, g) { r, a -> g.cx + r * cos(a) to g.cy + r * sin(a) }
            DialEdge.TOP -> drawWheelOverlay(canvas, g) { r, a -> g.cx - r * sin(a) to g.cy + r * cos(a) }
        }
    }

    private fun computeWheelGeometry(): WheelGeometry {
        return when (edge) {
            DialEdge.BOTTOM -> {
                val arcDepth = minOf(128f * dp, height * 0.27f)
                val radius = maxOf(250f * dp, width * 0.82f)
                val cx = width / 2f
                val cy = height - arcDepth + radius
                val rimY = cy - radius
                WheelGeometry(cx, cy, radius, cx, rimY + 46f * dp, 46f)
            }
            DialEdge.RIGHT -> {
                val arcDepth = minOf(156f * dp, width * 0.30f)
                val radius = maxOf(230f * dp, height * 0.78f)
                val cx = width - arcDepth + radius
                val cy = height / 2f
                val rimX = cx - radius
                WheelGeometry(cx, cy, radius, rimX + 54f * dp, cy, 52f)
            }
            DialEdge.LEFT -> {
                val arcDepth = minOf(156f * dp, width * 0.30f)
                val radius = maxOf(230f * dp, height * 0.78f)
                val cx = arcDepth - radius
                val cy = height / 2f
                val rimX = cx + radius
                WheelGeometry(cx, cy, radius, rimX - 54f * dp, cy, 52f)
            }
            DialEdge.TOP -> {
                val arcDepth = minOf(128f * dp, height * 0.27f)
                val radius = maxOf(250f * dp, width * 0.82f)
                val cx = width / 2f
                val cy = arcDepth - radius
                val rimY = cy + radius
                WheelGeometry(cx, cy, radius, cx, rimY - 46f * dp, 46f)
            }
        }
    }

    private inline fun drawWheelOverlay(
        canvas: Canvas,
        g: WheelGeometry,
        pointAt: (r: Float, angle: Float) -> Pair<Float, Float>
    ) {
        // 1. Crisp 1px hairline arc rim (frosted glass fill is painted underneath by FrostedGlassOverlayView)
        canvas.drawCircle(g.cx, g.cy, g.radius, wheelRimPaint)

        // 2. Isolated layer containing ONLY ticks & rotating scale numerals + transparent DST_OUT knockout
        val layerId = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        drawArcTicksAndMarks(canvas, g.radius, g.labelInsetDp, pointAt)
        drawTransparentKnockout(canvas, g.readoutX, g.readoutY)
        canvas.restoreToCount(layerId)

        // 3. Crisp amber center pointer tick & upright current-zoom readout directly on top
        drawCenterPointerAndReadout(canvas, g.radius, g.readoutX, g.readoutY, pointAt)
    }

    private inline fun drawArcTicksAndMarks(
        canvas: Canvas,
        radius: Float,
        labelInsetDp: Float,
        pointAt: (r: Float, angle: Float) -> Pair<Float, Float>
    ) {
        val center = ln(value)
        val spacing = 112f * dp / radius
        val first = marks.first().first
        val last = marks.last().first

        tickPaint.strokeWidth = 1f * dp
        tickPaint.color = minorTickColor
        val totalTicks = ((last - first) * 14f).toInt().coerceAtLeast(0)
        for (i in 0..totalTicks) {
            val angle = (first + i / 14f - center) * spacing
            if (abs(angle) > 1.02f) continue
            drawTick(canvas, radius, angle, 6f, pointAt)
        }

        val labelTrackRadius = radius - labelInsetDp * dp
        labelPaint.textSize = 12.5f * dp
        val labelOffsetY = -(labelPaint.descent() + labelPaint.ascent()) / 2f
        for ((position, text) in marks) {
            val angle = (position - center) * spacing
            if (abs(angle) > 1.02f) continue

            tickPaint.strokeWidth = 1.4f * dp
            tickPaint.color = majorTickColor
            drawTick(canvas, radius, angle, 13f, pointAt)

            labelPaint.color = textPrimary
            val (labelX, labelY) = pointAt(labelTrackRadius, angle)
            canvas.drawText(text, labelX, labelY + labelOffsetY, labelPaint)
        }
    }

    private inline fun drawCenterPointerAndReadout(
        canvas: Canvas,
        radius: Float,
        readoutX: Float,
        readoutY: Float,
        pointAt: (r: Float, angle: Float) -> Pair<Float, Float>
    ) {
        tickPaint.color = amber
        tickPaint.strokeWidth = 2.2f * dp
        drawTick(canvas, radius, 0f, 18f, pointAt)

        labelPaint.color = amber
        labelPaint.textSize = 17.5f * dp
        val readoutOffsetY = -(labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText(readout, readoutX, readoutY + readoutOffsetY, labelPaint)
    }

    private inline fun drawTick(
        canvas: Canvas,
        radius: Float,
        angle: Float,
        lengthDp: Float,
        pointAt: (r: Float, angle: Float) -> Pair<Float, Float>
    ) {
        val start = radius - 6f * dp
        val end = start - lengthDp * dp
        val (sx, sy) = pointAt(start, angle)
        val (ex, ey) = pointAt(end, angle)
        canvas.drawLine(sx, sy, ex, ey, tickPaint)
    }

    private fun drawTransparentKnockout(canvas: Canvas, maskCx: Float, maskCy: Float) {
        if (maskCx != cachedMaskCx || maskCy != cachedMaskCy) {
            cachedMaskCx = maskCx
            cachedMaskCy = maskCy
            knockoutPaint.shader = RadialGradient(
                maskCx,
                maskCy,
                maskRadiusPx,
                intArrayOf(
                    0xFF000000.toInt(),
                    0xFF000000.toInt(),
                    0xA0000000.toInt(),
                    0x00000000
                ),
                floatArrayOf(0f, 0.58f, 0.78f, 1.0f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(maskCx, maskCy, maskRadiusPx, knockoutPaint)
    }

    private companion object {
        const val MAX_DIAL_ZOOM = 10f
    }
}
