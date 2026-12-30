package com.opencode.multilensipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTimestampTest {

    @Test
    fun realtimeSourcePassesThroughBoottimePtsDirectly() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = true)
        val nowBootUs = 1_500_000_000L
        val nowMonoUs = 1_440_000_000L // 60s deep sleep offset between BOOTTIME and MONOTONIC
        val sensorCaptureUs = nowBootUs - 45_000L // captured 45ms earlier in CLOCK_BOOTTIME

        val result = normalizer.normalize(
            rawPtsUs = sensorCaptureUs,
            nowBootUs = nowBootUs,
            nowMonoUs = nowMonoUs
        )

        assertEquals(sensorCaptureUs, result)
    }

    @Test
    fun unknownSourceConvertsMonotonicToBoottimeAfterDeepSleep() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = false)
        val deepSleepUs = 60_000_000L
        val nowMonoUs = 1_200_000_000L
        val nowBootUs = nowMonoUs + deepSleepUs
        val sensorCaptureMonoUs = nowMonoUs - 38_000L // captured 38ms earlier in CLOCK_MONOTONIC

        val result = normalizer.normalize(
            rawPtsUs = sensorCaptureMonoUs,
            nowBootUs = nowBootUs,
            nowMonoUs = nowMonoUs
        )

        assertEquals(nowBootUs - 38_000L, result)
    }

    @Test
    fun zeroOrNegativeVendorPtsFallsBackToBoottimeMinusEncodeDelay() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = true)
        val nowBootUs = 2_000_000_000L
        val nowMonoUs = 1_950_000_000L

        val zeroResult = normalizer.normalize(rawPtsUs = 0L, nowBootUs = nowBootUs, nowMonoUs = nowMonoUs)
        val negResult = normalizer.normalize(rawPtsUs = -500L, nowBootUs = nowBootUs + 33_333L, nowMonoUs = nowMonoUs + 33_333L)

        assertEquals(nowBootUs - VideoTimestampNormalizer.DEFAULT_FALLBACK_ENCODE_DELAY_US, zeroResult)
        assertEquals(
            nowBootUs + 33_333L - VideoTimestampNormalizer.DEFAULT_FALLBACK_ENCODE_DELAY_US,
            negResult
        )
    }

    @Test
    fun zeroBasedOrCorruptVendorPtsOutsidePlausibleDriftFallsBackCleanly() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = true)
        val nowBootUs = 5_000_000_000L
        val nowMonoUs = 4_900_000_000L

        // Simulate encoder emitting 0-based relative PTS (33.3ms) instead of wallclock sensor PTS
        val relativePtsResult = normalizer.normalize(
            rawPtsUs = 33_333L,
            nowBootUs = nowBootUs,
            nowMonoUs = nowMonoUs
        )
        assertEquals(nowBootUs - VideoTimestampNormalizer.DEFAULT_FALLBACK_ENCODE_DELAY_US, relativePtsResult)

        // Simulate wildly future corrupt PTS
        val corruptFutureResult = normalizer.normalize(
            rawPtsUs = nowBootUs + 10_000_000L,
            nowBootUs = nowBootUs + 33_333L,
            nowMonoUs = nowMonoUs + 33_333L
        )
        assertEquals(
            nowBootUs + 33_333L - VideoTimestampNormalizer.DEFAULT_FALLBACK_ENCODE_DELAY_US,
            corruptFutureResult
        )
    }

    @Test
    fun guaranteesMonotonicNonDecreasingTimestampsAcrossJitterAndFallback() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = true)
        val t0 = 3_000_000_000L

        val first = normalizer.normalize(rawPtsUs = t0 - 20_000L, nowBootUs = t0, nowMonoUs = t0)
        // Out-of-order / regressed PTS (e.g., 10ms earlier than previous frame)
        val regressed = normalizer.normalize(
            rawPtsUs = t0 - 30_000L,
            nowBootUs = t0 + 16_000L,
            nowMonoUs = t0 + 16_000L
        )
        // Normal advancing frame
        val next = normalizer.normalize(
            rawPtsUs = t0 + 13_333L,
            nowBootUs = t0 + 33_333L,
            nowMonoUs = t0 + 33_333L
        )

        assertEquals(t0 - 20_000L, first)
        assertEquals(first, regressed)
        assertEquals(t0 + 13_333L, next)
        assertTrue(regressed >= first)
        assertTrue(next > regressed)
    }

    @Test
    fun handlesMisreportedUnknownSourceThatActuallyEmitsBoottime() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = false)
        val deepSleepUs = 120_000_000L
        val nowMonoUs = 1_000_000_000L
        val nowBootUs = nowMonoUs + deepSleepUs
        val actualBootCaptureUs = nowBootUs - 25_000L

        val result = normalizer.normalize(
            rawPtsUs = actualBootCaptureUs,
            nowBootUs = nowBootUs,
            nowMonoUs = nowMonoUs
        )

        assertEquals(actualBootCaptureUs, result)
    }

    @Test
    fun resetClearsMonotonicHighWaterMark() {
        val normalizer = VideoTimestampNormalizer(sensorTimestampSourceIsRealtime = true)
        val high = normalizer.normalize(rawPtsUs = 9_000_000_000L, nowBootUs = 9_000_020_000L, nowMonoUs = 9_000_020_000L)
        assertEquals(9_000_000_000L, high)

        normalizer.reset()

        val afterReset = normalizer.normalize(rawPtsUs = 1_000_000_000L, nowBootUs = 1_000_020_000L, nowMonoUs = 1_000_020_000L)
        assertEquals(1_000_000_000L, afterReset)
    }
}
