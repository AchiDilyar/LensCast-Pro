package com.opencode.multilensipcam

object FrameRatePolicy {
    // Allow 59.94 fps and rounding in vendor metadata. Zero means "unknown".
    fun permits60(minDurationNs: Long): Boolean = minDurationNs <= 16_700_000L

    fun options(upperBounds: List<Int>, supports60: Boolean): List<Int> {
        val rates = upperBounds.filter { it in 1..59 }.toMutableSet()
        if (supports60) rates += 60
        return if (rates.isEmpty()) listOf(15, 20, 30) else rates.sorted()
    }
}
