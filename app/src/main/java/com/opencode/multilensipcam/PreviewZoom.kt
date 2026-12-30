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
}
