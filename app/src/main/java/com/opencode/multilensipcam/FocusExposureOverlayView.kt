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
import android.os.Build
import android.util.AttributeSet
import android.util.Range
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class FocusExposureTransition(
    val overlayVisible: Boolean,
    val exposureLocked: Boolean,
    val currentExposure: Int,
    val exposureChanged: Boolean = false,
    val lockChanged: Boolean = false,
    val shouldScheduleAutoHide: Boolean = false,
    val shouldSettleLockedAlpha: Boolean = false
)

/**
 * Pure Kotlin state machine for focus reticle visibility, AE lock/unlock, and exposure restoration.
 */
internal class FocusExposureStateMachine {
    var overlayVisible: Boolean = false
        private set
    var exposureLocked: Boolean = false
        private set
    var currentExposure: Int = 0
        private set

    private var minExposure: Int = 0
    private var maxExposure: Int = 0
    private var hasRange: Boolean = false

    val hasExposureRange: Boolean
        get() = hasRange

    fun baselineExposure(): Int {
        return if (hasRange) 0.coerceIn(minExposure, maxExposure) else 0
    }

    fun configureExposure(min: Int?, max: Int?, current: Int) {
        if (min != null && max != null && max > min) {
            minExposure = min
            maxExposure = max
            hasRange = true
            currentExposure = current.coerceIn(min, max)
        } else {
            minExposure = 0
            maxExposure = 0
            hasRange = false
            currentExposure = 0
        }
    }

    fun onSingleTap(): FocusExposureTransition {
        val wasLocked = exposureLocked
        exposureLocked = false

        val baseline = baselineExposure()
        val exposureChanged = currentExposure != baseline
        currentExposure = baseline

        overlayVisible = true
        return FocusExposureTransition(
            overlayVisible = overlayVisible,
            exposureLocked = exposureLocked,
            currentExposure = currentExposure,
            exposureChanged = exposureChanged,
            lockChanged = wasLocked,
            shouldScheduleAutoHide = true,
            shouldSettleLockedAlpha = false
        )
    }

    fun onLongPressFocusBox(): FocusExposureTransition {
        if (!overlayVisible) {
            return FocusExposureTransition(
                overlayVisible = false,
                exposureLocked = exposureLocked,
                currentExposure = currentExposure
            )
        }
        val lockChanged = !exposureLocked
        exposureLocked = true
        return FocusExposureTransition(
            overlayVisible = true,
            exposureLocked = true,
            currentExposure = currentExposure,
            exposureChanged = false,
            lockChanged = lockChanged,
            shouldScheduleAutoHide = false,
            shouldSettleLockedAlpha = true
        )
    }

    fun onExposureDragChanged(targetExposure: Int): FocusExposureTransition {
        if (!overlayVisible || !hasRange) {
            return FocusExposureTransition(
                overlayVisible = overlayVisible,
                exposureLocked = exposureLocked,
                currentExposure = currentExposure
            )
        }
        val clamped = targetExposure.coerceIn(minExposure, maxExposure)
        val changed = clamped != currentExposure
        currentExposure = clamped
        return FocusExposureTransition(
            overlayVisible = overlayVisible,
            exposureLocked = exposureLocked,
            currentExposure = currentExposure,
            exposureChanged = changed,
            lockChanged = false,
            shouldScheduleAutoHide = false,
            shouldSettleLockedAlpha = false
        )
    }

    fun onExposureDragEnded(): FocusExposureTransition {
        if (!overlayVisible) {
            return FocusExposureTransition(
                overlayVisible = false,
                exposureLocked = exposureLocked,
                currentExposure = currentExposure
            )
        }
        return FocusExposureTransition(
            overlayVisible = true,
            exposureLocked = exposureLocked,
            currentExposure = currentExposure,
            exposureChanged = false,
            lockChanged = false,
            shouldScheduleAutoHide = !exposureLocked,
            shouldSettleLockedAlpha = exposureLocked
        )
    }

    fun onAutoHide(): FocusExposureTransition {
        if (exposureLocked) {
            return FocusExposureTransition(
                overlayVisible = overlayVisible,
                exposureLocked = true,
                currentExposure = currentExposure,
                shouldScheduleAutoHide = false,
                shouldSettleLockedAlpha = false
            )
        }
        // Keep currentExposure intact so a subsequent tap restores exposure back to baseline (0).
        overlayVisible = false
        return FocusExposureTransition(
            overlayVisible = false,
            exposureLocked = false,
            currentExposure = currentExposure
        )
    }

    fun onHideOverlay(force: Boolean): FocusExposureTransition {
        if (!force && exposureLocked) {
            return FocusExposureTransition(
                overlayVisible = overlayVisible,
                exposureLocked = true,
                currentExposure = currentExposure,
                lockChanged = false,
                shouldSettleLockedAlpha = overlayVisible
            )
        }
        val wasLocked = exposureLocked
        exposureLocked = false
        overlayVisible = false
        return FocusExposureTransition(
            overlayVisible = false,
            exposureLocked = false,
            currentExposure = currentExposure,
            exposureChanged = false,
            lockChanged = wasLocked
        )
    }
}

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
    var onExposureLockChanged: ((locked: Boolean) -> Unit)? = null

    private val stateMachine = FocusExposureStateMachine()

    val isOverlayVisible: Boolean
        get() = stateMachine.overlayVisible && overlayAlpha > 0.01f

    val isExposureLocked: Boolean
        get() = stateMachine.exposureLocked

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()

    private val amber = 0xFFFF8A1F.toInt()
    private val lockedHighlightAmber = 0xFFFFC145.toInt()
    private val railIdleColor = 0x70FFFFFF
    private val badgeBgColor = 0xD016161A.toInt()
    private val badgeBorderColor = 0x66FF8A1F
    private val shadowColor = 0x55000000

    private val boxSizePx = 64f * dp
    private val boxHalfPx = boxSizePx / 2f
    private val boxRadiusPx = 6f * dp
    private val boxHitPadPx = 10f * dp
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

    private val lockedInnerBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        strokeCap = Paint.Cap.ROUND
        color = lockedHighlightAmber
    }

    private val lockedGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.0f * dp
        strokeCap = Paint.Cap.ROUND
        color = lockedHighlightAmber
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
    private val innerRectF = RectF()
    private val badgeRectF = RectF()

    private var exposureRange: Range<Int>? = null
    private var exposureStep: Float = 0.33333334f

    private var focusX = 0f
    private var focusY = 0f
    private var overlayAlpha = 0f
    private var boxScale = 1f

    private var scaleAnimator: ValueAnimator? = null
    private var fadeAnimator: ValueAnimator? = null
    private var animatingToLockedAlpha = false

    private var evCandidate = false
    private var evDragging = false
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragStartExposure = 0

    private var longPressPending = false
    private var longPressConsumed = false
    private var longPressDownX = 0f
    private var longPressDownY = 0f

    private val autoHideRunnable = Runnable { fadeOutOverlay() }
    private val settleLockedAlphaRunnable = Runnable { animateToLockedAlpha() }
    private val longPressRunnable = Runnable { onLongPressTriggered() }

    fun configureExposure(range: Range<Int>?, step: Float, current: Int) {
        val validRange = range?.takeIf { it.upper > it.lower }
        exposureRange = validRange
        exposureStep = if (step > 0f) step else 0.33333334f
        stateMachine.configureExposure(validRange?.lower, validRange?.upper, current)
        if (stateMachine.overlayVisible) invalidate()
    }

    /** Retained as a no-op under true OS-level fullSensor rotation. */
    fun setLabelRotation(@Suppress("UNUSED_PARAMETER") degrees: Float) = Unit

    fun showFocusAt(viewX: Float, viewY: Float) {
        if (width <= 0 || height <= 0) return
        val margin = boxHalfPx + 10f * dp
        focusX = viewX.coerceIn(margin, (width - margin).coerceAtLeast(margin))
        focusY = viewY.coerceIn(margin, (height - margin).coerceAtLeast(margin))

        cancelPendingLongPress()
        cancelAnimators()
        removeCallbacks(autoHideRunnable)
        removeCallbacks(settleLockedAlphaRunnable)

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
        if (!stateMachine.exposureLocked) {
            scheduleAutoHide()
        }
    }

    fun hideOverlay(force: Boolean = false) {
        cancelPendingLongPress()
        evCandidate = false
        val wasDragging = evDragging
        evDragging = false

        val transition = stateMachine.onHideOverlay(force)
        if (!force && transition.exposureLocked) {
            if ((wasDragging || overlayAlpha > LOCKED_ALPHA + 0.01f) && !animatingToLockedAlpha) {
                scheduleSettleLockedAlpha(delayMs = 0L)
            }
            invalidate()
            return
        }

        removeCallbacks(autoHideRunnable)
        removeCallbacks(settleLockedAlphaRunnable)
        cancelAnimators()
        overlayAlpha = 0f
        if (transition.lockChanged) {
            onExposureLockChanged?.invoke(false)
        }
        invalidate()
    }

    fun clearLockAndHide() {
        hideOverlay(force = true)
    }

    fun handleSingleTap(x: Float, y: Float) {
        if (width <= 0 || height <= 0) return
        val clampedX = x.coerceIn(0f, width.toFloat())
        val clampedY = y.coerceIn(0f, height.toFloat())

        val transition = stateMachine.onSingleTap()
        if (transition.lockChanged) {
            onExposureLockChanged?.invoke(false)
        }
        if (transition.exposureChanged) {
            onExposureChanged?.invoke(transition.currentExposure)
        }

        showFocusAt(clampedX, clampedY)
        onTapToFocus?.invoke(
            (clampedX / width.toFloat()).coerceIn(0f, 1f),
            (clampedY / height.toFloat()).coerceIn(0f, 1f)
        )
    }

    /**
     * Tracks a long press inside the currently visible focus box to lock exposure gain.
     * Returns true once the long press triggers so callers consume the rest of the gesture
     * without firing single-tap or EV drag on finger lift.
     */
    fun handleLongPressGesture(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingLongPress()
                longPressConsumed = false
                if (stateMachine.overlayVisible && overlayAlpha > 0.05f && isPointInFocusBoxHitZone(event.x, event.y)) {
                    longPressPending = true
                    longPressDownX = event.x
                    longPressDownY = event.y
                    // Pause auto-hide while the user is holding the focus box.
                    if (!stateMachine.exposureLocked) {
                        removeCallbacks(autoHideRunnable)
                        fadeAnimator?.cancel()
                        overlayAlpha = 1f
                        invalidate()
                    }
                    postDelayed(longPressRunnable, longPressTimeoutMs)
                }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val hadPending = longPressPending
                cancelPendingLongPress()
                longPressConsumed = false
                if (hadPending && stateMachine.overlayVisible && !stateMachine.exposureLocked) {
                    scheduleAutoHide()
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressConsumed) return true
                if (longPressPending) {
                    if (event.pointerCount > 1 ||
                        hypot(event.x - longPressDownX, event.y - longPressDownY) > touchSlop
                    ) {
                        cancelPendingLongPress()
                        if (stateMachine.overlayVisible && !stateMachine.exposureLocked && !evDragging) {
                            scheduleAutoHide()
                        }
                    }
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasConsumed = longPressConsumed
                val hadPending = longPressPending
                cancelPendingLongPress()
                longPressConsumed = false
                if (wasConsumed) return true
                if (hadPending &&
                    stateMachine.overlayVisible &&
                    !stateMachine.exposureLocked
                ) {
                    scheduleAutoHide()
                }
                return false
            }
        }
        return false
    }

    fun cancelPendingLongPress() {
        longPressPending = false
        removeCallbacks(longPressRunnable)
    }

    /**
     * Coordinates vertical exposure dragging without stealing single-taps or multi-touch pinch zoom.
     */
    fun handleExposureDrag(event: MotionEvent): Boolean {
        val range = exposureRange ?: return false
        if (!stateMachine.overlayVisible || overlayAlpha < 0.05f) {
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
                    dragStartExposure = stateMachine.currentExposure
                }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                evCandidate = false
                if (evDragging) {
                    evDragging = false
                    val transition = stateMachine.onExposureDragEnded()
                    if (transition.shouldScheduleAutoHide) {
                        scheduleAutoHide()
                    } else if (transition.shouldSettleLockedAlpha) {
                        scheduleSettleLockedAlpha(LOCKED_DRAG_SETTLE_DELAY_MS)
                    }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!evCandidate || event.pointerCount > 1) return false
                val dx = event.x - dragStartX
                val dy = event.y - dragStartY
                if (!evDragging) {
                    if (abs(dy) > touchSlop && abs(dy) >= abs(dx) * 0.9f) {
                        cancelPendingLongPress()
                        evDragging = true
                        removeCallbacks(autoHideRunnable)
                        removeCallbacks(settleLockedAlphaRunnable)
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
                val transition = stateMachine.onExposureDragChanged(targetIndex)
                if (transition.exposureChanged) {
                    onExposureChanged?.invoke(transition.currentExposure)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = evDragging
                evCandidate = false
                evDragging = false
                if (wasDragging) {
                    val transition = stateMachine.onExposureDragEnded()
                    if (transition.shouldScheduleAutoHide) {
                        scheduleAutoHide()
                    } else if (transition.shouldSettleLockedAlpha) {
                        scheduleSettleLockedAlpha(LOCKED_DRAG_SETTLE_DELAY_MS)
                    }
                    invalidate()
                    return true
                }
                return false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (stateMachine.overlayVisible && w > 0 && h > 0) {
            val margin = boxHalfPx + 10f * dp
            focusX = focusX.coerceIn(margin, (w - margin).coerceAtLeast(margin))
            focusY = focusY.coerceIn(margin, (h - margin).coerceAtLeast(margin))
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        removeCallbacks(autoHideRunnable)
        removeCallbacks(settleLockedAlphaRunnable)
        cancelAnimators()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!stateMachine.overlayVisible || overlayAlpha <= 0.01f) return

        val masterAlpha = (overlayAlpha * 255f).roundToInt().coerceIn(0, 255)
        val locked = stateMachine.exposureLocked
        val activeColor = if (locked) lockedHighlightAmber else amber

        // 1. Focus square with spring/lock-pulse scale
        canvas.save()
        canvas.scale(boxScale, boxScale, focusX, focusY)
        rectF.set(
            focusX - boxHalfPx,
            focusY - boxHalfPx,
            focusX + boxHalfPx,
            focusY + boxHalfPx
        )

        if (locked) {
            lockedGlowPaint.alpha = (masterAlpha * 0.28f).roundToInt()
            canvas.drawRoundRect(rectF, boxRadiusPx, boxRadiusPx, lockedGlowPaint)
        } else {
            shadowStrokePaint.alpha = (masterAlpha * 0.35f).roundToInt()
            canvas.drawRoundRect(rectF, boxRadiusPx, boxRadiusPx, shadowStrokePaint)
        }

        boxPaint.color = activeColor
        boxPaint.strokeWidth = if (locked) 2.3f * dp else 1.6f * dp
        boxPaint.alpha = masterAlpha
        canvas.drawRoundRect(rectF, boxRadiusPx, boxRadiusPx, boxPaint)

        if (locked) {
            val inset = 3.8f * dp
            innerRectF.set(
                rectF.left + inset,
                rectF.top + inset,
                rectF.right - inset,
                rectF.bottom - inset
            )
            lockedInnerBoxPaint.alpha = (masterAlpha * 0.72f).roundToInt()
            canvas.drawRoundRect(
                innerRectF,
                (boxRadiusPx - 2f * dp).coerceAtLeast(1f * dp),
                (boxRadiusPx - 2f * dp).coerceAtLeast(1f * dp),
                lockedInnerBoxPaint
            )
        }

        canvas.drawLine(focusX, rectF.top, focusX, rectF.top + tickLenPx, boxPaint)
        canvas.drawLine(focusX, rectF.bottom, focusX, rectF.bottom - tickLenPx, boxPaint)
        canvas.drawLine(rectF.left, focusY, rectF.left + tickLenPx, focusY, boxPaint)
        canvas.drawLine(rectF.right, focusY, rectF.right - tickLenPx, focusY, boxPaint)
        canvas.restore()

        // 2. Vertical EV slider on right side (auto-flips to left if near right edge)
        val range = exposureRange ?: return
        val currentExposure = stateMachine.currentExposure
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
            railPaint.color = activeColor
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

        drawSunThumb(canvas, railX, thumbY, masterAlpha, activeColor)

        if (evDragging || currentExposure != 0) {
            drawEvBadge(canvas, masterAlpha, activeColor)
        }
    }

    private fun drawSunThumb(canvas: Canvas, cx: Float, cy: Float, masterAlpha: Int, sunColor: Int) {
        sunFillPaint.color = sunColor
        sunFillPaint.alpha = masterAlpha
        canvas.drawCircle(cx, cy, sunRadiusPx, sunFillPaint)

        railPaint.color = sunColor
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

    private fun drawEvBadge(canvas: Canvas, masterAlpha: Int, accentColor: Int) {
        val evValue = stateMachine.currentExposure * exposureStep
        val formatted = when {
            abs(evValue) < 0.05f -> "0.0 EV"
            evValue > 0f -> String.format(Locale.US, "+%.1f EV", evValue)
            else -> String.format(Locale.US, "%.1f EV", evValue)
        }
        badgeTextPaint.color = accentColor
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
        badgeStrokePaint.color = accentColor
        badgeStrokePaint.alpha = (masterAlpha * 0.55f).roundToInt()
        badgeTextPaint.alpha = masterAlpha

        canvas.drawRoundRect(badgeRectF, badgeH / 2f, badgeH / 2f, badgeFillPaint)
        canvas.drawRoundRect(badgeRectF, badgeH / 2f, badgeH / 2f, badgeStrokePaint)
        val baseline = centerY - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
        canvas.drawText(formatted, centerX, baseline, badgeTextPaint)
    }

    private fun onLongPressTriggered() {
        longPressPending = false
        if (!stateMachine.overlayVisible) return

        longPressConsumed = true
        evCandidate = false
        evDragging = false

        val transition = stateMachine.onLongPressFocusBox()
        removeCallbacks(autoHideRunnable)
        removeCallbacks(settleLockedAlphaRunnable)
        cancelAnimators()

        performLockHapticFeedback()

        if (transition.lockChanged) {
            onExposureLockChanged?.invoke(true)
        }

        overlayAlpha = 1f
        scaleAnimator = ValueAnimator.ofFloat(1.0f, 1.15f, 1.0f).apply {
            duration = LOCK_PULSE_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                boxScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
        if (transition.shouldSettleLockedAlpha) {
            scheduleSettleLockedAlpha(LOCK_SETTLE_DELAY_MS)
        }
    }

    private fun performLockHapticFeedback() {
        val feedbackConstant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        if (!performHapticFeedback(feedbackConstant)) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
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

    private fun isPointInFocusBoxHitZone(x: Float, y: Float): Boolean {
        val halfHit = boxHalfPx + boxHitPadPx
        return abs(x - focusX) <= halfHit && abs(y - focusY) <= halfHit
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
        if (stateMachine.exposureLocked) return
        removeCallbacks(autoHideRunnable)
        postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS)
    }

    private fun scheduleSettleLockedAlpha(delayMs: Long) {
        if (!stateMachine.exposureLocked) return
        removeCallbacks(settleLockedAlphaRunnable)
        if (delayMs <= 0L) {
            animateToLockedAlpha()
        } else {
            postDelayed(settleLockedAlphaRunnable, delayMs)
        }
    }

    private fun animateToLockedAlpha() {
        if (!stateMachine.overlayVisible || !stateMachine.exposureLocked || evDragging) return
        fadeAnimator?.cancel()
        animatingToLockedAlpha = true
        fadeAnimator = ValueAnimator.ofFloat(overlayAlpha, LOCKED_ALPHA).apply {
            duration = LOCK_FADE_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                overlayAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animatingToLockedAlpha = false
                }

                override fun onAnimationCancel(animation: Animator) {
                    animatingToLockedAlpha = false
                }
            })
            start()
        }
    }

    private fun fadeOutOverlay() {
        if (stateMachine.exposureLocked) return
        fadeAnimator?.cancel()
        animatingToLockedAlpha = false
        fadeAnimator = ValueAnimator.ofFloat(overlayAlpha, 0f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                overlayAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!stateMachine.exposureLocked && overlayAlpha <= 0.01f) {
                        stateMachine.onAutoHide()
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
        animatingToLockedAlpha = false
    }

    private companion object {
        const val AUTO_HIDE_DELAY_MS = 3000L
        const val LOCKED_ALPHA = 0.52f
        const val LOCK_PULSE_DURATION_MS = 280L
        const val LOCK_SETTLE_DELAY_MS = 320L
        const val LOCKED_DRAG_SETTLE_DELAY_MS = 240L
        const val LOCK_FADE_DURATION_MS = 300L
    }
}
