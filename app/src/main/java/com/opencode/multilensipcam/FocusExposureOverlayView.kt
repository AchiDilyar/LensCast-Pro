package com.opencode.multilensipcam

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.Range
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Flagship camera tap-to-focus reticle and right-side vertical EV compensation rail.
 * Operates in natural upright system coordinates across all 4 OS orientations under `fullSensor`.
 */
class FocusExposureOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onTapToFocus: ((normalizedX: Float, normalizedY: Float) -> Unit)? = null
    var onExposureChanged: ((exposureIndex: Int) -> Unit)? = null

    val isOverlayVisible: Boolean
        get() = overlayVisible && overlayAlpha > 0.01f

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val amber = 0xFFFF8A1F.toInt()
    private val railIdleColor = 0x70FFFFFF
    private val badgeBgColor = 0xD016161A.toInt()
    private val badgeBorderColor = 0x66FF8A1F
    private val shadowColor = 0x55000000

    private val boxSizePx = 64f * dp
    private val boxHalfPx = boxSizePx / 2f
    private val boxRadiusPx = 6f * dp
    private val tickLenPx = 5f * dp
    private val railHeightPx = 120f * dp
    private val railOffsetPx = 22f * dp
    private val sunRadiusPx = 4.2f * dp
    private val sunRayInnerPx = 6.2f * dp
    private val sunRayOuterPx = 8.4f * dp

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * dp
        strokeCap = Paint.Cap.ROUND
        color = amber
    }

    private val shadowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * dp
        strokeCap = Paint.Cap.ROUND
        color = shadowColor
    }

    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dp
        strokeCap = Paint.Cap.ROUND
    }

    private val sunFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = amber
    }

    private val sunBackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x99000000.toInt()
    }

    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = badgeBgColor
    }

    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = badgeBorderColor
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = amber
        textSize = 11.5f * dp
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    private val rectF = RectF()
    private val badgeRectF = RectF()

    private var exposureRange: Range<Int>? = null
    private var exposureStep: Float = 0.33333334f
    private var currentExposure: Int = 0

    private var focusX = 0f
    private var focusY = 0f
    private var overlayVisible = false
    private var overlayAlpha = 0f
    private var boxScale = 1f

    private var scaleAnimator: ValueAnimator? = null
    private var fadeAnimator: ValueAnimator? = null

    private var evCandidate = false
    private var evDragging = false
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragStartExposure = 0

    private val autoHideRunnable = Runnable { fadeOutOverlay() }

    fun configureExposure(range: Range<Int>?, step: Float, current: Int) {
        exposureRange = range?.takeIf { it.upper > it.lower }
        exposureStep = if (step > 0f) step else 0.33333334f
        currentExposure = exposureRange?.let { current.coerceIn(it.lower, it.upper) } ?: 0
        if (overlayVisible) invalidate()
    }

    /** Retained as a no-op under true OS-level fullSensor rotation. */
    fun setLabelRotation(@Suppress("UNUSED_PARAMETER") degrees: Float) = Unit

    fun showFocusAt(viewX: Float, viewY: Float) {
        if (width <= 0 || height <= 0) return
        val margin = boxHalfPx + 10f * dp
        focusX = viewX.coerceIn(margin, (width - margin).coerceAtLeast(margin))
        focusY = viewY.coerceIn(margin, (height - margin).coerceAtLeast(margin))

        cancelAnimators()
        removeCallbacks(autoHideRunnable)

        overlayVisible = true
        overlayAlpha = 1f
        boxScale = 1.28f

        scaleAnimator = ValueAnimator.ofFloat(1.28f, 1.0f).apply {
            duration = 240L
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener {
                boxScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
        scheduleAutoHide()
    }

    fun hideOverlay() {
        removeCallbacks(autoHideRunnable)
        cancelAnimators()
        evCandidate = false
        evDragging = false
        overlayVisible = false
        overlayAlpha = 0f
        invalidate()
    }

    fun handleSingleTap(x: Float, y: Float) {
        if (width <= 0 || height <= 0) return
        val clampedX = x.coerceIn(0f, width.toFloat())
        val clampedY = y.coerceIn(0f, height.toFloat())
        showFocusAt(clampedX, clampedY)
        onTapToFocus?.invoke(
            (clampedX / width.toFloat()).coerceIn(0f, 1f),
            (clampedY / height.toFloat()).coerceIn(0f, 1f)
        )
    }

    /**
     * Coordinates vertical exposure dragging without stealing single-taps or multi-touch pinch zoom.
     */
    fun handleExposureDrag(event: MotionEvent): Boolean {
        val range = exposureRange ?: return false
        if (!overlayVisible || overlayAlpha < 0.05f) {
            evCandidate = false
            evDragging = false
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                evDragging = false
                evCandidate = isPointInEvHitZone(event.x, event.y)
                if (evCandidate) {
                    dragStartX = event.x
                    dragStartY = event.y
                    dragStartExposure = currentExposure
                }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                evCandidate = false
                if (evDragging) {
                    evDragging = false
                    scheduleAutoHide()
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!evCandidate || event.pointerCount > 1) return false
                val dx = event.x - dragStartX
                val dy = event.y - dragStartY
                if (!evDragging) {
                    if (abs(dy) > touchSlop && abs(dy) >= abs(dx) * 0.9f) {
                        evDragging = true
                        removeCallbacks(autoHideRunnable)
                        fadeAnimator?.cancel()
                        overlayAlpha = 1f
                    } else {
                        return false
                    }
                }
                val span = (range.upper - range.lower).coerceAtLeast(1)
                val deltaNormalized = -dy / railHeightPx
                val targetIndex = (dragStartExposure + deltaNormalized * span)
                    .roundToInt()
                    .coerceIn(range.lower, range.upper)
                if (targetIndex != currentExposure) {
                    currentExposure = targetIndex
                    onExposureChanged?.invoke(currentExposure)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = evDragging
                evCandidate = false
                evDragging = false
                if (wasDragging) {
                    scheduleAutoHide()
                    invalidate()
                    return true
                }
                return false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onDetachedFromWindow() {
        removeCallbacks(autoHideRunnable)
        cancelAnimators()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!overlayVisible || overlayAlpha <= 0.01f) return

        val masterAlpha = (overlayAlpha * 255f).roundToInt().coerceIn(0, 255)

        // 1. Focus square with spring scale
        canvas.save()
        canvas.scale(boxScale, boxScale, focusX, focusY)
        rectF.set(
            focusX - boxHalfPx,
            focusY - boxHalfPx,
            focusX + boxHalfPx,
            focusY + boxHalfPx
        )

        shadowStrokePaint.alpha = (masterAlpha * 0.35f).roundToInt()
        canvas.drawRoundRect(rectF, boxRadiusPx, boxRadiusPx, shadowStrokePaint)

        boxPaint.alpha = masterAlpha
        canvas.drawRoundRect(rectF, boxRadiusPx, boxRadiusPx, boxPaint)

        canvas.drawLine(focusX, rectF.top, focusX, rectF.top + tickLenPx, boxPaint)
        canvas.drawLine(focusX, rectF.bottom, focusX, rectF.bottom - tickLenPx, boxPaint)
        canvas.drawLine(rectF.left, focusY, rectF.left + tickLenPx, focusY, boxPaint)
        canvas.drawLine(rectF.right, focusY, rectF.right - tickLenPx, focusY, boxPaint)
        canvas.restore()

        // 2. Vertical EV slider on right side (auto-flips to left if near right edge)
        val range = exposureRange ?: return
        val railX = computeRailX()
        val railTop = computeRailTop()
        val railBottom = railTop + railHeightPx

        val span = (range.upper - range.lower).toFloat().coerceAtLeast(1f)
        val normalized = ((currentExposure - range.lower) / span).coerceIn(0f, 1f)
        val thumbY = railBottom - normalized * railHeightPx
        val zeroNormalized = ((0 - range.lower) / span).coerceIn(0f, 1f)
        val zeroY = railBottom - zeroNormalized * railHeightPx

        val gapHalf = 11f * dp
        railPaint.color = railIdleColor
        railPaint.alpha = (masterAlpha * 0.48f).roundToInt()
        if (thumbY - gapHalf > railTop) {
            canvas.drawLine(railX, railTop, railX, thumbY - gapHalf, railPaint)
        }
        if (thumbY + gapHalf < railBottom) {
            canvas.drawLine(railX, thumbY + gapHalf, railX, railBottom, railPaint)
        }

        if (abs(thumbY - zeroY) > gapHalf) {
            railPaint.color = amber
            railPaint.alpha = (masterAlpha * 0.85f).roundToInt()
            if (thumbY < zeroY) {
                canvas.drawLine(railX, thumbY + gapHalf, railX, zeroY, railPaint)
            } else {
                canvas.drawLine(railX, zeroY, railX, thumbY - gapHalf, railPaint)
            }
        }

        if (abs(thumbY - zeroY) > gapHalf + 2f * dp) {
            railPaint.color = Color.WHITE
            railPaint.alpha = (masterAlpha * 0.65f).roundToInt()
            canvas.drawLine(railX - 3f * dp, zeroY, railX + 3f * dp, zeroY, railPaint)
        }

        drawSunThumb(canvas, railX, thumbY, masterAlpha)

        if (evDragging || currentExposure != 0) {
            drawEvBadge(canvas, masterAlpha)
        }
    }

    private fun drawSunThumb(canvas: Canvas, cx: Float, cy: Float, masterAlpha: Int) {
        sunBackPaint.alpha = (masterAlpha * 0.45f).roundToInt()
        canvas.drawCircle(cx, cy, sunRayOuterPx + 2.5f * dp, sunBackPaint)

        sunFillPaint.alpha = masterAlpha
        canvas.drawCircle(cx, cy, sunRadiusPx, sunFillPaint)

        railPaint.color = amber
        railPaint.alpha = masterAlpha
        val savedWidth = railPaint.strokeWidth
        railPaint.strokeWidth = 1.4f * dp
        for (i in 0 until 8) {
            val angle = i * (Math.PI / 4.0)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            canvas.drawLine(
                cx + sunRayInnerPx * cosA,
                cy + sunRayInnerPx * sinA,
                cx + sunRayOuterPx * cosA,
                cy + sunRayOuterPx * sinA,
                railPaint
            )
        }
        railPaint.strokeWidth = savedWidth
    }

    private fun drawEvBadge(canvas: Canvas, masterAlpha: Int) {
        val evValue = currentExposure * exposureStep
        val formatted = when {
            abs(evValue) < 0.05f -> "0.0 EV"
            evValue > 0f -> String.format(Locale.US, "+%.1f EV", evValue)
            else -> String.format(Locale.US, "%.1f EV", evValue)
        }
        val textWidth = badgeTextPaint.measureText(formatted)
        val badgeW = textWidth + 16f * dp
        val badgeH = 22f * dp
        val aboveY = focusY - boxHalfPx - 10f * dp - badgeH / 2f
        val belowY = focusY + boxHalfPx + 10f * dp + badgeH / 2f
        val centerY = if (aboveY - badgeH / 2f > 10f * dp) aboveY else belowY
        val centerX = focusX.coerceIn(badgeW / 2f + 10f * dp, width - badgeW / 2f - 10f * dp)

        badgeRectF.set(
            centerX - badgeW / 2f,
            centerY - badgeH / 2f,
            centerX + badgeW / 2f,
            centerY + badgeH / 2f
        )
        badgeFillPaint.alpha = (masterAlpha * 0.85f).roundToInt()
        badgeStrokePaint.alpha = (masterAlpha * 0.55f).roundToInt()
        badgeTextPaint.alpha = masterAlpha

        canvas.drawRoundRect(badgeRectF, badgeH / 2f, badgeH / 2f, badgeFillPaint)
        canvas.drawRoundRect(badgeRectF, badgeH / 2f, badgeH / 2f, badgeStrokePaint)
        val baseline = centerY - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
        canvas.drawText(formatted, centerX, baseline, badgeTextPaint)
    }

    private fun computeRailX(): Float {
        val rightCandidate = focusX + boxHalfPx + railOffsetPx
        val flipThreshold = width - 22f * dp
        return if (rightCandidate > flipThreshold) {
            (focusX - boxHalfPx - railOffsetPx).coerceAtLeast(18f * dp)
        } else {
            rightCandidate
        }
    }

    private fun computeRailTop(): Float {
        val minTop = 18f * dp
        val maxTop = (height - railHeightPx - 18f * dp).coerceAtLeast(minTop)
        return (focusY - railHeightPx / 2f).coerceIn(minTop, maxTop)
    }

    private fun isPointInEvHitZone(x: Float, y: Float): Boolean {
        val railX = computeRailX()
        val railTop = computeRailTop()
        val railBottom = railTop + railHeightPx
        val horizPad = 44f * dp
        val vertPad = 32f * dp
        return abs(x - railX) <= horizPad && y in (railTop - vertPad)..(railBottom + vertPad)
    }

    private fun scheduleAutoHide() {
        removeCallbacks(autoHideRunnable)
        postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS)
    }

    private fun fadeOutOverlay() {
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(overlayAlpha, 0f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                overlayAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (overlayAlpha <= 0.01f) {
                        overlayVisible = false
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    private fun cancelAnimators() {
        scaleAnimator?.cancel()
        scaleAnimator = null
        fadeAnimator?.cancel()
        fadeAnimator = null
    }

    private companion object {
        const val AUTO_HIDE_DELAY_MS = 3000L
    }
}
