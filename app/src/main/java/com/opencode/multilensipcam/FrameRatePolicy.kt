package com.opencode.multilensipcam

object FrameRatePolicy {
    val FIXED_TIERS: List<Int> = listOf(30, 60, 120)

    // Allow 59.94 fps and rounding in vendor metadata. Zero means "unknown".
    fun permits60(minDurationNs: Long): Boolean = minDurationNs <= 16_700_000L

    // Allow 119.88 fps and rounding in vendor metadata. Zero means "unknown".
    fun permits120(minDurationNs: Long): Boolean = minDurationNs <= 8_400_000L

    fun supportedFixedTiers(
        upperBounds: List<Int>,
        supports60: Boolean,
        supports120: Boolean
    ): List<Int> {
        val tiers = mutableListOf<Int>()
        if (upperBounds.isEmpty() || upperBounds.any { it >= 30 }) {
            tiers += 30
        }
        if (supports60) tiers += 60
        if (supports120) tiers += 120
        return tiers.ifEmpty { listOf(30) }
    }

    fun options(upperBounds: List<Int>, supports60: Boolean): List<Int> {
        val rates = upperBounds.filter { it in 1..59 }.toMutableSet()
        if (supports60) rates += 60
        return if (rates.isEmpty()) listOf(15, 20, 30) else rates.sorted()
    }
}
