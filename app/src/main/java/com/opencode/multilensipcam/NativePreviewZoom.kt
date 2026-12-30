package com.opencode.multilensipcam

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.util.Range
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.opencode.multilensipcam.databinding.ActivityMainBinding
import java.util.Locale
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
    private val amber = 0xFFFF8A1F.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()
    private val spinInterpolator = DecelerateInterpolator()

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
    private val detentTracker = ZoomDetentTracker()

    private val dismiss = Runnable { showDial(false) }

    // Two-finger pinch smoothly zooms WITHOUT opening the wheel (updates live merged stop readout).
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val limits = range ?: return false
            if (limits.upper <= limits.lower) return false
            onDismissOverlay()
            binding.focusExposureOverlay.hideOverlay()
            select((ratio * detector.scaleFactor).coerceIn(limits.lower, limits.upper))
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    init {
        binding.viewfinder.isMotionEventSplittingEnabled = false
        binding.zoomDial.setOnTouchListener(::touch)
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
                // Single-tap ALWAYS snaps cleanly to stop and NEVER opens ZoomDialView.
                setOnClickListener {
                    val shouldHaptic = PreviewZoom.shouldTriggerStopHaptic(ratio, stop)
                    onDismissOverlay()
                    if (shouldHaptic) {
                        HapticFeedbackHelper.performZoomStopClick(context, this)
                    }
                    select(stop)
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
        if (!visible) showDial(false)
        update(ratio)
    }

    fun update(value: Float) {
        ratio = value
        val activeStop = activeStopForRatio(currentStops, ratio)
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as TextView
            val stop = button.tag as Float
            val selected = activeStop != null && abs(stop - activeStop) < 0.0001f
            button.isSelected = selected
            if (selected) {
                button.text = formatCompactZoom(ratio, withSuffix = true)
                button.setTextColor(amber)
            } else {
                button.text = formatCompactZoom(stop, withSuffix = false)
                button.setTextColor(textPrimary)
            }
        }
        // Mutual exclusion: hide stop capsule while the arc dial is expanded.
        val showCapsule = controlsVisible && !dialOpen && row.childCount > 0
        row.visibility = if (showCapsule) View.VISIBLE else View.GONE
        binding.zoomDial.render(ratio, dialOpen)
    }

    private fun canZoom(): Boolean {
        val limits = range ?: return false
        return limits.upper > limits.lower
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

    companion object {
        internal fun activeStopForRatio(stops: List<Float>, ratio: Float): Float? {
            if (stops.isEmpty()) return null
            return stops.lastOrNull { it <= ratio + 0.005f } ?: stops.first()
        }

        internal fun formatCompactZoom(value: Float, withSuffix: Boolean): String {
            val rounded = (value * 10f).roundToInt() / 10f
            val base = if (abs(rounded - rounded.roundToInt()) < 0.001f) {
                rounded.roundToInt().toString()
            } else {
                String.format(Locale.US, "%.1f", rounded)
            }
            return if (withSuffix) "${base}×" else base
        }
    }
}
