package com.opencode.multilensipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioTimestampTest {

    @Test
    fun hardwareTimestampBackDatesChunkAndHalDelayAndSubtractsAacPriming() {
        val sampleRate = 48_000
        val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES // 1024 -> 21,333.33 us
        val tracker = AudioTimestampTracker(sampleRate = sampleRate)

        // Clap occurs physically at T = 10_000_000 us (frame 0).
        // HAL pipeline adds 30 ms (1,440 frames) of capture buffering on top of the 21.333 ms chunk.
        // At read() completion for frame 0..1023, hardware is capturing frame 2,464 at T + 51,333.333 us.
        val clapBootUs = 10_000_000L
        val halLatencyFrames = 1_440L // 30 ms @ 48 kHz
        val read0HwFramePos = frameSamples + halLatencyFrames // 2,464
        val read0NowBootUs = clapBootUs + AudioTimestampTracker.samplesToUsRounded(read0HwFramePos, sampleRate)
        val read0HwTimeBootNs = clapBootUs * 1_000L + (read0HwFramePos * 1_000_000_000L) / sampleRate

        val pts0 = tracker.nextPresentationTimeUs(
            framesRead = frameSamples,
            nowBootUs = read0NowBootUs,
            hwFramePosition = read0HwFramePos,
            hwTimeBootNs = read0HwTimeBootNs
        )

        // AAC-LC priming delay is 1,024 samples (21,333 us @ 48 kHz).
        // Frame 0 carries priming silence, so its PTS MUST be EARLIER than clapBootUs by primingUs!
        val expectedPrimingUs = AudioTimestampTracker.samplesToUsRounded(
            AudioTimestampTracker.AAC_LC_PRIMING_SAMPLES.toLong(),
            sampleRate
        )
        assertEquals(21_333L, expectedPrimingUs)
        assertEquals(clapBootUs - expectedPrimingUs, pts0)
        assertTrue(
            "Audio PTS must be shifted EARLIER than read completion by chunk + HAL + priming",
            pts0 < read0NowBootUs - 70_000L
        )

        // Frame 1 (where the audible clap waveform emerges after 1,024 priming samples)
        // must land directly on clapBootUs (matching video capture PTS!).
        val read1HwFramePos = read0HwFramePos + frameSamples
        val read1NowBootUs = clapBootUs + AudioTimestampTracker.samplesToUsRounded(read1HwFramePos, sampleRate)
        val read1HwTimeBootNs = clapBootUs * 1_000L + (read1HwFramePos * 1_000_000_000L) / sampleRate

        val pts1 = tracker.nextPresentationTimeUs(
            framesRead = frameSamples,
            nowBootUs = read1NowBootUs,
            hwFramePosition = read1HwFramePos,
            hwTimeBootNs = read1HwTimeBootNs
        )

        assertEquals(clapBootUs, pts1)
        assertEquals(expectedPrimingUs, pts1 - pts0)
    }

    @Test
    fun monotonicSampleCadenceHasZeroCumulativeDriftAt48kHzAnd44100Hz() {
        for (sampleRate in listOf(48_000, 44_100)) {
            val tracker = AudioTimestampTracker(sampleRate = sampleRate)
            val startUs = 50_000_000L
            val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES
            val primingUs = AudioTimestampTracker.samplesToUsRounded(1_024L, sampleRate)
            var prevPts = Long.MIN_VALUE

            // Simulate 100 frames (~2.13s @ 48kHz / ~2.32s @ 44.1kHz)
            for (i in 0 until 100) {
                val frameEnd = (i + 1).toLong() * frameSamples
                val hwPos = frameEnd + 960L // 20 ms HAL delay @ 48kHz
                val hwTimeNs = startUs * 1_000L + (hwPos * 1_000_000_000L) / sampleRate
                val nowBootUs = hwTimeNs / 1_000L
                val pts = tracker.nextPresentationTimeUs(
                    framesRead = frameSamples,
                    nowBootUs = nowBootUs,
                    hwFramePosition = hwPos,
                    hwTimeBootNs = hwTimeNs
                )
                assertTrue("PTS must strictly increase", pts > prevPts)
                val expectedPts = startUs + AudioTimestampTracker.samplesToUsRounded(i.toLong() * frameSamples, sampleRate) - primingUs
                assertTrue("Drift at frame $i ($sampleRate Hz): actual=$pts expected=$expectedPts", abs(pts - expectedPts) <= 2L)
                prevPts = pts
            }
        }
    }

    @Test
    fun hardwareTimestampJitterIsSmoothedWithoutOscillation() {
        val sampleRate = 48_000
        val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES
        val tracker = AudioTimestampTracker(sampleRate = sampleRate)
        val startUs = 20_000_000L
        val primingUs = AudioTimestampTracker.samplesToUsRounded(1_024L, sampleRate)

        // Anchor cleanly on frame 0
        val hw0Pos = 2_048L
        val hw0Ns = startUs * 1_000L + (hw0Pos * 1_000_000_000L) / sampleRate
        val pts0 = tracker.nextPresentationTimeUs(frameSamples, hw0Ns / 1_000L, hw0Pos, hw0Ns)
        assertEquals(startUs - primingUs, pts0)

        // Inject +6 ms alternating jitter in HAL timestamp readings
        val jitterOffsetsUs = listOf(6_000L, -6_000L, 5_000L, -5_000L, 4_000L, -4_000L)
        var prevPts = pts0
        for ((idx, jitterUs) in jitterOffsetsUs.withIndex()) {
            val frameIdx = idx + 1
            val hwPos = (frameIdx + 2).toLong() * frameSamples
            val cleanHwNs = startUs * 1_000L + (hwPos * 1_000_000_000L) / sampleRate
            val jitteredHwNs = cleanHwNs + jitterUs * 1_000L
            val pts = tracker.nextPresentationTimeUs(
                framesRead = frameSamples,
                nowBootUs = cleanHwNs / 1_000L,
                hwFramePosition = hwPos,
                hwTimeBootNs = jitteredHwNs
            )
            val idealStep = AudioTimestampTracker.samplesToUsRounded(frameSamples.toLong(), sampleRate)
            val actualStep = pts - prevPts
            // Smoothing (alpha = 0.1) keeps per-frame step within ~1ms of ideal instead of jumping by 6ms
            assertTrue("Step should be smooth, got $actualStep us", abs(actualStep - idealStep) <= 1_200L)
            prevPts = pts
        }
    }

    @Test
    fun fallbackBeforeHardwareLockTransitionsMonotonicallyWhenHalReportsHigherLatency() {
        val sampleRate = 48_000
        val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES
        val tracker = AudioTimestampTracker(
            sampleRate = sampleRate,
            fallbackHalLatencyUs = 25_000L
        )
        val startUs = 30_000_000L
        val realHalLatencyUs = 60_000L // 35 ms deeper than fallback estimate
        val primingUs = AudioTimestampTracker.samplesToUsRounded(1_024L, sampleRate)

        // Frame 0: getTimestamp() not ready yet -> uses fallback (25 ms HAL)
        val now0 = startUs + 21_333L + realHalLatencyUs
        val pts0 = tracker.nextPresentationTimeUs(frameSamples, now0, hwFramePosition = null, hwTimeBootNs = null)
        // Fallback estimates capture = now0 - 21_333 - 25_000 = startUs + 35_000
        assertEquals(startUs + 35_000L - primingUs, pts0)

        // Frame 1: getTimestamp() locks with true 60 ms HAL latency (would want to jump backward by 13.6 ms)
        val hw1Pos = frameSamples * 2L + (realHalLatencyUs * sampleRate) / 1_000_000L
        val hw1Ns = startUs * 1_000L + (hw1Pos * 1_000_000_000L) / sampleRate
        val pts1 = tracker.nextPresentationTimeUs(frameSamples, hw1Ns / 1_000L, hw1Pos, hw1Ns)
        assertTrue("Transition to hardware clock must stay strictly monotonic", pts1 > pts0)

        // Frame 2: timeline is now locked to true hardware capture time!
        val hw2Pos = hw1Pos + frameSamples
        val hw2Ns = startUs * 1_000L + (hw2Pos * 1_000_000_000L) / sampleRate
        val pts2 = tracker.nextPresentationTimeUs(frameSamples, hw2Ns / 1_000L, hw2Pos, hw2Ns)
        val expectedPts2 = startUs + AudioTimestampTracker.samplesToUsRounded(2L * frameSamples, sampleRate) - primingUs
        assertTrue("Frame 2 must converge to true hardware capture time: actual=$pts2 expected=$expectedPts2", abs(pts2 - expectedPts2) <= 2L)
    }

    @Test
    fun rejectsCorruptOrWrongClockDomainHardwareTimestamps() {
        val sampleRate = 48_000
        val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES
        val tracker = AudioTimestampTracker(sampleRate = sampleRate)
        val nowBootUs = 1_000_000_000L // 1000s boot time

        // Simulate a buggy HAL returning CLOCK_MONOTONIC that is 60s behind CLOCK_BOOTTIME (deep sleep)
        val corruptMonoNs = (nowBootUs - 60_000_000L) * 1_000L
        val pts = tracker.nextPresentationTimeUs(
            framesRead = frameSamples,
            nowBootUs = nowBootUs,
            hwFramePosition = 2_048L,
            hwTimeBootNs = corruptMonoNs
        )

        // Should fall back cleanly to CLOCK_BOOTTIME instead of emitting a 60s-stale timestamp
        val expectedFallbackPts = nowBootUs - 21_333L - AudioTimestampTracker.DEFAULT_FALLBACK_HAL_LATENCY_US - 21_333L
        assertEquals(expectedFallbackPts, pts)
    }

    @Test
    fun resyncsCleanlyAfterLargeAudioHalOverrun() {
        val sampleRate = 48_000
        val frameSamples = AudioStreamConfig.AAC_FRAME_SAMPLES
        val tracker = AudioTimestampTracker(sampleRate = sampleRate)
        val startUs = 40_000_000L
        val primingUs = AudioTimestampTracker.samplesToUsRounded(1_024L, sampleRate)

        val hw0Pos = 2_048L
        val hw0Ns = startUs * 1_000L + (hw0Pos * 1_000_000_000L) / sampleRate
        val pts0 = tracker.nextPresentationTimeUs(frameSamples, hw0Ns / 1_000L, hw0Pos, hw0Ns)
        assertEquals(startUs - primingUs, pts0)

        // Simulate a 120 ms HAL overrun gap (real wall time advanced +120ms beyond sample count)
        val xrunJumpUs = 120_000L
        val hw1Pos = hw0Pos + frameSamples
        val hw1Ns = startUs * 1_000L + (hw1Pos * 1_000_000_000L) / sampleRate + xrunJumpUs * 1_000L
        val pts1 = tracker.nextPresentationTimeUs(frameSamples, hw1Ns / 1_000L, hw1Pos, hw1Ns)

        val expectedPts1 = startUs + AudioTimestampTracker.samplesToUsRounded(frameSamples.toLong(), sampleRate) + xrunJumpUs - primingUs
        assertTrue("Should resync after >80ms HAL overrun: actual=$pts1 expected=$expectedPts1", abs(pts1 - expectedPts1) <= 2L)
    }

    @Test
    fun defaultConfigUses48kHzAndCorrectAdtsFrequencyIndex() {
        val defaultConfig = AudioStreamConfig()
        assertEquals(48_000, defaultConfig.sampleRate)
        assertEquals(3, defaultConfig.frequencyIndex)

        val fallbackConfig = AudioStreamConfig(sampleRate = AudioStreamConfig.FALLBACK_SAMPLE_RATE)
        assertEquals(44_100, fallbackConfig.sampleRate)
        assertEquals(4, fallbackConfig.frequencyIndex)
    }
}
