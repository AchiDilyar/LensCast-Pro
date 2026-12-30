package com.opencode.multilensipcam

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.Range
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.opencode.multilensipcam.databinding.ActivityMainBinding
import kotlin.math.abs
import kotlin.math.roundToInt

@SuppressLint("ClickableViewAccessibility")
class NativePreviewZoom(
    private val binding: ActivityMainBinding,
    private val dp: (Int) -> Int,
    private val select: (Float) -> Unit,
    private val onDismissOverlay: () -> Boolean = { false }
) {
    private val context = binding.root.context
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val row = binding.zoomContainer
    private val capsuleDrawable = SlidingZoomCapsuleDrawable(context, dp(36).toFloat())
    private val amber = 0xFFFF8A1F.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()
    private val spinInterpolator = DecelerateInterpolator()
    private val zoomInterpolator = DecelerateInterpolator(1.6f)

    private var range: Range<Float>? = null
    private var isFrontFacing = false
    private var activeEdge: DialEdge = DialEdge.BOTTOM
    private var currentStops: List<Float> = emptyList()
    private var controlsVisible = true
    private var ratio = 1f
    private var downX = 0f
    private var downY = 0f
    private var downRatio = 1f
    private var dragging = false
    private var multiTouch = false
    private var evDragging = false
    private var dialOpen = false
    private var zoomAnimator: ValueAnimator? = null
    private var animatingTargetStop: Float? = null
    private var indicatorAnimator: ValueAnimator? = null
    private var indicatorTargetStop: Float? = null
    private var indicatorInitialized = false
    private var isApplyingAnimationFrame = false
    private val detentTracker = ZoomDetentTracker()

    private val dismiss = Runnable { showDial(false) }

    // Two-finger pinch smoothly zooms WITHOUT opening the wheel (updates live merged stop readout).
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            val wasAnimating = zoomAnimator != null || animatingTargetStop != null
            cancelZoomAnimation()
            if (wasAnimating) {
                update(ratio)
            }
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val limits = range ?: return false
            if (limits.upper <= limits.lower) return false
            cancelZoomAnimation()
            onDismissOverlay()
            binding.focusExposureOverlay.hideOverlay()
            select((ratio * detector.scaleFactor).coerceIn(limits.lower, limits.upper))
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    init {
        binding.viewfinder.isMotionEventSplittingEnabled = false
        binding.zoomDial.setOnTouchListener(::touch)
        row.background = capsuleDrawable
        row.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val sizeChanged = (right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)
            if (sizeChanged && indicatorAnimator?.isRunning == true) {
                cancelIndicatorAnimation()
            }
            if (indicatorAnimator?.isRunning != true) {
                snapIndicatorToSelectedButton()
            }
        }
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit

            override fun onViewDetachedFromWindow(v: View) {
                row.removeCallbacks(dismiss)
                cancelZoomAnimation()
                cancelIndicatorAnimation()
            }
        })
    }

    fun setEdge(edge: DialEdge) {
        val changed = activeEdge != edge
        activeEdge = edge
        binding.zoomDial.setEdge(edge)
        if (changed) {
            showDial(false)
            rebuildStopButtons()
            update(ratio)
        }
    }

    fun animateStopsFromDelta(startRot: Float) {
        if (abs(startRot) < 0.5f) return
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            child.animate().cancel()
            child.rotation = startRot
            child.animate()
                .rotation(0f)
                .setDuration(220L)
                .setInterpolator(spinInterpolator)
                .start()
        }
    }

    fun configure(newRange: Range<Float>?, value: Float?, isFrontFacing: Boolean) {
        val cappedRange = newRange?.let { r ->
            val upper = minOf(r.upper, PreviewZoom.MAX_ZOOM_RATIO)
            if (upper >= r.lower) Range(r.lower, upper) else r
        }
        val stopsChanged = cappedRange != range || this.isFrontFacing != isFrontFacing
        if (stopsChanged) {
            cancelZoomAnimation()
            showDial(false)
            range = cappedRange
            this.isFrontFacing = isFrontFacing
            currentStops = cappedRange?.let { PreviewZoom.stops(it.lower, it.upper, isFrontFacing) }.orEmpty()
            if (cappedRange != null && cappedRange.upper > cappedRange.lower) {
                val cappedUpper = minOf(cappedRange.upper, PreviewZoom.MAX_ZOOM_RATIO)
                binding.zoomDial.setLimits(cappedRange.lower, cappedUpper)
                detentTracker.configure(cappedRange.lower, cappedUpper, value ?: ratio)
            } else {
                binding.zoomDial.setLimits(1f, 1f)
                detentTracker.configure(1f, 1f, 1f)
            }
            rebuildStopButtons()
        } else if (!dragging) {
            detentTracker.reset(value ?: 1f)
        }
        update(value ?: 1f)
    }

    private fun rebuildStopButtons() {
        resetIndicator()
        row.removeAllViews()
        if (currentStops.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        // Physical glass ordering matching each DialEdge:
        // BOTTOM: [0.6, 1, 3, 6] L->R
        // RIGHT:  [6, 3, 1, 0.6] T->B
        // LEFT:   [0.6, 1, 3, 6] T->B
        // TOP:    [6, 3, 1, 0.6] L->R
        val orderedStops = when (activeEdge) {
            DialEdge.BOTTOM, DialEdge.LEFT -> currentStops
            DialEdge.RIGHT, DialEdge.TOP -> currentStops.asReversed()
        }
        val vertical = activeEdge == DialEdge.RIGHT || activeEdge == DialEdge.LEFT
        val sizePx = dp(36)
        val gap = dp(1)
        for (stop in orderedStops) {
            val button = TextView(context).apply {
                text = formatCompactZoom(stop, withSuffix = false)
                gravity = Gravity.CENTER
                textSize = 11f
                maxLines = 1
                includeFontPadding = false
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                fontFeatureSettings = "tnum"
                setBackgroundResource(R.drawable.bg_zoom_stop)
                isFocusable = true
                tag = stop
                // Single-tap smoothly glides to the selected stop and NEVER opens ZoomDialView.
                setOnClickListener {
                    val shouldHaptic = PreviewZoom.shouldTriggerStopHaptic(ratio, stop)
                    onDismissOverlay()
                    if (shouldHaptic) {
                        HapticFeedbackHelper.performZoomStopClick(context, this)
                    }
                    animateToStop(stop)
                }
                setOnTouchListener(::touch)
            }
            val lp = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                if (vertical) {
                    topMargin = gap
                    bottomMargin = gap
                } else {
                    marginStart = gap
                    marginEnd = gap
                }
            }
            row.addView(button, lp)
        }
    }

    fun show(visible: Boolean) {
        controlsVisible = visible
        if (!visible) {
            cancelZoomAnimation()
            cancelIndicatorAnimation()
            showDial(false)
        }
        update(ratio)
    }

    fun update(value: Float) {
        if (!isApplyingAnimationFrame) {
            cancelZoomAnimation()
        }
        ratio = value
        renderStopButtons(indicatorDurationMs = PINCH_INDICATOR_DURATION_MS)
        binding.zoomDial.render(ratio, dialOpen)
    }

    private fun renderStopButtons(indicatorDurationMs: Long) {
        val states = resolveButtonDisplay(currentStops, ratio, animatingTargetStop)
        var selectedButton: TextView? = null
        var selectedStop: Float? = null
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as TextView
            val stop = button.tag as Float
            val state = states.firstOrNull { abs(it.stop - stop) < 0.0001f }
            val selected = state?.selected == true
            button.isSelected = selected
            if (selected) {
                selectedButton = button
                selectedStop = stop
                button.text = state?.label ?: formatCompactZoom(ratio, withSuffix = true)
                button.setTextColor(amber)
            } else {
                button.text = state?.label ?: formatCompactZoom(stop, withSuffix = false)
                button.setTextColor(textPrimary)
            }
        }
        // Mutual exclusion: hide stop capsule while the arc dial is expanded.
        val wasVisible = row.visibility == View.VISIBLE
        val showCapsule = controlsVisible && !dialOpen && row.childCount > 0
        row.visibility = if (showCapsule) View.VISIBLE else View.GONE
        syncIndicator(
            selectedButton = selectedButton,
            selectedStop = selectedStop,
            animate = wasVisible && showCapsule,
            durationMs = indicatorDurationMs
        )
    }

    private fun canZoom(): Boolean {
        val limits = range ?: return false
        return limits.upper > limits.lower
    }

    private fun cancelZoomAnimation() {
        animatingTargetStop = null
        val animator = zoomAnimator ?: return
        zoomAnimator = null
        animator.cancel()
    }

    private fun cancelIndicatorAnimation() {
        val animator = indicatorAnimator ?: return
        indicatorAnimator = null
        animator.cancel()
    }

    private fun resetIndicator() {
        cancelIndicatorAnimation()
        indicatorTargetStop = null
        indicatorInitialized = false
        capsuleDrawable.hideIndicator()
        row.invalidate()
    }

    private fun findSelectedButton(): TextView? {
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as? TextView ?: continue
            if (button.isSelected) return button
        }
        return null
    }

    private fun snapIndicatorToSelectedButton() {
        val button = findSelectedButton()
        if (button == null || button.width <= 0 || button.height <= 0) {
            capsuleDrawable.hideIndicator()
            indicatorInitialized = false
            row.invalidate()
            return
        }
        val cx = button.left + button.width / 2f
        val cy = button.top + button.height / 2f
        val diameter = minOf(button.width, button.height).toFloat()
        capsuleDrawable.setIndicator(cx, cy, diameter)
        indicatorTargetStop = button.tag as? Float
        indicatorInitialized = true
        row.invalidate()
    }

    private fun syncIndicator(
        selectedButton: TextView?,
        selectedStop: Float?,
        animate: Boolean,
        durationMs: Long
    ) {
        if (selectedButton == null || selectedStop == null) {
            resetIndicator()
            return
        }
        if (selectedButton.width <= 0 || selectedButton.height <= 0) {
            cancelIndicatorAnimation()
            indicatorTargetStop = selectedStop
            indicatorInitialized = false
            capsuleDrawable.hideIndicator()
            row.invalidate()
            return
        }

        val targetX = selectedButton.left + selectedButton.width / 2f
        val targetY = selectedButton.top + selectedButton.height / 2f
        val diameter = minOf(selectedButton.width, selectedButton.height).toFloat()
        val sameTarget = indicatorTargetStop != null && abs(indicatorTargetStop!! - selectedStop) < 0.0001f

        if (!animate || !indicatorInitialized || !capsuleDrawable.hasPosition()) {
            cancelIndicatorAnimation()
            capsuleDrawable.setIndicator(targetX, targetY, diameter)
            indicatorTargetStop = selectedStop
            indicatorInitialized = true
            row.invalidate()
            return
        }

        if (sameTarget) {
            if (indicatorAnimator?.isRunning != true) {
                capsuleDrawable.setIndicator(targetX, targetY, diameter)
                row.invalidate()
            }
            return
        }

        val startX = capsuleDrawable.indicatorX
        val startY = capsuleDrawable.indicatorY
        cancelIndicatorAnimation()
        indicatorTargetStop = selectedStop

        if (durationMs <= 0L || (abs(targetX - startX) < 0.5f && abs(targetY - startY) < 0.5f)) {
            capsuleDrawable.setIndicator(targetX, targetY, diameter)
            row.invalidate()
            return
        }

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = zoomInterpolator
            addUpdateListener { anim ->
                if (indicatorAnimator !== anim) return@addUpdateListener
                val fraction = anim.animatedValue as Float
                capsuleDrawable.setIndicator(
                    x = startX + (targetX - startX) * fraction,
                    y = startY + (targetY - startY) * fraction,
                    diameter = diameter
                )
                row.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    if (indicatorAnimator === animation) {
                        indicatorAnimator = null
                    }
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (indicatorAnimator === animation) {
                        indicatorAnimator = null
                    }
                }
            })
        }
        indicatorAnimator = animator
        animator.start()
    }

    private fun animateToStop(targetStop: Float) {
        val limits = range
        val clampedTarget = if (limits != null && limits.upper >= limits.lower) {
            targetStop.coerceIn(limits.lower, limits.upper)
        } else {
            targetStop
        }
        val wasAnimating = zoomAnimator != null || animatingTargetStop != null
        cancelZoomAnimation()
        val startRatio = ratio
        if (abs(startRatio - clampedTarget) < 0.005f) {
            if (wasAnimating) {
                select(clampedTarget)
                detentTracker.reset(clampedTarget)
            }
            return
        }
        val durationMs = PreviewZoom.transitionDurationMs(startRatio, clampedTarget)
        if (durationMs <= 0L) {
            select(clampedTarget)
            return
        }
        animatingTargetStop = targetStop
        renderStopButtons(indicatorDurationMs = durationMs)
        var cancelled = false
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = zoomInterpolator
            addUpdateListener { anim ->
                if (cancelled || zoomAnimator !== anim) return@addUpdateListener
                val activeLimits = range
                val fraction = anim.animatedValue as Float
                val interpolated = PreviewZoom.interpolateZoom(startRatio, clampedTarget, fraction)
                val next = if (activeLimits != null && activeLimits.upper >= activeLimits.lower) {
                    interpolated.coerceIn(activeLimits.lower, activeLimits.upper)
                } else {
                    interpolated
                }
                applyAnimatedZoom(next)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    if (zoomAnimator === animation) {
                        zoomAnimator = null
                        animatingTargetStop = null
                    }
                }

                override fun onAnimationEnd(animation: Animator) {
                    val wasActive = zoomAnimator === animation
                    if (wasActive) {
                        zoomAnimator = null
                        animatingTargetStop = null
                    }
                    if (!cancelled && wasActive) {
                        val activeLimits = range
                        val finalTarget = if (activeLimits != null && activeLimits.upper >= activeLimits.lower) {
                            clampedTarget.coerceIn(activeLimits.lower, activeLimits.upper)
                        } else {
                            clampedTarget
                        }
                        applyAnimatedZoom(finalTarget)
                        detentTracker.reset(finalTarget)
                    }
                }
            })
        }
        zoomAnimator = animator
        animator.start()
    }

    private fun applyAnimatedZoom(value: Float) {
        isApplyingAnimationFrame = true
        try {
            select(value)
        } finally {
            isApplyingAnimationFrame = false
        }
    }

    private fun showDial(open: Boolean) {
        row.removeCallbacks(dismiss)
        dialOpen = open && canZoom()
        if (dialOpen) row.postDelayed(dismiss, 1550L)
        update(ratio)
    }

    private fun touch(view: View, event: MotionEvent): Boolean {
        val onViewfinder = view === binding.zoomDial
        val onStopButton = view is TextView
        val limits = range
        val zoomAvailable = limits != null && limits.upper > limits.lower

        // Coordinate focus-box long-press exposure lock before EV drag or zoom gestures.
        if (onViewfinder && !multiTouch && !dragging && !dialOpen) {
            if (binding.focusExposureOverlay.handleLongPressGesture(event)) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    dragging = false
                    multiTouch = false
                    evDragging = false
                }
                return true
            }
        } else if (event.actionMasked == MotionEvent.ACTION_DOWN ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            binding.focusExposureOverlay.cancelPendingLongPress()
        }

        // Coordinate upright vertical EV drag on viewfinder before zoom gestures when focus overlay is visible.
        if (onViewfinder && !multiTouch && !dragging) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                evDragging = false
                if (binding.focusExposureOverlay.isOverlayVisible) {
                    binding.focusExposureOverlay.handleExposureDrag(event)
                }
            } else if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                if (binding.focusExposureOverlay.isOverlayVisible) {
                    binding.focusExposureOverlay.handleExposureDrag(event)
                }
                evDragging = false
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                if (binding.focusExposureOverlay.isOverlayVisible &&
                    binding.focusExposureOverlay.handleExposureDrag(event)
                ) {
                    binding.focusExposureOverlay.cancelPendingLongPress()
                    evDragging = true
                    return true
                }
            } else if (evDragging &&
                (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
            ) {
                binding.focusExposureOverlay.handleExposureDrag(event)
                evDragging = false
                return true
            }
        }

        if (zoomAvailable) {
            pinch.onTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                downRatio = ratio
                detentTracker.reset(downRatio)
                dragging = false
                multiTouch = false
                view.isPressed = onStopButton
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                evDragging = false
                view.isPressed = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!multiTouch && !evDragging && zoomAvailable && (onStopButton || dialOpen)) {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val isVerticalEdge = activeEdge == DialEdge.RIGHT || activeEdge == DialEdge.LEFT
                    val primaryAbs = if (isVerticalEdge) abs(dy) else abs(dx)
                    val crossAbs = if (isVerticalEdge) abs(dx) else abs(dy)
                    val axisMatched = primaryAbs > slop && primaryAbs >= crossAbs

                    if (dragging || axisMatched) {
                        if (!dragging && zoomAnimator != null) {
                            cancelZoomAnimation()
                            downRatio = ratio
                            detentTracker.reset(downRatio)
                        } else {
                            cancelZoomAnimation()
                        }
                        // Physical wheel-rim rolling matching ZoomDialView 1:1 across all 4 edges:
                        // BOTTOM: drag LEFT  -> zoom IN
                        // RIGHT:  drag DOWN  -> zoom IN
                        // LEFT:   drag UP    -> zoom IN
                        // TOP:    drag RIGHT -> zoom IN
                        val deltaPx = when (activeEdge) {
                            DialEdge.BOTTOM -> downX - event.rawX
                            DialEdge.RIGHT -> event.rawY - downY
                            DialEdge.LEFT -> downY - event.rawY
                            DialEdge.TOP -> event.rawX - downX
                        }
                        dragging = true
                        view.isPressed = false
                        onDismissOverlay()
                        binding.focusExposureOverlay.hideOverlay()
                        showDial(true)
                        val deltaDp = deltaPx / context.resources.displayMetrics.density
                        val targetRatio = PreviewZoom.drag(downRatio, deltaDp, limits!!.lower, limits.upper)
                        when (detentTracker.onZoomChanged(targetRatio)) {
                            ZoomHapticEvent.DETENT_TICK ->
                                HapticFeedbackHelper.performZoomDetentTick(context, binding.zoomDial)
                            ZoomHapticEvent.MAX_ZOOM_REACHED ->
                                HapticFeedbackHelper.performZoomMaxStop(context, binding.zoomDial)
                            ZoomHapticEvent.NONE -> Unit
                        }
                        select(targetRatio)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                val wasCleanTap = !multiTouch && !dragging && !evDragging &&
                    event.actionMasked == MotionEvent.ACTION_UP
                if (wasCleanTap) {
                    if (onStopButton) {
                        view.performClick()
                    } else if (onViewfinder) {
                        if (onDismissOverlay()) {
                            // Inline option tray dismissed cleanly.
                        } else if (dialOpen) {
                            showDial(false)
                        } else {
                            binding.focusExposureOverlay.handleSingleTap(event.x, event.y)
                        }
                    }
                } else if (dialOpen) {
                    showDial(true)
                }
                dragging = false
                multiTouch = false
                evDragging = false
            }
        }
        return true
    }

    internal data class ZoomStopButtonState(
        val stop: Float,
        val selected: Boolean,
        val label: String
    )

    private class SlidingZoomCapsuleDrawable(
        context: Context,
        defaultIndicatorDiameterPx: Float
    ) : Drawable() {
        private val strokeWidthPx = context.resources.displayMetrics.density
        private val pillRect = RectF()
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            color = 0x2AFFFFFF
        }
        private val indicatorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ContextCompat.getColor(context, R.color.obsidian_amber_soft)
        }
        private val indicatorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            color = ContextCompat.getColor(context, R.color.obsidian_border_active)
        }
        private val baseBorderAlpha = Color.alpha(borderPaint.color)
        private val baseFillAlpha = Color.alpha(indicatorFillPaint.color)
        private val baseStrokeAlpha = Color.alpha(indicatorStrokePaint.color)

        var indicatorX: Float = Float.NaN
            private set
        var indicatorY: Float = Float.NaN
            private set
        private var indicatorDiameterPx: Float = defaultIndicatorDiameterPx
        private var indicatorVisible: Boolean = false

        fun hasPosition(): Boolean = indicatorVisible && indicatorX.isFinite() && indicatorY.isFinite()

        fun setIndicator(x: Float, y: Float, diameter: Float) {
            indicatorX = x
            indicatorY = y
            indicatorDiameterPx = diameter
            indicatorVisible = true
        }

        fun hideIndicator() {
            indicatorVisible = false
            indicatorX = Float.NaN
            indicatorY = Float.NaN
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val halfStroke = strokeWidthPx / 2f
            pillRect.set(
                b.left + halfStroke,
                b.top + halfStroke,
                b.right - halfStroke,
                b.bottom - halfStroke
            )
            val cornerRadius = minOf(pillRect.width(), pillRect.height()) / 2f
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, borderPaint)

            if (hasPosition() && indicatorDiameterPx > 0f) {
                val radius = (indicatorDiameterPx / 2f - halfStroke).coerceAtLeast(0f)
                canvas.drawCircle(indicatorX, indicatorY, radius, indicatorFillPaint)
                canvas.drawCircle(indicatorX, indicatorY, radius, indicatorStrokePaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            borderPaint.alpha = ((baseBorderAlpha * alpha) / 255).coerceIn(0, 255)
            indicatorFillPaint.alpha = ((baseFillAlpha * alpha) / 255).coerceIn(0, 255)
            indicatorStrokePaint.alpha = ((baseStrokeAlpha * alpha) / 255).coerceIn(0, 255)
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            borderPaint.colorFilter = colorFilter
            indicatorFillPaint.colorFilter = colorFilter
            indicatorStrokePaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val PINCH_INDICATOR_DURATION_MS = 220L

        internal fun activeStopForRatio(stops: List<Float>, ratio: Float): Float? {
            if (stops.isEmpty()) return null
            return stops.lastOrNull { it <= ratio + 0.005f } ?: stops.first()
        }

        internal fun resolveButtonDisplay(
            stops: List<Float>,
            ratio: Float,
            animatingTargetStop: Float?
        ): List<ZoomStopButtonState> {
            val matchedTarget = animatingTargetStop?.takeIf { target ->
                stops.any { abs(it - target) < 0.0001f }
            }
            val displayStop = matchedTarget ?: activeStopForRatio(stops, ratio)
            val lockStaticLabel = matchedTarget != null
            return stops.map { stop ->
                val selected = displayStop != null && abs(stop - displayStop) < 0.0001f
                val label = when {
                    selected && lockStaticLabel -> formatCompactZoom(stop, withSuffix = true)
                    selected -> formatCompactZoom(ratio, withSuffix = true)
                    else -> formatCompactZoom(stop, withSuffix = false)
                }
                ZoomStopButtonState(stop = stop, selected = selected, label = label)
            }
        }

        internal fun formatCompactZoom(value: Float, withSuffix: Boolean): String {
            val tenths = (value * 10f).roundToInt().coerceAtLeast(0)
            val base = if (tenths % 10 == 0) {
                (tenths / 10).toString()
            } else {
                "${tenths / 10}.${tenths % 10}"
            }
            return if (withSuffix) "${base}×" else base
        }
    }
}
