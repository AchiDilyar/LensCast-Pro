package com.opencode.multilensipcam

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object RtspTransport {
    const val DEFAULT_AUDIO_SAMPLE_RATE = 48_000
    const val VIDEO_CLOCK_RATE = 90_000L
    const val NTP_UNIX_EPOCH_OFFSET_SECONDS = 2_208_988_800L
    const val RTCP_SR_PACKET_SIZE = 28
    const val RTCP_PT_SR = 200

    private val AAC_SAMPLE_RATE_INDICES = mapOf(
        96_000 to 0,
        88_200 to 1,
        64_000 to 2,
        48_000 to 3,
        44_100 to 4,
        32_000 to 5,
        24_000 to 6,
        22_050 to 7,
        16_000 to 8,
        12_000 to 9,
        11_025 to 10,
        8_000 to 11,
        7_350 to 12
    )

    private val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()

    fun tcpOffer(transport: String): String? = transport.split(',')
        .map { it.trim() }
        .firstOrNull { it.substringBefore(';').trim().equals("RTP/AVP/TCP", ignoreCase = true) }

    /**
     * Computes ISO 14496-3 2-byte AudioSpecificConfig hex for AAC-LC (audioObjectType = 2).
     * Examples: 48000 Hz mono -> "1188", 44100 Hz mono -> "1208".
     */
    fun aacAudioSpecificConfigHex(sampleRate: Int, channelCount: Int = 1): String {
        val freqIndex = AAC_SAMPLE_RATE_INDICES[sampleRate] ?: 3 // default 48000 Hz
        val channels = channelCount.coerceIn(1, 7)
        val config = (2 shl 11) or (freqIndex shl 7) or (channels shl 3)
        return "%04X".format(Locale.US, config)
    }

    /**
     * Encodes bytes as standard RFC 4648 Base64 without line wraps (pure JVM, API 25+ safe).
     */
    fun encodeBase64NoWrap(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            out.append(BASE64_ALPHABET[b0 ushr 2])
            out.append(BASE64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(if (hasB1) BASE64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            out.append(if (hasB2) BASE64_ALPHABET[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    /**
     * Builds a 28-byte RFC 3550 §6.4.1 RTCP Sender Report (V=2, P=0, RC=0, PT=200, length=6).
     */
    fun buildRtcpSenderReport(
        ssrc: Int,
        ntpSeconds: Int,
        ntpFraction: Int,
        rtpTimestamp: Int,
        senderPacketCount: Int,
        senderOctetCount: Int
    ): ByteArray {
        val packet = ByteArray(RTCP_SR_PACKET_SIZE)
        packet[0] = 0x80.toByte() // V=2, P=0, RC=0
        packet[1] = RTCP_PT_SR.toByte() // PT=200 (SR)
        packet[2] = 0x00
        packet[3] = 0x06 // length = 6 (7 * 32-bit words - 1 = 28 bytes)
        writeInt(packet, 4, ssrc)
        writeInt(packet, 8, ntpSeconds)
        writeInt(packet, 12, ntpFraction)
        writeInt(packet, 16, rtpTimestamp)
        writeInt(packet, 20, senderPacketCount)
        writeInt(packet, 24, senderOctetCount)
        return packet
    }

    fun writeInt(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr 24) and 0xFF).toByte()
        out[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 3] = (value and 0xFF).toByte()
    }
}

/**
 * Shared monotonic-to-NTP clock anchor mapping CLOCK_BOOTTIME microseconds
 * to synchronized 90kHz video RTP, audio sample-rate RTP, and 64-bit NTP timestamps.
 */
data class RtspClockAnchor(
    val anchorBootUs: Long,
    val anchorNtpMillis: Long,
    val videoRtpBase: Int,
    val audioRtpBase: Int
) {
    data class NtpTimestamp(
        val seconds: Int,
        val fraction: Int
    ) {
        fun toSecondsDouble(): Double {
            val sec = seconds.toLong() and 0xFFFF_FFFFL
            val frac = fraction.toLong() and 0xFFFF_FFFFL
            return sec.toDouble() + frac.toDouble() / 4_294_967_296.0
        }
    }

    fun videoRtpTimestamp(ptsBootUs: Long): Int {
        val deltaUs = ptsBootUs - anchorBootUs
        val ticks = scaleUsToTicks(deltaUs, RtspTransport.VIDEO_CLOCK_RATE)
        return (videoRtpBase.toLong() + ticks).toInt()
    }

    fun audioRtpTimestamp(ptsBootUs: Long, sampleRate: Int): Int {
        val deltaUs = ptsBootUs - anchorBootUs
        val ticks = scaleUsToTicks(deltaUs, sampleRate.toLong())
        return (audioRtpBase.toLong() + ticks).toInt()
    }

    fun ntpTimestamp(ptsBootUs: Long): NtpTimestamp {
        val deltaUs = ptsBootUs - anchorBootUs
        val unixUs = anchorNtpMillis * 1_000L + deltaUs
        val unixSeconds = Math.floorDiv(unixUs, 1_000_000L)
        val remUs = Math.floorMod(unixUs, 1_000_000L) // [0, 999_999]
        val ntpSeconds = (unixSeconds + RtspTransport.NTP_UNIX_EPOCH_OFFSET_SECONDS).toInt()
        val ntpFraction = (((remUs shl 32) + 500_000L) / 1_000_000L).toInt()
        return NtpTimestamp(seconds = ntpSeconds, fraction = ntpFraction)
    }

    fun buildVideoSenderReport(
        ptsBootUs: Long,
        ssrc: Int,
        packetCount: Int,
        octetCount: Int
    ): ByteArray {
        val ntp = ntpTimestamp(ptsBootUs)
        val rtp = videoRtpTimestamp(ptsBootUs)
        return RtspTransport.buildRtcpSenderReport(
            ssrc = ssrc,
            ntpSeconds = ntp.seconds,
            ntpFraction = ntp.fraction,
            rtpTimestamp = rtp,
            senderPacketCount = packetCount,
            senderOctetCount = octetCount
        )
    }

    fun buildAudioSenderReport(
        ptsBootUs: Long,
        sampleRate: Int,
        ssrc: Int,
        packetCount: Int,
        octetCount: Int
    ): ByteArray {
        val ntp = ntpTimestamp(ptsBootUs)
        val rtp = audioRtpTimestamp(ptsBootUs, sampleRate)
        return RtspTransport.buildRtcpSenderReport(
            ssrc = ssrc,
            ntpSeconds = ntp.seconds,
            ntpFraction = ntp.fraction,
            rtpTimestamp = rtp,
            senderPacketCount = packetCount,
            senderOctetCount = octetCount
        )
    }

    companion object {
        fun scaleUsToTicks(deltaUs: Long, clockRate: Long): Long {
            val seconds = Math.floorDiv(deltaUs, 1_000_000L)
            val remUs = Math.floorMod(deltaUs, 1_000_000L)
            return seconds * clockRate + (remUs * clockRate + 500_000L) / 1_000_000L
        }
    }
}

/**
 * Reads RTSP text requests from a TCP stream while transparently skipping
 * RFC 2326 §10.12 interleaved binary frames (`$`, channel, 2-byte length, payload).
 */
class RtspStreamReader(private val input: BufferedInputStream) {
    fun readRequestLine(): String? {
        while (true) {
            val first = input.read()
            if (first == -1) return null
            if (first == '$'.code) {
                if (!skipInterleavedFrame()) return null
                continue
            }
            if (first == '\r'.code || first == '\n'.code) {
                continue
            }
            val line = readLineRemainder(first) ?: return null
            if (line.isNotBlank()) return line
        }
    }

    fun readHeaderLine(): String? {
        val first = input.read()
        if (first == -1) return null
        if (first == '\r'.code) {
            input.mark(1)
            val next = input.read()
            if (next != -1 && next != '\n'.code) {
                input.reset()
            }
            return ""
        }
        if (first == '\n'.code) return ""
        return readLineRemainder(first)
    }

    fun skipBytesExact(count: Int): Boolean {
        var remaining = count
        val scratch = ByteArray(minOf(remaining.coerceAtLeast(1), 1024))
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(remaining, scratch.size))
            if (read == -1) return false
            remaining -= read
        }
        return true
    }

    private fun skipInterleavedFrame(): Boolean {
        val channel = input.read()
        val lenHi = input.read()
        val lenLo = input.read()
        if (channel == -1 || lenHi == -1 || lenLo == -1) return false
        val length = ((lenHi and 0xFF) shl 8) or (lenLo and 0xFF)
        return skipBytesExact(length)
    }

    private fun readLineRemainder(firstByte: Int): String? {
        val out = ByteArrayOutputStream(128)
        out.write(firstByte)
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b == '\r'.code) {
                input.mark(1)
                val next = input.read()
                if (next != -1 && next != '\n'.code) {
                    input.reset()
                }
                break
            }
            out.write(b)
            if (out.size() > MAX_LINE_BYTES) {
                throw IOException("RTSP line exceeds $MAX_LINE_BYTES bytes")
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private companion object {
        const val MAX_LINE_BYTES = 8_192
    }
}

/**
 * Isolated low-latency per-client media queue with independent video and audio budgets.
 * Video overflow sheds only video (never audio) and resyncs on the next keyframe;
 * audio overflow sheds only the oldest audio packet (never corrupting H.264 P-frames).
 */
class IsolatedRtspMediaQueue<V, A>(
    private val videoCapacity: Int = DEFAULT_VIDEO_CAPACITY,
    private val audioCapacity: Int = DEFAULT_AUDIO_CAPACITY,
    private val videoPtsProvider: (V) -> Long,
    private val audioPtsProvider: (A) -> Long
) {
    sealed class Dequeued<out V, out A> {
        data class Video<V>(val item: V) : Dequeued<V, Nothing>()
        data class Audio<A>(val item: A) : Dequeued<Nothing, A>()
    }

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val videoQueue = ArrayDeque<V>(videoCapacity)
    private val audioQueue = ArrayDeque<A>(audioCapacity)
    private var awaitingKeyFrame = false

    fun resetForPlay(awaitKeyFrame: Boolean) {
        lock.withLock {
            videoQueue.clear()
            audioQueue.clear()
            awaitingKeyFrame = awaitKeyFrame
        }
    }

    fun isAwaitingKeyFrame(): Boolean = lock.withLock { awaitingKeyFrame }

    fun videoSize(): Int = lock.withLock { videoQueue.size }

    fun audioSize(): Int = lock.withLock { audioQueue.size }

    fun offerVideo(item: V, isKeyFrame: Boolean, isCodecConfig: Boolean): Boolean {
        return lock.withLock {
            if (isCodecConfig) {
                if (awaitingKeyFrame) {
                    // Parameter sets are cached and prepended cleanly when the first IDR arrives.
                    return@withLock false
                }
                if (videoQueue.size >= videoCapacity) {
                    videoQueue.pollFirst()
                }
                videoQueue.addLast(item)
                notEmpty.signal()
                return@withLock true
            }
            if (awaitingKeyFrame) {
                if (!isKeyFrame) return@withLock false
                awaitingKeyFrame = false
            }
            if (videoQueue.size >= videoCapacity) {
                videoQueue.clear()
                if (isKeyFrame) {
                    videoQueue.addLast(item)
                    notEmpty.signal()
                    return@withLock true
                } else {
                    awaitingKeyFrame = true
                    return@withLock false
                }
            }
            videoQueue.addLast(item)
            notEmpty.signal()
            true
        }
    }

    fun offerAudio(item: A) {
        lock.withLock {
            while (audioQueue.size >= audioCapacity) {
                audioQueue.pollFirst()
            }
            audioQueue.addLast(item)
            notEmpty.signal()
        }
    }

    @Throws(InterruptedException::class)
    fun poll(timeoutMs: Long): Dequeued<V, A>? {
        var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        lock.withLock {
            while (videoQueue.isEmpty() && audioQueue.isEmpty()) {
                if (remainingNanos <= 0L) return null
                remainingNanos = notEmpty.awaitNanos(remainingNanos)
            }
            val nextVideo = videoQueue.peekFirst()
            val nextAudio = audioQueue.peekFirst()
            return when {
                nextVideo != null && nextAudio != null -> {
                    if (audioPtsProvider(nextAudio) <= videoPtsProvider(nextVideo)) {
                        Dequeued.Audio(audioQueue.removeFirst())
                    } else {
                        Dequeued.Video(videoQueue.removeFirst())
                    }
                }
                nextAudio != null -> Dequeued.Audio(audioQueue.removeFirst())
                else -> Dequeued.Video(videoQueue.removeFirst())
            }
        }
    }

    fun clear() {
        lock.withLock {
            videoQueue.clear()
            audioQueue.clear()
            awaitingKeyFrame = false
        }
    }

    companion object {
        const val DEFAULT_VIDEO_CAPACITY = 8
        const val DEFAULT_AUDIO_CAPACITY = 15
    }
}
