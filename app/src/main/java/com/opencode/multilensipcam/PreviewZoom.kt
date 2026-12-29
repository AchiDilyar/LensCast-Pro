package com.opencode.multilensipcam

import java.util.Locale
import kotlin.math.abs

object PreviewZoom {
    // These are logical zoom ratios. The camera HAL decides which sensor to use.
    fun stops(min: Float, max: Float): List<Float> {
        if (min <= 0f || max <= min) return emptyList()
        val stops = mutableListOf(min)
        for (ratio in listOf(1f, 2f, 3f, 6f, 10f)) {
            if (ratio > min && ratio <= max) {
                if (ratio - stops.last() < 0.05f && max > ratio) stops.removeAt(stops.lastIndex)
                stops += ratio
            }
        }
        if (stops.size < 2 || (stops.size < 6 && max < 10f && max - stops.last() >= 0.5f)) {
            stops += max
        }
        return stops.distinct()
    }

    fun label(value: Float): String {
        val number = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        return "${number}×"
    }

    fun isSelected(stop: Float, value: Float) = abs(stop - value) < 0.005f
}
