package com.opencode.multilensipcam

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object PreviewZoom {
    const val MAX_ZOOM_RATIO: Float = 10f
    const val TICK_SPACING_DP: Float = 9.5f
    val DIAL_MARKS: List<Float> = listOf(0.6f, 1f, 2f, 3f, 6f, 10f)

    data class DialTick(
        val zoom: Float,
        val position: Float,
        val isMajor: Boolean,
        val label: String?
    )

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

    /**
     * Maps a logical zoom ratio onto the uniform-density piecewise-linear dial scale
     * where 1.0 unit equals one exact tick interval:
     * - [<= 1.0]: 0.1x per tick (0.6 -> 0, 1.0 -> 4; extrapolated below 0.6 at 0.1x/tick)
     * - [1.0, 2.0]: 0.1x per tick (1.0 -> 4, 2.0 -> 14)
     * - [2.0, 3.0]: 0.2x per tick (2.0 -> 14, 3.0 -> 19)
     * - [3.0, 6.0]: 0.5x per tick (3.0 -> 19, 6.0 -> 25)
     * - [6.0, 10.0+]: 0.5x per tick (6.0 -> 25, 10.0 -> 33)
     */
    fun zoomToDialPosition(zoom: Float): Float = when {
        zoom < 1.0f -> (zoom - 0.6f) * 10f
        zoom < 2.0f -> 4f + (zoom - 1.0f) * 10f
        zoom < 3.0f -> 14f + (zoom - 2.0f) * 5f
        zoom < 6.0f -> 19f + (zoom - 3.0f) * 2f
        else -> 25f + (zoom - 6.0f) * 2f
    }

    /** Exact inverse of [zoomToDialPosition]. */
    fun dialPositionToZoom(position: Float): Float = when {
        position < 4f -> 0.6f + position * 0.1f
        position < 14f -> 1.0f + (position - 4f) * 0.1f
        position < 19f -> 2.0f + (position - 14f) * 0.2f
        position < 25f -> 3.0f + (position - 19f) * 0.5f
        else -> 6.0f + (position - 25f) * 0.5f
    }

    /**
     * Generates every major and minor dial tick inside [min, minOf(max, MAX_ZOOM_RATIO)]
     * with uniform 1.0-unit spacing and exact 1-to-1 tick-to-zoom correspondence.
     */
    fun buildDialTicks(min: Float, max: Float): List<DialTick> {
        val cappedMax = minOf(max, MAX_ZOOM_RATIO)
        if (min <= 0f || cappedMax <= min) return emptyList()

        val minPos = zoomToDialPosition(min)
        val maxPos = zoomToDialPosition(cappedMax)

        val ultrawide = if (min in 0.5f..0.99f && min > 0.6f) min else 0.6f
        val majorZooms = listOf(ultrawide, 1f, 2f, 3f, 6f, 10f)
            .filter { it in (min - ZOOM_BOUNDS_EPS)..(cappedMax + ZOOM_BOUNDS_EPS) }
            .distinct()
            .sorted()

        val majorTicks = ArrayList<DialTick>(majorZooms.size)
        for (z in majorZooms) {
            val pos = zoomToDialPosition(z)
            if (z != 1f && abs(pos - zoomToDialPosition(1f)) < MINOR_MAJOR_CLEARANCE) continue
            majorTicks.add(
                DialTick(
                    zoom = z,
                    position = pos,
                    isMajor = true,
                    label = label(z)
                )
            )
        }

        val ticks = ArrayList<DialTick>(majorTicks.size + 40)
        ticks.addAll(majorTicks)

        val firstInt = ceil(minPos - POSITION_EPS).toInt()
        val lastInt = floor(maxPos + POSITION_EPS).toInt()
        for (intPos in firstInt..lastInt) {
            val pos = intPos.toFloat()
            val tooCloseToMajor = majorTicks.any { abs(pos - it.position) < MINOR_MAJOR_CLEARANCE }
            if (tooCloseToMajor) continue
            val zoom = dialPositionToZoom(pos)
            if (zoom < min - ZOOM_BOUNDS_EPS || zoom > cappedMax + ZOOM_BOUNDS_EPS) continue
            ticks.add(
                DialTick(
                    zoom = zoom,
                    position = pos,
                    isMajor = false,
                    label = null
                )
            )
        }

        ticks.sortBy { it.position }
        return ticks
    }

    // 1:1 physical finger tracking matching ZoomDialView's uniform tick spacing.
    fun drag(start: Float, deltaDp: Float, min: Float, max: Float): Float {
        val dialPosition = zoomToDialPosition(start) + deltaDp / TICK_SPACING_DP
        return dialPositionToZoom(dialPosition).coerceIn(min, max)
    }

    /** Formats a zoom ratio with at most 1 decimal place (trimming `.0`), locale-safely. */
    fun label(value: Float): String {
        val tenths = (value * 10f).roundToInt().coerceAtLeast(0)
        return if (tenths % 10 == 0) {
            "${tenths / 10}×"
        } else {
            "${tenths / 10}.${tenths % 10}×"
        }
    }

    fun isSelected(stop: Float, value: Float) = abs(stop - value) < 0.005f

    /**
     * Returns true when clicking a zoom preset stop button actually changes the zoom ratio.
     * Clicking the stop already active (within 0.01x) produces no haptic feedback.
     */
    fun shouldTriggerStopHaptic(currentRatio: Float, targetStop: Float): Boolean =
        abs(currentRatio - targetStop) >= STOP_HAPTIC_EPSILON

    /**
     * Logarithmically interpolates between two positive zoom ratios so perceived optical zoom
     * speed stays constant across wide ranges (e.g. 0.6x -> 6x).
     */
    fun interpolateZoom(start: Float, target: Float, fraction: Float): Float {
        if (fraction <= 0f) return start
        if (fraction >= 1f) return target
        if (start == target) return target
        val t = fraction.coerceIn(0f, 1f)
        if (start <= 0f || target <= 0f) {
            return start + (target - start) * t
        }
        val logStart = ln(start.toDouble())
        val logTarget = ln(target.toDouble())
        return exp(logStart + (logTarget - logStart) * t.toDouble()).toFloat()
    }

    /**
     * Returns an adaptive, crisp transition duration in milliseconds scaled by the logarithmic
     * zoom ratio span, clamped to [180, 340] ms (or 0 ms when already at target or invalid).
     */
    fun transitionDurationMs(start: Float, target: Float): Long {
        if (start <= 0f || target <= 0f || abs(target - start) < 0.005f) return 0L
        return (180L + (abs(ln(target / start)) * 75f).roundToLong()).coerceIn(180L, 340L)
    }

    private const val STOP_HAPTIC_EPSILON = 0.01f
    private const val MINOR_MAJOR_CLEARANCE = 0.35f
    private const val POSITION_EPS = 1e-4f
    private const val ZOOM_BOUNDS_EPS = 1e-4f
}

enum class ZoomHapticEvent {
    NONE,
    DETENT_TICK,
    MAX_ZOOM_REACHED
}

/**
 * Pure, hysteresis-protected zoom wheel detent & max-zoom boundary detector.
 * Fires [ZoomHapticEvent.DETENT_TICK] when crossing 0.6x / 1x / 2x / 3x / 6x (or the active
 * ultrawide lower bound if slightly above 0.6x) in either direction, and
 * [ZoomHapticEvent.MAX_ZOOM_REACHED] once when reaching 10x (when supported by the active zoom range).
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
        detents = listOf(ultrawide, 1f, 2f, 3f, 6f)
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
