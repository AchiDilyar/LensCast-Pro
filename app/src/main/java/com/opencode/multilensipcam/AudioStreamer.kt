package com.opencode.multilensipcam

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.round

enum class AudioStartResult {
    STARTED,
    ALREADY_RUNNING,
    RETRY_AFTER_PREVIOUS_STOP
}

/**
 * Tracks true acoustic capture timestamps for fixed-size PCM frames in CLOCK_BOOTTIME microseconds.
 *
 * Uses [AudioRecord.getTimestamp] (TIMEBASE_BOOTTIME) to back-date each chunk's first sample past
 * both chunk accumulation duration and Audio HAL / AudioFlinger buffering latency, then subtracts
 * AAC-LC MDCT priming delay so audible audio aligns with camera capture timestamps.
 */
internal class AudioTimestampTracker(
    val sampleRate: Int,
    private val primingSamples: Int = AAC_LC_PRIMING_SAMPLES,
    private val fallbackHalLatencyUs: Long = DEFAULT_FALLBACK_HAL_LATENCY_US
) {
    private var totalFramesRead: Long = 0L
    private var anchored: Boolean = false
    private var hwAnchored: Boolean = false
    private var baseBootUs: Long = 0L
    private var originOffsetUs: Double = 0.0
    private var lastEmittedPtsUs: Long = Long.MIN_VALUE

    private val primingUs: Long = samplesToUsRounded(primingSamples.toLong(), sampleRate)

    fun nextPresentationTimeUs(
        framesRead: Int,
        nowBootUs: Long,
        hwFramePosition: Long? = null,
        hwTimeBootNs: Long? = null
    ): Long {
        require(framesRead > 0) { "framesRead must be positive" }
        val chunkStartFrame = totalFramesRead
        totalFramesRead += framesRead

        val chunkDurationUs = samplesToUsRounded(framesRead.toLong(), sampleRate)
        val fallbackCaptureUs = nowBootUs - chunkDurationUs - fallbackHalLatencyUs

        val hwCaptureUs = computeValidHardwareCaptureUs(
            chunkStartFrame = chunkStartFrame,
            chunkDurationUs = chunkDurationUs,
            nowBootUs = nowBootUs,
            hwFramePosition = hwFramePosition,
            hwTimeBootNs = hwTimeBootNs
        )

        val captureUs: Long = when {
            hwCaptureUs != null -> {
                if (!anchored || !hwAnchored) {
                    anchorOrigin(chunkStartFrame, hwCaptureUs)
                    anchored = true
                    hwAnchored = true
                    hwCaptureUs
                } else {
                    val predictedUs = predictCaptureUs(chunkStartFrame)
                    val errorUs = (hwCaptureUs - predictedUs).toDouble()
                    if (abs(errorUs) > RESYNC_THRESHOLD_US) {
                        anchorOrigin(chunkStartFrame, hwCaptureUs)
                        hwCaptureUs
                    } else {
                        originOffsetUs += errorUs * HW_SMOOTHING_ALPHA
                        predictCaptureUs(chunkStartFrame)
                    }
                }
            }
            !anchored -> {
                anchorOrigin(chunkStartFrame, fallbackCaptureUs)
                anchored = true
                fallbackCaptureUs
            }
            !hwAnchored -> {
                val predictedUs = predictCaptureUs(chunkStartFrame)
                val errorUs = (fallbackCaptureUs - predictedUs).toDouble()
                if (abs(errorUs) > FALLBACK_RESYNC_THRESHOLD_US) {
                    anchorOrigin(chunkStartFrame, fallbackCaptureUs)
                    fallbackCaptureUs
                } else {
                    originOffsetUs += errorUs * FALLBACK_SMOOTHING_ALPHA
                    predictCaptureUs(chunkStartFrame)
                }
            }
            else -> predictCaptureUs(chunkStartFrame)
        }

        // Subtract AAC-LC priming delay so audible audio aligns earlier with video capture time.
        val compensatedUs = (captureUs - primingUs).coerceAtLeast(0L)
        val monotonicUs = if (lastEmittedPtsUs == Long.MIN_VALUE) {
            compensatedUs
        } else {
            maxOf(compensatedUs, lastEmittedPtsUs + MIN_MONOTONIC_STEP_US)
        }
        lastEmittedPtsUs = monotonicUs
        return monotonicUs
    }

    private fun computeValidHardwareCaptureUs(
        chunkStartFrame: Long,
        chunkDurationUs: Long,
        nowBootUs: Long,
        hwFramePosition: Long?,
        hwTimeBootNs: Long?
    ): Long? {
        if (hwFramePosition == null || hwTimeBootNs == null) return null
        if (hwFramePosition < 0L || hwTimeBootNs <= 0L) return null

        val deltaFrames = chunkStartFrame - hwFramePosition
        if (abs(deltaFrames) > sampleRate.toLong() * MAX_PLAUSIBLE_FRAME_DELTA_SECONDS) {
            return null
        }

        val wholeSeconds = deltaFrames / sampleRate
        val remainderFrames = deltaFrames % sampleRate
        val remainderNs = round(remainderFrames * 1_000_000_000.0 / sampleRate).toLong()
        val captureNs = hwTimeBootNs + wholeSeconds * 1_000_000_000L + remainderNs
        if (captureNs <= 0L) return null

        val captureUs = (captureNs + 500L) / 1_000L
        val minPlausibleUs = nowBootUs - chunkDurationUs - MAX_PLAUSIBLE_HAL_LATENCY_US
        val maxPlausibleUs = nowBootUs + MAX_PLAUSIBLE_CLOCK_LEAD_US
        return if (captureUs in minPlausibleUs..maxPlausibleUs) captureUs else null
    }

    private fun anchorOrigin(frameIndex: Long, captureUs: Long) {
        if (!anchored) {
            baseBootUs = captureUs
        }
        val frameOffsetUs = (frameIndex.toDouble() * 1_000_000.0) / sampleRate.toDouble()
        originOffsetUs = (captureUs - baseBootUs).toDouble() - frameOffsetUs
    }

    private fun predictCaptureUs(frameIndex: Long): Long {
        val frameOffsetUs = (frameIndex.toDouble() * 1_000_000.0) / sampleRate.toDouble()
        return baseBootUs + round(originOffsetUs + frameOffsetUs).toLong()
    }

    companion object {
        const val AAC_LC_PRIMING_SAMPLES = 1_024
        const val DEFAULT_FALLBACK_HAL_LATENCY_US = 25_000L
        private const val MAX_PLAUSIBLE_HAL_LATENCY_US = 400_000L
        private const val MAX_PLAUSIBLE_CLOCK_LEAD_US = 5_000L
        private const val MAX_PLAUSIBLE_FRAME_DELTA_SECONDS = 10L
        private const val RESYNC_THRESHOLD_US = 80_000.0
        private const val FALLBACK_RESYNC_THRESHOLD_US = 150_000.0
        private const val HW_SMOOTHING_ALPHA = 0.10
        private const val FALLBACK_SMOOTHING_ALPHA = 0.02
        private const val MIN_MONOTONIC_STEP_US = 1_000L

        fun samplesToUsRounded(samples: Long, sampleRate: Int): Long {
            val wholeSeconds = samples / sampleRate
            val remainder = samples % sampleRate
            return wholeSeconds * 1_000_000L + (remainder * 1_000_000L + sampleRate / 2) / sampleRate
        }
    }
}

class AudioStreamer(
    private val onAccessUnit: (AacAccessUnit) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onSampleRateChanged: ((Int) -> Unit)? = null
) {
    private val lifecycleLock = Object()
    private val running = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)

    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var activeSessionId: Long = 0

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var codec: MediaCodec? = null

    @Volatile
    private var negotiatedSampleRate: Int = AudioStreamConfig.DEFAULT_SAMPLE_RATE

    val isRunning: Boolean
        get() = running.get()

    val isReady: Boolean
        get() = ready.get()

    val activeSampleRate: Int
        get() = negotiatedSampleRate

    fun start(config: AudioStreamConfig = AudioStreamConfig()): AudioStartResult {
        val sessionExecutor: ExecutorService
        val sessionId: Long
        synchronized(lifecycleLock) {
            if (running.get()) return AudioStartResult.ALREADY_RUNNING
            val previousExecutor = executor
            if (previousExecutor != null && !previousExecutor.isTerminated) {
                onStatus("Audio stopping; retry shortly")
                return AudioStartResult.RETRY_AFTER_PREVIOUS_STOP
            }
            if (previousExecutor != null && previousExecutor.isTerminated) {
                executor = null
            }
            sessionId = activeSessionId + 1
            activeSessionId = sessionId
            negotiatedSampleRate = config.sampleRate
            running.set(true)
            ready.set(false)
            sessionExecutor = Executors.newSingleThreadExecutor()
            executor = sessionExecutor
        }
        return try {
            sessionExecutor.execute { runAudioLoop(config, sessionId, sessionExecutor) }
            AudioStartResult.STARTED
        } catch (_: RejectedExecutionException) {
            synchronized(lifecycleLock) {
                if (executor === sessionExecutor) {
                    running.set(false)
                    ready.set(false)
                    executor = null
                }
            }
            AudioStartResult.RETRY_AFTER_PREVIOUS_STOP
        }
    }

    fun stop() {
        val currentExecutor: ExecutorService?
        synchronized(lifecycleLock) {
            running.set(false)
            ready.set(false)
            currentExecutor = executor
        }
        runCatching { audioRecord?.stop() }
        runCatching { codec?.stop() }
        runCatching { currentExecutor?.shutdownNow() }
        runCatching { currentExecutor?.awaitTermination(STOP_WAIT_MS, TimeUnit.MILLISECONDS) }
        synchronized(lifecycleLock) {
            if (executor === currentExecutor && currentExecutor?.isTerminated == true) {
                executor = null
            }
        }
    }

    private data class NegotiatedRecord(
        val record: AudioRecord,
        val config: AudioStreamConfig,
        val frameBytes: Int
    )

    @Suppress("MissingPermission")
    private fun createAudioRecord(config: AudioStreamConfig): NegotiatedRecord? {
        val channelMask = if (config.channelCount == 2) {
            AudioFormat.CHANNEL_IN_STEREO
        } else {
            AudioFormat.CHANNEL_IN_MONO
        }
        val frameBytes = AudioStreamConfig.AAC_FRAME_SAMPLES * config.channelCount * BYTES_PER_SAMPLE
        val candidateRates = listOf(config.sampleRate, AudioStreamConfig.FALLBACK_SAMPLE_RATE).distinct()
        val candidateSources = listOf(
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.MIC
        )

        for (candidateRate in candidateRates) {
            val minBufferSize = AudioRecord.getMinBufferSize(
                candidateRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufferSize <= 0) continue
            val ringBufferSize = maxOf(minBufferSize * 2, frameBytes * 4)

            for (source in candidateSources) {
                val record = runCatching {
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(candidateRate)
                                .setChannelMask(channelMask)
                                .build()
                        )
                        .setBufferSizeInBytes(ringBufferSize)
                        .build()
                }.getOrNull() ?: continue

                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    return NegotiatedRecord(
                        record = record,
                        config = config.copy(sampleRate = candidateRate),
                        frameBytes = frameBytes
                    )
                }
                runCatching { record.release() }
            }
        }
        return null
    }

    private fun createAacEncoder(config: AudioStreamConfig, frameBytes: Int): MediaCodec {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            val primaryFormat = buildAacFormat(config, frameBytes, includePriority = true)
            try {
                encoder.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (_: Exception) {
                val fallbackFormat = buildAacFormat(config, frameBytes, includePriority = false)
                encoder.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            encoder.start()
            return encoder
        } catch (error: Exception) {
            runCatching { encoder.release() }
            throw error
        }
    }

    private fun buildAacFormat(
        config: AudioStreamConfig,
        frameBytes: Int,
        includePriority: Boolean
    ): MediaFormat {
        return MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            config.sampleRate,
            config.channelCount
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frameBytes * 2)
            if (includePriority) {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
        }
    }

    @Suppress("MissingPermission")
    private fun runAudioLoop(
        config: AudioStreamConfig,
        sessionId: Long,
        sessionExecutor: ExecutorService
    ) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val bufferInfo = MediaCodec.BufferInfo()
        val audioTimestamp = AudioTimestamp()
        var localRecord: AudioRecord? = null
        var localCodec: MediaCodec? = null
        try {
            val negotiated = createAudioRecord(config)
            if (negotiated == null) {
                onStatus("Audio unavailable: microphone failed to initialize")
                return
            }
            localRecord = negotiated.record
            val actualConfig = negotiated.config
            val frameBytes = negotiated.frameBytes
            negotiatedSampleRate = actualConfig.sampleRate
            onSampleRateChanged?.invoke(actualConfig.sampleRate)

            localCodec = createAacEncoder(actualConfig, frameBytes)
            audioRecord = localRecord
            codec = localCodec

            val pcm = ByteArray(frameBytes)
            val timestampTracker = AudioTimestampTracker(actualConfig.sampleRate)
            localRecord.startRecording()
            onStatus("Audio capture starting")

            while (isSessionRunning(sessionId)) {
                val read = readFullFrame(localRecord, pcm, sessionId)
                if (read < 0) {
                    if (isSessionRunning(sessionId)) {
                        onStatus("Audio stopped after microphone read error")
                    }
                    break
                }
                if (read == 0) {
                    continue
                }
                val nowBootUs = SystemClock.elapsedRealtimeNanos() / 1_000L
                val hasHwTimestamp = localRecord.getTimestamp(
                    audioTimestamp,
                    AudioTimestamp.TIMEBASE_BOOTTIME
                ) == AudioRecord.SUCCESS
                val framesRead = read / (actualConfig.channelCount * BYTES_PER_SAMPLE)
                if (framesRead <= 0) continue

                val presentationTimeUs = timestampTracker.nextPresentationTimeUs(
                    framesRead = framesRead,
                    nowBootUs = nowBootUs,
                    hwFramePosition = if (hasHwTimestamp) audioTimestamp.framePosition else null,
                    hwTimeBootNs = if (hasHwTimestamp) audioTimestamp.nanoTime else null
                )

                queuePcm(
                    codec = localCodec,
                    pcm = pcm,
                    length = read,
                    presentationTimeUs = presentationTimeUs,
                    bufferInfo = bufferInfo,
                    config = actualConfig,
                    sessionId = sessionId
                )
                drainEncoder(
                    codec = localCodec,
                    bufferInfo = bufferInfo,
                    config = actualConfig,
                    sessionId = sessionId,
                    initialTimeoutUs = OUTPUT_DRAIN_WAIT_US
                )
            }
            drainEncoder(
                codec = localCodec,
                bufferInfo = bufferInfo,
                config = actualConfig,
                sessionId = sessionId,
                initialTimeoutUs = 0L
            )
        } catch (_: Exception) {
            if (isSessionRunning(sessionId)) {
                onStatus("Audio stopped after encoder error")
            }
        } finally {
            runCatching { localRecord?.stop() }
            runCatching { localRecord?.release() }
            runCatching { localCodec?.stop() }
            runCatching { localCodec?.release() }
            synchronized(lifecycleLock) {
                if (activeSessionId == sessionId) {
                    running.set(false)
                    ready.set(false)
                }
                if (audioRecord === localRecord) audioRecord = null
                if (codec === localCodec) codec = null
                if (executor === sessionExecutor) {
                    executor = null
                }
            }
            sessionExecutor.shutdown()
        }
    }

    private fun readFullFrame(record: AudioRecord, pcm: ByteArray, sessionId: Long): Int {
        var offset = 0
        while (offset < pcm.size && isSessionRunning(sessionId)) {
            val read = record.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
            when {
                read > 0 -> offset += read
                read == 0 -> {
                    if (!isSessionRunning(sessionId)) return 0
                    Thread.sleep(ZERO_READ_SLEEP_MS)
                }
                else -> return read
            }
        }
        return if (isSessionRunning(sessionId)) offset else 0
    }

    private fun queuePcm(
        codec: MediaCodec,
        pcm: ByteArray,
        length: Int,
        presentationTimeUs: Long,
        bufferInfo: MediaCodec.BufferInfo,
        config: AudioStreamConfig,
        sessionId: Long
    ) {
        repeat(INPUT_DEQUEUE_ATTEMPTS) {
            if (!isSessionRunning(sessionId)) return
            val index = codec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            if (index >= 0) {
                val inputBuffer = codec.getInputBuffer(index) ?: return
                inputBuffer.clear()
                inputBuffer.put(pcm, 0, length)
                codec.queueInputBuffer(
                    index,
                    0,
                    length,
                    presentationTimeUs,
                    0
                )
                return
            }
            // Encoder input queue may be backpressured by pending output buffers; drain and retry.
            drainEncoder(codec, bufferInfo, config, sessionId, initialTimeoutUs = 0L)
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        config: AudioStreamConfig,
        sessionId: Long,
        initialTimeoutUs: Long
    ) {
        var timeoutUs = initialTimeoutUs
        while (isSessionRunning(sessionId)) {
            val index = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                index >= 0 -> {
                    val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val outputBuffer = codec.getOutputBuffer(index)
                    if (!isCodecConfig && outputBuffer != null && bufferInfo.size > 0) {
                        timeoutUs = 0L
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val payload = ByteArray(bufferInfo.size)
                        outputBuffer.get(payload)
                        onAccessUnit(
                            AacAccessUnit(
                                bytes = withAdtsHeader(payload, config),
                                presentationTimeUs = bufferInfo.presentationTimeUs
                            )
                        )
                        if (isSessionRunning(sessionId) && ready.compareAndSet(false, true)) {
                            onStatus("Audio streaming")
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                }
                else -> return
            }
        }
    }

    private fun withAdtsHeader(payload: ByteArray, config: AudioStreamConfig): ByteArray {
        val packetLength = payload.size + ADTS_HEADER_LENGTH
        val output = ByteArray(packetLength)
        val profile = 2
        val frequencyIndex = config.frequencyIndex
        val channelConfig = config.channelCount.coerceIn(1, 7)
        output[0] = 0xFF.toByte()
        output[1] = 0xF1.toByte()
        output[2] = (((profile - 1) shl 6) or (frequencyIndex shl 2) or (channelConfig shr 2)).toByte()
        output[3] = (((channelConfig and 3) shl 6) or (packetLength shr 11)).toByte()
        output[4] = ((packetLength and 0x7FF) shr 3).toByte()
        output[5] = (((packetLength and 7) shl 5) or 0x1F).toByte()
        output[6] = 0xFC.toByte()
        payload.copyInto(output, ADTS_HEADER_LENGTH)
        return output
    }

    private fun isSessionRunning(sessionId: Long): Boolean {
        return running.get() && activeSessionId == sessionId
    }

    private companion object {
        const val ADTS_HEADER_LENGTH = 7
        const val BYTES_PER_SAMPLE = 2
        const val INPUT_DEQUEUE_TIMEOUT_US = 10_000L
        const val INPUT_DEQUEUE_ATTEMPTS = 3
        const val OUTPUT_DRAIN_WAIT_US = 5_000L
        const val ZERO_READ_SLEEP_MS = 2L
        const val STOP_WAIT_MS = 1_500L
    }
}
