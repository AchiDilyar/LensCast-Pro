package com.opencode.multilensipcam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class RtspSyncLatencyTest {

    private data class ParsedRtcpSr(
        val version: Int,
        val payloadType: Int,
        val lengthWordsMinusOne: Int,
        val ssrc: Int,
        val ntpSeconds: Int,
        val ntpFraction: Int,
        val rtpTimestamp: Int,
        val packetCount: Int,
        val octetCount: Int
    ) {
        fun ntpWallSeconds(): Double {
            val sec = ntpSeconds.toLong() and 0xFFFF_FFFFL
            val frac = ntpFraction.toLong() and 0xFFFF_FFFFL
            return sec.toDouble() + frac.toDouble() / 4_294_967_296.0
        }
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun parseRtcpSr(packet: ByteArray): ParsedRtcpSr {
        assertEquals(28, packet.size)
        return ParsedRtcpSr(
            version = (packet[0].toInt() ushr 6) and 0x03,
            payloadType = packet[1].toInt() and 0xFF,
            lengthWordsMinusOne = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF),
            ssrc = readBigEndianInt(packet, 4),
            ntpSeconds = readBigEndianInt(packet, 8),
            ntpFraction = readBigEndianInt(packet, 12),
            rtpTimestamp = readBigEndianInt(packet, 16),
            packetCount = readBigEndianInt(packet, 20),
            octetCount = readBigEndianInt(packet, 24)
        )
    }

    @Test
    fun aacAudioSpecificConfigHexMatchesStandardRates() {
        assertEquals("1188", RtspTransport.aacAudioSpecificConfigHex(48_000, 1))
        assertEquals("1208", RtspTransport.aacAudioSpecificConfigHex(44_100, 1))
        assertEquals("1190", RtspTransport.aacAudioSpecificConfigHex(48_000, 2))
        assertEquals("1210", RtspTransport.aacAudioSpecificConfigHex(44_100, 2))
    }

    @Test
    fun sharedClockAnchorAlignsVideoAndAudioToIdenticalNtpWallClock() {
        val anchorBootUs = 5_000_000_000L
        val anchorUnixMs = 1_735_000_000_500L // .500s fractional
        val anchor = RtspClockAnchor(
            anchorBootUs = anchorBootUs,
            anchorNtpMillis = anchorUnixMs,
            videoRtpBase = 0x1234_5678,
            audioRtpBase = 0x7654_3210
        )

        for (sampleRate in listOf(48_000, 44_100)) {
            // Simulate staggered SR emission: video SR at +10ms, audio SR at +135ms
            val videoSr = parseRtcpSr(
                anchor.buildVideoSenderReport(
                    ptsBootUs = anchorBootUs + 10_000L,
                    ssrc = 0x1111_2222,
                    packetCount = 1,
                    octetCount = 1200
                )
            )
            val audioSr = parseRtcpSr(
                anchor.buildAudioSenderReport(
                    ptsBootUs = anchorBootUs + 135_000L,
                    sampleRate = sampleRate,
                    ssrc = 0x3333_4444,
                    packetCount = 2,
                    octetCount = 400
                )
            )

            // Simultaneous capture instants: before anchor, +16.667ms, +2.345678s, +3600s
            val captureDeltasUs = listOf(-50_000L, 16_667L, 2_345_678L, 3_600_123_456L)
            for (deltaUs in captureDeltasUs) {
                val captureBootUs = anchorBootUs + deltaUs
                val videoRtp = anchor.videoRtpTimestamp(captureBootUs)
                val audioRtp = anchor.audioRtpTimestamp(captureBootUs, sampleRate)

                // Reconstruct NTP wall-clock seconds exactly as FFmpeg/VLC do from RTCP SR
                val videoDeltaTicks = (videoRtp - videoSr.rtpTimestamp).toLong()
                val audioDeltaTicks = (audioRtp - audioSr.rtpTimestamp).toLong()
                val videoWallSec = videoSr.ntpWallSeconds() + videoDeltaTicks / 90_000.0
                val audioWallSec = audioSr.ntpWallSeconds() + audioDeltaTicks / sampleRate.toDouble()

                assertEquals(
                    "Video and audio NTP wall times must align at sampleRate=$sampleRate deltaUs=$deltaUs",
                    videoWallSec,
                    audioWallSec,
                    0.0001 // < 0.1 ms
                )
            }
        }

        // Verify full microsecond precision (no whole-millisecond truncation) on 90kHz video clock:
        // 16,667 us * 90,000 / 1,000,000 = 1500.03 -> 1500 ticks (ms-truncated would wrongly be 1440!)
        val ticks60fps = anchor.videoRtpTimestamp(anchorBootUs + 16_667L) - anchor.videoRtpBase
        assertEquals(1500, ticks60fps)
    }

    @Test
    fun rtcpSenderReportBinaryStructureConformsToRfc3550() {
        val anchorBootUs = 1_000_000L
        val anchorUnixMs = 1_700_000_000_250L // exactly .250s
        val anchor = RtspClockAnchor(
            anchorBootUs = anchorBootUs,
            anchorNtpMillis = anchorUnixMs,
            videoRtpBase = 100_000,
            audioRtpBase = 200_000
        )

        val srBytes = anchor.buildVideoSenderReport(
            ptsBootUs = anchorBootUs + 250_000L, // +0.250s -> .500s fractional
            ssrc = 0x1A2B_3C4D,
            packetCount = 42,
            octetCount = 54_321
        )
        val sr = parseRtcpSr(srBytes)

        assertEquals(2, sr.version)
        assertEquals(200, sr.payloadType)
        assertEquals(6, sr.lengthWordsMinusOne)
        assertEquals(0x1A2B_3C4D, sr.ssrc)
        val expectedNtpSec = (1_700_000_000L + RtspTransport.NTP_UNIX_EPOCH_OFFSET_SECONDS).toInt()
        assertEquals(expectedNtpSec, sr.ntpSeconds)
        assertEquals(0x8000_0000.toInt(), sr.ntpFraction) // exact 0.500s
        assertEquals(100_000 + 22_500, sr.rtpTimestamp) // 0.25s * 90kHz = 22,500
        assertEquals(42, sr.packetCount)
        assertEquals(54_321, sr.octetCount)
    }

    @Test
    fun rtspStreamReaderSkipsInterleavedRtcpFramesBeforeRtspCommands() {
        val wire = ByteArrayOutputStream()
        // Interleaved binary RTCP RR on channel 1 containing '\r', '\n', '$' bytes inside payload
        val rtcpPayload1 = byteArrayOf(
            0x81.toByte(), 201.toByte(), 0x00, 0x01,
            '$'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte(), 0xFF.toByte()
        )
        wire.write('$'.code)
        wire.write(1)
        wire.write((rtcpPayload1.size ushr 8) and 0xFF)
        wire.write(rtcpPayload1.size and 0xFF)
        wire.write(rtcpPayload1)

        // Second interleaved RTCP RR on channel 3
        val rtcpPayload2 = ByteArray(28) { it.toByte() }
        wire.write('$'.code)
        wire.write(3)
        wire.write((rtcpPayload2.size ushr 8) and 0xFF)
        wire.write(rtcpPayload2.size and 0xFF)
        wire.write(rtcpPayload2)

        // Followed by GET_PARAMETER RTSP command
        wire.write("GET_PARAMETER rtsp://127.0.0.1:8554/live RTSP/1.0\r\nCSeq: 7\r\nSession: abc\r\n\r\n".toByteArray(StandardCharsets.UTF_8))

        // Another interleaved binary frame before TEARDOWN
        wire.write('$'.code)
        wire.write(1)
        wire.write(0)
        wire.write(4)
        wire.write(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()))
        wire.write("TEARDOWN rtsp://127.0.0.1:8554/live RTSP/1.0\r\nCSeq: 8\r\n\r\n".toByteArray(StandardCharsets.UTF_8))

        val reader = RtspStreamReader(BufferedInputStream(ByteArrayInputStream(wire.toByteArray())))

        assertEquals("GET_PARAMETER rtsp://127.0.0.1:8554/live RTSP/1.0", reader.readRequestLine())
        assertEquals("CSeq: 7", reader.readHeaderLine())
        assertEquals("Session: abc", reader.readHeaderLine())
        assertEquals("", reader.readHeaderLine())

        assertEquals("TEARDOWN rtsp://127.0.0.1:8554/live RTSP/1.0", reader.readRequestLine())
        assertEquals("CSeq: 8", reader.readHeaderLine())
        assertEquals("", reader.readHeaderLine())

        assertNull(reader.readRequestLine())
    }

    @Test
    fun isolatedMediaQueuePreventsCrossTrackCorruptionAndEnforcesKeyframeGating() {
        data class V(val id: Int, val ptsUs: Long)
        data class A(val id: Int, val ptsUs: Long)

        val queue = IsolatedRtspMediaQueue<V, A>(
            videoCapacity = 4,
            audioCapacity = 5,
            videoPtsProvider = { it.ptsUs },
            audioPtsProvider = { it.ptsUs }
        )

        // Start awaiting keyframe: P-frames dropped, audio unaffected
        queue.resetForPlay(awaitKeyFrame = true)
        assertTrue(queue.isAwaitingKeyFrame())
        assertFalse(queue.offerVideo(V(1, 100L), isKeyFrame = false, isCodecConfig = false))
        assertFalse(queue.offerVideo(V(2, 133L), isKeyFrame = false, isCodecConfig = true))
        queue.offerAudio(A(1, 110L))
        queue.offerAudio(A(2, 130L))
        assertEquals(0, queue.videoSize())
        assertEquals(2, queue.audioSize())

        // Keyframe unlocks video
        assertTrue(queue.offerVideo(V(3, 120L), isKeyFrame = true, isCodecConfig = false))
        assertFalse(queue.isAwaitingKeyFrame())
        assertEquals(1, queue.videoSize())

        // Chronological poll order: A(1, 110) -> V(3, 120) -> A(2, 130)
        assertEquals(IsolatedRtspMediaQueue.Dequeued.Audio(A(1, 110L)), queue.poll(50))
        assertEquals(IsolatedRtspMediaQueue.Dequeued.Video(V(3, 120L)), queue.poll(50))
        assertEquals(IsolatedRtspMediaQueue.Dequeued.Audio(A(2, 130L)), queue.poll(50))

        // Video overflow MUST NOT wipe queued audio packets
        repeat(3) { i -> queue.offerAudio(A(10 + i, 200L + i * 20L)) }
        repeat(4) { i -> queue.offerVideo(V(10 + i, 200L + i * 33L), isKeyFrame = i == 0, isCodecConfig = false) }
        assertEquals(4, queue.videoSize())
        assertEquals(3, queue.audioSize())

        // 5th non-keyframe overflows video -> clears video & enters awaitingKeyFrame, leaves all 3 audio packets intact
        assertFalse(queue.offerVideo(V(99, 400L), isKeyFrame = false, isCodecConfig = false))
        assertEquals(0, queue.videoSize())
        assertTrue(queue.isAwaitingKeyFrame())
        assertEquals(3, queue.audioSize())

        // Audio overflow MUST NOT drop queued video frames
        assertTrue(queue.offerVideo(V(100, 500L), isKeyFrame = true, isCodecConfig = false))
        assertTrue(queue.offerVideo(V(101, 533L), isKeyFrame = false, isCodecConfig = false))
        repeat(10) { i -> queue.offerAudio(A(100 + i, 500L + i * 20L)) }
        assertEquals(2, queue.videoSize())
        assertEquals(5, queue.audioSize())
    }

    @Test
    fun base64EncoderMatchesJvmStandard() {
        val samples = listOf(
            byteArrayOf(),
            byteArrayOf(0x67),
            byteArrayOf(0x67, 0x42),
            byteArrayOf(0x67, 0x42, 0x00, 0x1E, 0xAB.toByte(), 0x40, 0x50, 0x1E),
            byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        )
        for (sample in samples) {
            assertEquals(
                Base64.getEncoder().encodeToString(sample),
                RtspTransport.encodeBase64NoWrap(sample)
            )
        }
    }

    @Test
    fun endToEndLoopbackRtspSessionSendsSpropRtpInfoKeyframeRequestAndSyncedRtcpSr() {
        val port = ServerSocket(0).use { it.localPort }
        val fakeBootUs = AtomicLong(10_000_000L)
        val fakeWallMs = AtomicLong(1_735_000_000_000L)
        val streamRequested = AtomicInteger(0)
        val keyframeRequested = CountDownLatch(1)

        val sps = byteArrayOf(0x67, 0x42, 0xE0.toByte(), 0x1F, 0x8D.toByte(), 0x68, 0x05)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val pFrame = byteArrayOf(0x41, 0x9A.toByte(), 0x01, 0x02, 0x03)
        val idrFrame = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x21, 0x10)
        val startCode = byteArrayOf(0, 0, 0, 1)

        lateinit var server: RtspServer
        server = RtspServer(
            port = port,
            streamRequestHandler = {
                if (streamRequested.incrementAndGet() == 1) {
                    // Simulate cold encoder delivering SPS/PPS 30ms after DESCRIBE triggers stream warmup
                    Thread {
                        Thread.sleep(30)
                        server.updateH264(
                            H264AccessUnit(
                                bytes = startCode + sps + startCode + pps,
                                isKeyFrame = false,
                                isCodecConfig = true,
                                presentationTimeUs = fakeBootUs.get()
                            )
                        )
                    }.start()
                }
                true
            },
            audioAvailableProvider = { true },
            clientCountChanged = {},
            bootTimeUsProvider = { fakeBootUs.get() },
            wallTimeMillisProvider = { fakeWallMs.get() }
        )
        server.setAudioSampleRate(48_000)
        server.setKeyframeRequestHandler { keyframeRequested.countDown() }
        assertTrue(server.start())

        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))

                fun sendRtsp(req: String) {
                    out.write(req.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }

                fun readRtspResponse(): Pair<String, String> {
                    val headerBuf = StringBuilder()
                    var contentLength = 0
                    while (true) {
                        val lineBytes = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            assertTrue("Unexpected EOF reading RTSP response", b != -1)
                            if (b == '\n'.code) break
                            if (b != '\r'.code) lineBytes.write(b)
                        }
                        val line = lineBytes.toString(StandardCharsets.UTF_8.name())
                        if (line.isEmpty()) break
                        headerBuf.append(line).append("\n")
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toInt()
                        }
                    }
                    val body = if (contentLength > 0) {
                        val bytes = ByteArray(contentLength)
                        input.readFully(bytes)
                        String(bytes, StandardCharsets.UTF_8)
                    } else {
                        ""
                    }
                    return headerBuf.toString() to body
                }

                // 1. DESCRIBE should warm up stream and return sprop-parameter-sets + 48kHz AAC config=1188
                sendRtsp("DESCRIBE rtsp://127.0.0.1:$port/live RTSP/1.0\r\nCSeq: 1\r\nAccept: application/sdp\r\n\r\n")
                val (descHeaders, sdp) = readRtspResponse()
                assertTrue(descHeaders.contains("200 OK"))
                assertTrue("SDP must contain sprop-parameter-sets:\n$sdp", sdp.contains("sprop-parameter-sets="))
                assertTrue("SDP must advertise 48000 Hz:\n$sdp", sdp.contains("mpeg4-generic/48000/1"))
                assertTrue("SDP must advertise config=1188:\n$sdp", sdp.contains("config=1188"))

                // 2. SETUP video (0-1) & audio (2-3)
                sendRtsp("SETUP rtsp://127.0.0.1:$port/live/trackID=0 RTSP/1.0\r\nCSeq: 2\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n")
                val (setupV, _) = readRtspResponse()
                assertTrue(setupV.contains("200 OK"))
                val session = setupV.lines().first { it.startsWith("Session:") }.substringAfter(':').trim()

                sendRtsp("SETUP rtsp://127.0.0.1:$port/live/trackID=1 RTSP/1.0\r\nCSeq: 3\r\nSession: $session\r\nTransport: RTP/AVP/TCP;unicast;interleaved=2-3\r\n\r\n")
                val (setupA, _) = readRtspResponse()
                assertTrue(setupA.contains("200 OK"))

                // 3. PLAY -> verify Range, RTP-Info, and immediate keyframe request callback
                sendRtsp("PLAY rtsp://127.0.0.1:$port/live RTSP/1.0\r\nCSeq: 4\r\nSession: $session\r\n\r\n")
                val (playHeaders, _) = readRtspResponse()
                assertTrue(playHeaders.contains("200 OK"))
                assertTrue("PLAY must include Range: npt=now-:\n$playHeaders", playHeaders.contains("Range: npt=now-"))
                assertTrue("PLAY must include RTP-Info:\n$playHeaders", playHeaders.contains("RTP-Info:"))
                assertTrue("PLAY must request immediate IDR", keyframeRequested.await(1, TimeUnit.SECONDS))

                // 4. Feed a mid-GOP P-frame (MUST be gated!) then a simultaneous IDR + AAC frame
                fakeBootUs.set(10_500_000L)
                server.updateH264(
                    H264AccessUnit(
                        bytes = startCode + pFrame,
                        isKeyFrame = false,
                        isCodecConfig = false,
                        presentationTimeUs = 10_450_000L
                    )
                )

                val syncCapturePtsUs = 10_500_000L
                server.updateH264(
                    H264AccessUnit(
                        bytes = startCode + idrFrame, // intentionally omits SPS/PPS to test auto-prepend
                        isKeyFrame = true,
                        isCodecConfig = false,
                        presentationTimeUs = syncCapturePtsUs
                    )
                )
                server.updateAudio(
                    AacAccessUnit(
                        bytes = byteArrayOf(0x11, 0x22, 0x33, 0x44),
                        presentationTimeUs = syncCapturePtsUs
                    )
                )

                // Read interleaved packets until we have Video SR (ch1), Audio SR (ch3),
                // Video RTP packets (ch0: SPS, PPS, IDR), and Audio RTP packet (ch2)
                var videoSr: ParsedRtcpSr? = null
                var audioSr: ParsedRtcpSr? = null
                val videoRtpNalTypes = mutableListOf<Int>()
                var videoRtpTs: Int? = null
                var audioRtpTs: Int? = null

                while (videoSr == null || audioSr == null || videoRtpNalTypes.size < 3 || audioRtpTs == null) {
                    val marker = input.read()
                    assertEquals('$'.code, marker)
                    val channel = input.read()
                    val length = input.readUnsignedShort()
                    val payload = ByteArray(length)
                    input.readFully(payload)

                    when (channel) {
                        0 -> {
                            videoRtpTs = readBigEndianInt(payload, 4)
                            val nalType = payload[12].toInt() and 0x1F
                            videoRtpNalTypes += nalType
                        }
                        1 -> videoSr = parseRtcpSr(payload)
                        2 -> audioRtpTs = readBigEndianInt(payload, 4)
                        3 -> audioSr = parseRtcpSr(payload)
                    }
                }

                // Mid-GOP P-frame (nalType=1) must NOT appear; first video packets must be SPS(7), PPS(8), IDR(5)
                assertEquals(listOf(7, 8, 5), videoRtpNalTypes)
                assertNotNull(videoSr)
                assertNotNull(audioSr)
                assertNotNull(videoRtpTs)
                assertNotNull(audioRtpTs)

                val vWall = videoSr!!.ntpWallSeconds() + (videoRtpTs!! - videoSr.rtpTimestamp) / 90_000.0
                val aWall = audioSr!!.ntpWallSeconds() + (audioRtpTs!! - audioSr.rtpTimestamp) / 48_000.0
                assertTrue("Expected <0.1ms A/V sync offset, got ${abs(vWall - aWall) * 1000.0} ms", abs(vWall - aWall) < 0.0001)

                // 5. Send interleaved binary RTCP RR from client followed by TEARDOWN -> server must reply 200 OK (never 405)
                val rrFrame = byteArrayOf(
                    '$'.code.toByte(), 1, 0, 8,
                    0x80.toByte(), 201.toByte(), 0, 1, 0x11, 0x22, 0x33, 0x44
                )
                out.write(rrFrame)
                sendRtsp("TEARDOWN rtsp://127.0.0.1:$port/live RTSP/1.0\r\nCSeq: 5\r\nSession: $session\r\n\r\n")

                // Skip any interleaved media packets until RTSP text response arrives
                val responseFirstByte = run {
                    var b: Int
                    while (true) {
                        b = input.read()
                        assertTrue(b != -1)
                        if (b == '$'.code) {
                            input.read()
                            val len = input.readUnsignedShort()
                            input.skipBytes(len)
                            continue
                        }
                        break
                    }
                    b
                }
                val restOfStatus = ByteArrayOutputStream()
                restOfStatus.write(responseFirstByte)
                while (true) {
                    val b = input.read()
                    if (b == -1 || b == '\n'.code) break
                    if (b != '\r'.code) restOfStatus.write(b)
                }
                val statusLine = restOfStatus.toString(StandardCharsets.UTF_8.name())
                assertEquals("RTSP/1.0 200 OK", statusLine)
            }
        } finally {
            server.stop()
        }
    }
}
