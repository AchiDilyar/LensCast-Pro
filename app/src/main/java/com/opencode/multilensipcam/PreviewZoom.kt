package com.opencode.multilensipcam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

object PreviewZoom {
    const val MAX_ZOOM_RATIO: Float = 10f
    val DIAL_MARKS: List<Float> = listOf(0.6f, 1f, 2f, 3f, 6f, 10f)

    // These are logical zoom ratios. The camera HAL decides which sensor to use.
    fun stops(min: Float, max: Float, isFrontFacing: Boolean = false): List<Float> {
        val cappedMax = minOf(max, MAX_ZOOM_RATIO)
        if (min <= 0f || cappedMax <= min) return emptyList()
        if (isFrontFacing) {
            return if (cappedMax >= 1.5f) {
                listOf(1f, minOf(2f, cappedMax)).filter { it in min..cappedMax }.distinct()
            } else {
                emptyList()
            }
        }
        val ultrawide = if (min < 0.99f && min in 0.5f..0.8f) {
            if (0.6f < min) min else 0.6f
        } else {
            0.6f
        }
        return listOf(ultrawide, 1f, 3f, 6f)
            .filter { it in min..cappedMax }
            .distinct()
            .sorted()
    }

    // Equal travel doubles the ratio anywhere in the range.
    fun drag(start: Float, upDp: Float, min: Float, max: Float): Float =
        (start * exp(upDp / 112f)).coerceIn(min, max)

    fun label(value: Float): String {
        val number = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        return "${number}×"
    }

    fun isSelected(stop: Float, value: Float) = abs(stop - value) < 0.005f

    /**
     * Returns true when clicking a zoom preset stop button actually changes the zoom ratio.
     * Clicking the stop already active (within 0.01x) produces no haptic feedback.
     */
    fun shouldTriggerStopHaptic(currentRatio: Float, targetStop: Float): Boolean =
        abs(currentRatio - targetStop) >= STOP_HAPTIC_EPSILON

    private const val STOP_HAPTIC_EPSILON = 0.01f
}

enum class ZoomHapticEvent {
    NONE,
    DETENT_TICK,
    MAX_ZOOM_REACHED
}

/**
 * Pure, hysteresis-protected zoom wheel detent & max-zoom boundary detector.
 * Fires [ZoomHapticEvent.DETENT_TICK] when crossing 0.6x / 1x / 3x / 6x (or the active ultrawide
 * lower bound if slightly above 0.6x) in either direction, and [ZoomHapticEvent.MAX_ZOOM_REACHED]
 * once when reaching 10x (when supported by the active zoom range).
 */
class ZoomDetentTracker {
    private enum class DetentSide {
        BELOW,
        ABOVE,
        COOLDOWN
    }

    private var detents: List<Float> = emptyList()
    private var detentSides: Array<DetentSide> = emptyArray()
    private var maxTarget: Float? = null
    private var maxArmed: Boolean = false

    val activeDetents: List<Float>
        get() = detents

    val maxBoundary: Float?
        get() = maxTarget

    fun configure(minZoom: Float, maxZoom: Float, currentRatio: Float) {
        val cappedMax = minOf(maxZoom, PreviewZoom.MAX_ZOOM_RATIO)
        if (minZoom <= 0f || cappedMax <= minZoom) {
            detents = emptyList()
            detentSides = emptyArray()
            maxTarget = null
            maxArmed = false
            return
        }
        val ultrawide = if (minZoom < 0.99f && minZoom in 0.5f..0.8f) {
            if (0.6f < minZoom) minZoom else 0.6f
        } else {
            0.6f
        }
        detents = listOf(ultrawide, 1f, 3f, 6f)
            .filter { it in minZoom..cappedMax }
            .distinct()
            .sorted()
        maxTarget = if (cappedMax >= PreviewZoom.MAX_ZOOM_RATIO - MAX_HIT_EPSILON) {
            PreviewZoom.MAX_ZOOM_RATIO
        } else {
            null
        }
        reset(currentRatio)
    }

    fun reset(currentRatio: Float) {
        detentSides = Array(detents.size) { index ->
            val d = detents[index]
            val eps = hitEpsilon(d)
            when {
                currentRatio < d - eps -> DetentSide.BELOW
                currentRatio > d + eps -> DetentSide.ABOVE
                else -> DetentSide.COOLDOWN
            }
        }
        maxArmed = maxTarget?.let { currentRatio < it - MAX_HIT_EPSILON } ?: false
    }

    fun onZoomChanged(newRatio: Float): ZoomHapticEvent {
        var hitMax = false
        var hitDetent = false

        val cap = maxTarget
        if (cap != null) {
            if (maxArmed && newRatio >= cap - MAX_HIT_EPSILON) {
                hitMax = true
                maxArmed = false
            } else if (!maxArmed && newRatio <= cap * MAX_REARM_FACTOR) {
                maxArmed = true
            }
        }

        for (i in detents.indices) {
            val d = detents[i]
            val eps = hitEpsilon(d)
            val margin = rearmMargin(d)
            val side = detentSides[i]
            val triggered = when (side) {
                DetentSide.BELOW -> newRatio >= d - eps
                DetentSide.ABOVE -> newRatio <= d + eps
                DetentSide.COOLDOWN -> false
            }
            if (triggered) {
                hitDetent = true
                detentSides[i] = when {
                    newRatio > d + margin -> DetentSide.ABOVE
                    newRatio < d - margin -> DetentSide.BELOW
                    else -> DetentSide.COOLDOWN
                }
            } else if (side == DetentSide.COOLDOWN) {
                if (newRatio > d + margin) {
                    detentSides[i] = DetentSide.ABOVE
                } else if (newRatio < d - margin) {
                    detentSides[i] = DetentSide.BELOW
                }
            }
        }

        return when {
            hitMax -> ZoomHapticEvent.MAX_ZOOM_REACHED
            hitDetent -> ZoomHapticEvent.DETENT_TICK
            else -> ZoomHapticEvent.NONE
        }
    }

    private fun hitEpsilon(detent: Float): Float = minOf(0.01f, detent * 0.008f)

    private fun rearmMargin(detent: Float): Float = detent * DETENT_REARM_FRACTION

    private companion object {
        const val DETENT_REARM_FRACTION = 0.025f
        const val MAX_HIT_EPSILON = 0.01f
        const val MAX_REARM_FACTOR = 0.975f
    }
}
