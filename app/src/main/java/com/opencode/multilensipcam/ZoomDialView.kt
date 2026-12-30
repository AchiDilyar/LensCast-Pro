package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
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
 * Viewfinder rule-of-thirds guides and OPPO-style logarithmic arc zoom wheel.
 * Supports pinning to all 4 display edges ([DialEdge.BOTTOM], [DialEdge.RIGHT],
 * [DialEdge.LEFT], [DialEdge.TOP]) for seamless system-camera rotation under `fullSensor`.
 * Renders fixed 6 marks (0.6×, 1×, 2×, 3×, 6×, 10×) inside an isolated layer with a true
 * transparent feathered DST_OUT knockout behind the amber center readout, keeping the
 * uniform translucent frosted wheel backdrop untouched with zero dark spot or seam.
 */
class ZoomDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val dp = resources.displayMetrics.density
    private val amber = 0xFFFF8A1F.toInt()
    private val frostedFill = 0xD6111114.toInt()
    private val rimColor = 0x2AFFFFFF
    private val gridColor = 0x22FFFFFF
    private val minorTickColor = 0x66FFFFFF
    private val majorTickColor = 0xD9FFFFFF.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = gridColor
        strokeWidth = 0.6f * dp
    }

    private val wheelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = frostedFill
    }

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
    }

    fun setLandscape(landscape: Boolean) {
        setEdge(if (landscape) DialEdge.RIGHT else DialEdge.BOTTOM)
    }

    /** Retained as a no-op under true OS-level fullSensor rotation (labels are always upright). */
    fun setLabelRotation(@Suppress("UNUSED_PARAMETER") degrees: Float) = Unit

    fun setLimits(low: Float, high: Float) {
        val cappedHigh = minOf(high, MAX_DIAL_ZOOM)
        if (low <= 0f || cappedHigh <= low) {
            marks = emptyList()
            invalidate()
            return
        }
        val ultrawide = if (low in 0.6f..0.99f) low else 0.6f
        val fixedMarks = listOf(ultrawide, 1f, 2f, 3f, 6f, 10f)
        marks = fixedMarks
            .filter { it in low..cappedHigh }
            .distinct()
            .sorted()
            .map { ln(it) to PreviewZoom.label(it) }
        invalidate()
    }

    fun render(ratio: Float, showWheel: Boolean) {
        val clamped = ratio.coerceIn(0.1f, MAX_DIAL_ZOOM)
        if (expanded == showWheel && value == clamped) return
        value = clamped
        expanded = showWheel
        readout = PreviewZoom.label(value)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Subtle rule-of-thirds viewfinder grid
        for (i in 1..2) {
            val x = width * i / 3f
            val y = height * i / 3f
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
        }

        if (!expanded || marks.isEmpty()) return
        when (edge) {
            DialEdge.BOTTOM -> drawBottomArc(canvas)
            DialEdge.RIGHT -> drawRightArc(canvas)
            DialEdge.LEFT -> drawLeftArc(canvas)
            DialEdge.TOP -> drawTopArc(canvas)
        }
    }

    // ROTATION_0 portrait: bottom-edge horizontal arc, 0.6× left .. 10× right
    private fun drawBottomArc(canvas: Canvas) {
        val arcDepth = minOf(128f * dp, height * 0.27f)
        val radius = maxOf(250f * dp, width * 0.82f)
        val cx = width / 2f
        val cy = height - arcDepth + radius
        val rimY = cy - radius
        val readoutY = rimY + 46f * dp

        drawWheelWithKnockout(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = radius,
            labelInsetDp = 46f,
            readoutX = cx,
            readoutY = readoutY,
            pointAt = { r, a -> cx + r * sin(a) to cy - r * cos(a) }
        )
    }

    // ROTATION_90 landscape CCW: right-edge vertical arc, 0.6× bottom .. 10× top
    private fun drawRightArc(canvas: Canvas) {
        val arcDepth = minOf(156f * dp, width * 0.30f)
        val radius = maxOf(230f * dp, height * 0.78f)
        val cx = width - arcDepth + radius
        val cy = height / 2f
        val rimX = cx - radius
        val readoutX = rimX + 54f * dp

        drawWheelWithKnockout(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = radius,
            labelInsetDp = 52f,
            readoutX = readoutX,
            readoutY = cy,
            pointAt = { r, a -> cx - r * cos(a) to cy - r * sin(a) }
        )
    }

    // ROTATION_270 landscape CW: left-edge vertical arc, 0.6× top .. 10× bottom
    private fun drawLeftArc(canvas: Canvas) {
        val arcDepth = minOf(156f * dp, width * 0.30f)
        val radius = maxOf(230f * dp, height * 0.78f)
        val cx = arcDepth - radius
        val cy = height / 2f
        val rimX = cx + radius
        val readoutX = rimX - 54f * dp

        drawWheelWithKnockout(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = radius,
            labelInsetDp = 52f,
            readoutX = readoutX,
            readoutY = cy,
            pointAt = { r, a -> cx + r * cos(a) to cy + r * sin(a) }
        )
    }

    // ROTATION_180 upside-down: top-edge horizontal arc, 0.6× right .. 10× left
    private fun drawTopArc(canvas: Canvas) {
        val arcDepth = minOf(128f * dp, height * 0.27f)
        val radius = maxOf(250f * dp, width * 0.82f)
        val cx = width / 2f
        val cy = arcDepth - radius
        val rimY = cy + radius
        val readoutY = rimY - 46f * dp

        drawWheelWithKnockout(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = radius,
            labelInsetDp = 46f,
            readoutX = cx,
            readoutY = readoutY,
            pointAt = { r, a -> cx - r * sin(a) to cy + r * cos(a) }
        )
    }

    private inline fun drawWheelWithKnockout(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        labelInsetDp: Float,
        readoutX: Float,
        readoutY: Float,
        pointAt: (r: Float, angle: Float) -> Pair<Float, Float>
    ) {
        // 1. Uniform translucent frosted wheel backdrop & 1px rim directly on main canvas
        canvas.drawCircle(cx, cy, radius, wheelFillPaint)
        canvas.drawCircle(cx, cy, radius, wheelRimPaint)

        // 2. Isolated layer containing ONLY ticks & rotating scale numerals + transparent DST_OUT knockout
        val layerId = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        drawArcTicksAndMarks(canvas, radius, labelInsetDp, pointAt)
        drawTransparentKnockout(canvas, readoutX, readoutY)
        canvas.restoreToCount(layerId)

        // 3. Crisp amber center pointer tick & upright current-zoom readout directly on top
        drawCenterPointerAndReadout(canvas, radius, readoutX, readoutY, pointAt)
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
