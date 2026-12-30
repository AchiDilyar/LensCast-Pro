package com.opencode.multilensipcam

import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RtspServer @JvmOverloads constructor(
    private val port: Int,
    private val streamRequestHandler: () -> Boolean,
    private val audioAvailableProvider: () -> Boolean,
    private val clientCountChanged: () -> Unit,
    private val bootTimeUsProvider: () -> Long = { SystemClock.elapsedRealtimeNanos() / 1_000L },
    private val wallTimeMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    private data class QueuedVideo(
        val nals: List<ByteArray>,
        val ptsBootUs: Long,
        val isKeyFrame: Boolean,
        val isCodecConfig: Boolean
    )

    private data class QueuedAudio(
        val payload: ByteArray,
        val ptsBootUs: Long
    )

    private data class RtspClient(
        val socket: Socket,
        val output: BufferedOutputStream,
        val sessionId: String,
        var videoRtpChannel: Int = 0,
        var videoRtcpChannel: Int = 1,
        var audioRtpChannel: Int = 2,
        var audioRtcpChannel: Int = 3,
        var videoTrackUrl: String? = null,
        var audioTrackUrl: String? = null,
        var videoSetup: Boolean = false,
        var audioSetup: Boolean = false,
        @Volatile var audioSampleRate: Int = RtspTransport.DEFAULT_AUDIO_SAMPLE_RATE,
        @Volatile var playing: Boolean = false,
        var videoSequence: Int = 0,
        var audioSequence: Int = 0,
        val videoSsrc: Int = nextSsrc(),
        val audioSsrc: Int = nextSsrc(),
        var videoPacketCount: Int = 0,
        var videoOctetCount: Int = 0,
        var audioPacketCount: Int = 0,
        var audioOctetCount: Int = 0,
        var videoSrSent: Boolean = false,
        var audioSrSent: Boolean = false,
        var lastVideoSrSentBootUs: Long = Long.MIN_VALUE,
        var lastAudioSrSentBootUs: Long = Long.MIN_VALUE,
        val writeLock: Any = Object(),
        val mediaQueue: IsolatedRtspMediaQueue<QueuedVideo, QueuedAudio> = IsolatedRtspMediaQueue(
            videoCapacity = VIDEO_QUEUE_CAPACITY,
            audioCapacity = AUDIO_QUEUE_CAPACITY,
            videoPtsProvider = { it.ptsBootUs },
            audioPtsProvider = { it.ptsBootUs }
        ),
        val closed: AtomicBoolean = AtomicBoolean(false),
        @Volatile var writerTask: Future<*>? = null
    )

    private data class H264ParameterSets(
        val sps: ByteArray?,
        val pps: ByteArray?
    )

    private val running = AtomicBoolean(false)
    private val clients = CopyOnWriteArrayList<RtspClient>()
    private val lifecycleLock = Object()
    private val parameterSetsLock = Object()
    private val clockAnchorLock = Object()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var latestCodecConfig: ByteArray? = null

    @Volatile
    private var latestParameterSets: H264ParameterSets = H264ParameterSets(sps = null, pps = null)

    @Volatile
    private var activeAudioSampleRate: Int = RtspTransport.DEFAULT_AUDIO_SAMPLE_RATE

    @Volatile
    private var keyframeRequestHandler: (() -> Unit)? = null

    @Volatile
    private var sessionClockAnchor: RtspClockAnchor? = null

    val clientCount: Int
        get() = clients.count { it.playing && (it.videoSetup || it.audioSetup) }

    val isRunning: Boolean
        get() = running.get() && serverSocket?.isClosed == false

    fun setAudioSampleRate(sampleRate: Int) {
        if (sampleRate > 0) {
            activeAudioSampleRate = sampleRate
        }
    }

    fun setKeyframeRequestHandler(handler: (() -> Unit)?) {
        keyframeRequestHandler = handler
    }

    fun start(): Boolean {
        synchronized(lifecycleLock) {
            if (running.get()) return true
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port))
            } catch (exception: Exception) {
                running.set(false)
                runCatching { socket.close() }
                serverSocket = null
                runCatching { Log.w(TAG, "RTSP bind failed on port $port", exception) }
                return false
            }
            resetClockAnchor()
            running.set(true)
            serverSocket = socket
            val currentExecutor = Executors.newCachedThreadPool()
            executor = currentExecutor
            currentExecutor.execute { acceptClients(socket, currentExecutor) }
            return true
        }
    }

    private fun acceptClients(socket: ServerSocket, currentExecutor: ExecutorService) {
        while (running.get()) {
            try {
                val client = socket.accept()
                runCatching {
                    client.tcpNoDelay = true
                    client.sendBufferSize = SOCKET_SEND_BUFFER_BYTES
                }
                currentExecutor.execute { handleClient(client) }
            } catch (exception: Exception) {
                if (!running.get()) return
                runCatching { Log.w(TAG, "RTSP accept failed", exception) }
            }
        }
    }

    fun closeActiveStreams() {
        clients.forEach { client ->
            client.closed.set(true)
            client.playing = false
            client.mediaQueue.clear()
            client.writerTask?.cancel(true)
            runCatching { client.socket.close() }
        }
        clients.clear()
        clearCachedVideoConfig()
        resetClockAnchor()
        clientCountChanged()
    }

    fun stop() {
        running.set(false)
        closeActiveStreams()
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
    }

    fun clearCachedVideoConfig() {
        synchronized(parameterSetsLock) {
            latestCodecConfig = null
            latestParameterSets = H264ParameterSets(sps = null, pps = null)
            parameterSetsLock.notifyAll()
        }
    }

    fun updateH264(accessUnit: H264AccessUnit) {
        val nals = splitAnnexBNalUnits(accessUnit.bytes)
        if (nals.isEmpty()) return
        updateCachedVideoConfig(accessUnit, nals)
        if (clients.isEmpty()) return
        val ptsBootUs = if (accessUnit.presentationTimeUs > 0L) {
            accessUnit.presentationTimeUs
        } else {
            bootTimeUsProvider()
        }
        val item = QueuedVideo(
            nals = nals,
            ptsBootUs = ptsBootUs,
            isKeyFrame = accessUnit.isKeyFrame,
            isCodecConfig = accessUnit.isCodecConfig
        )
        clients.forEach { client ->
            if (!client.playing || !client.videoSetup || client.closed.get()) return@forEach
            client.mediaQueue.offerVideo(
                item = item,
                isKeyFrame = item.isKeyFrame,
                isCodecConfig = item.isCodecConfig
            )
        }
    }

    fun updateAudio(accessUnit: AacAccessUnit) {
        val payload = stripAdtsHeader(accessUnit.bytes)
        if (payload.isEmpty() || clients.isEmpty()) return
        val ptsBootUs = if (accessUnit.presentationTimeUs > 0L) {
            accessUnit.presentationTimeUs
        } else {
            bootTimeUsProvider()
        }
        val item = QueuedAudio(payload = payload, ptsBootUs = ptsBootUs)
        clients.forEach { client ->
            if (!client.playing || !client.audioSetup || client.closed.get()) return@forEach
            client.mediaQueue.offerAudio(item)
        }
    }

    private fun ensureClockAnchor(): RtspClockAnchor {
        sessionClockAnchor?.let { return it }
        return synchronized(clockAnchorLock) {
            sessionClockAnchor ?: createClockAnchor().also { sessionClockAnchor = it }
        }
    }

    private fun resetClockAnchor() {
        synchronized(clockAnchorLock) {
            sessionClockAnchor = createClockAnchor()
        }
    }

    private fun createClockAnchor(): RtspClockAnchor {
        val rtpSeed = rtpBaseCounter.addAndGet(0x0010_0000)
        return RtspClockAnchor(
            anchorBootUs = bootTimeUsProvider(),
            anchorNtpMillis = wallTimeMillisProvider(),
            videoRtpBase = rtpSeed,
            audioRtpBase = rtpSeed xor 0x0005_A5A5
        )
    }

    private fun startClientMediaWriter(client: RtspClient) {
        val currentExecutor = executor ?: return
        client.writerTask?.cancel(true)
        client.writerTask = currentExecutor.submit {
            try {
                while (running.get() && !client.closed.get() && !client.socket.isClosed) {
                    val item = try {
                        client.mediaQueue.poll(250L)
                    } catch (_: InterruptedException) {
                        break
                    } ?: continue
                    when (item) {
                        is IsolatedRtspMediaQueue.Dequeued.Video -> writeVideoAccessUnit(client, item.item)
                        is IsolatedRtspMediaQueue.Dequeued.Audio -> writeAudioPacket(client, item.item)
                    }
                }
            } catch (_: Exception) {
                removeClient(client)
            }
        }
    }

    private fun writeVideoAccessUnit(client: RtspClient, item: QueuedVideo) {
        val anchor = ensureClockAnchor()
        val nowBootUs = bootTimeUsProvider()
        val rtpTimestamp = anchor.videoRtpTimestamp(item.ptsBootUs)
        val nalsToSend = ensureParameterSetsOnKeyFrame(item)

        synchronized(client.writeLock) {
            if (!client.videoSrSent) {
                writeVideoSenderReportLocked(client, anchor, item.ptsBootUs)
                client.videoSrSent = true
                client.lastVideoSrSentBootUs = nowBootUs
                // If audio already started, send a fresh paired audio SR immediately so players
                // hold an anchored SR pair for BOTH tracks without waiting for the 1s timer.
                if (client.audioSetup && client.audioSrSent) {
                    writeAudioSenderReportLocked(client, anchor, item.ptsBootUs)
                    client.lastAudioSrSentBootUs = nowBootUs
                }
            } else if (nowBootUs - client.lastVideoSrSentBootUs >= RTCP_SR_INTERVAL_US) {
                writeVideoSenderReportLocked(client, anchor, item.ptsBootUs)
                client.lastVideoSrSentBootUs = nowBootUs
            }

            nalsToSend.forEachIndexed { index, nal ->
                writeH264NalLocked(
                    client = client,
                    nal = nal,
                    timestamp = rtpTimestamp,
                    marker = index == nalsToSend.lastIndex
                )
            }
            client.output.flush()
        }
    }

    private fun writeAudioPacket(client: RtspClient, item: QueuedAudio) {
        val anchor = ensureClockAnchor()
        val nowBootUs = bootTimeUsProvider()
        val sampleRate = client.audioSampleRate
        val rtpTimestamp = anchor.audioRtpTimestamp(item.ptsBootUs, sampleRate)
        val payload = item.payload
        val auHeader = payload.size shl 3
        val rtpPayload = ByteArray(4 + payload.size)
        rtpPayload[0] = 0
        rtpPayload[1] = 16
        rtpPayload[2] = ((auHeader shr 8) and 0xFF).toByte()
        rtpPayload[3] = (auHeader and 0xFF).toByte()
        payload.copyInto(rtpPayload, 4)

        synchronized(client.writeLock) {
            if (!client.audioSrSent) {
                writeAudioSenderReportLocked(client, anchor, item.ptsBootUs)
                client.audioSrSent = true
                client.lastAudioSrSentBootUs = nowBootUs
                // Immediately pair with a fresh video SR so players lock A/V sync right away.
                if (client.videoSetup && client.videoSrSent) {
                    writeVideoSenderReportLocked(client, anchor, item.ptsBootUs)
                    client.lastVideoSrSentBootUs = nowBootUs
                }
            } else if (nowBootUs - client.lastAudioSrSentBootUs >= RTCP_SR_INTERVAL_US) {
                writeAudioSenderReportLocked(client, anchor, item.ptsBootUs)
                client.lastAudioSrSentBootUs = nowBootUs
            }

            writeInterleavedRtpLocked(
                client = client,
                channel = client.audioRtpChannel,
                payloadType = AAC_PAYLOAD_TYPE,
                marker = true,
                sequence = client.audioSequence++,
                timestamp = rtpTimestamp,
                ssrc = client.audioSsrc,
                payload = rtpPayload
            )
            client.audioPacketCount += 1
            client.audioOctetCount += rtpPayload.size
            client.output.flush()
        }
    }

    private fun writeVideoSenderReportLocked(
        client: RtspClient,
        anchor: RtspClockAnchor,
        ptsBootUs: Long
    ) {
        val sr = anchor.buildVideoSenderReport(
            ptsBootUs = ptsBootUs,
            ssrc = client.videoSsrc,
            packetCount = client.videoPacketCount,
            octetCount = client.videoOctetCount
        )
        writeInterleavedFrameLocked(client, client.videoRtcpChannel, sr)
    }

    private fun writeAudioSenderReportLocked(
        client: RtspClient,
        anchor: RtspClockAnchor,
        ptsBootUs: Long
    ) {
        val sr = anchor.buildAudioSenderReport(
            ptsBootUs = ptsBootUs,
            sampleRate = client.audioSampleRate,
            ssrc = client.audioSsrc,
            packetCount = client.audioPacketCount,
            octetCount = client.audioOctetCount
        )
        writeInterleavedFrameLocked(client, client.audioRtcpChannel, sr)
    }

    private fun ensureParameterSetsOnKeyFrame(item: QueuedVideo): List<ByteArray> {
        if (!item.isKeyFrame) return item.nals
        var hasSps = false
        var hasPps = false
        item.nals.forEach { nal ->
            when (nalType(nal)) {
                7 -> hasSps = true
                8 -> hasPps = true
            }
        }
        if (hasSps && hasPps) return item.nals
        val cached = latestParameterSets
        val prefix = ArrayList<ByteArray>(2)
        if (!hasSps) cached.sps?.let { prefix.add(it) }
        if (!hasPps) cached.pps?.let { prefix.add(it) }
        if (prefix.isEmpty()) return item.nals
        return prefix + item.nals
    }

    private fun updateCachedVideoConfig(accessUnit: H264AccessUnit, nals: List<ByteArray>) {
        synchronized(parameterSetsLock) {
            if (accessUnit.isCodecConfig) {
                latestCodecConfig = accessUnit.bytes
            }
            val current = latestParameterSets
            var sps = current.sps
            var pps = current.pps
            nals.forEach { nal ->
                when (nalType(nal)) {
                    7 -> sps = nal
                    8 -> pps = nal
                }
            }
            if (sps !== current.sps || pps !== current.pps) {
                latestParameterSets = H264ParameterSets(sps = sps, pps = pps)
                val cachedSps = sps
                val cachedPps = pps
                if (cachedSps != null && cachedPps != null) {
                    latestCodecConfig = buildAnnexBConfig(cachedSps, cachedPps)
                    parameterSetsLock.notifyAll()
                }
            }
        }
    }

    private fun hasCachedParameterSets(): Boolean {
        val sets = latestParameterSets
        return sets.sps != null && sets.pps != null
    }

    private fun waitForParameterSets(maxWaitMs: Long) {
        if (hasCachedParameterSets() || maxWaitMs <= 0L) return
        val deadlineMs = System.currentTimeMillis() + maxWaitMs
        synchronized(parameterSetsLock) {
            while (running.get() && !hasCachedParameterSets()) {
                val remaining = deadlineMs - System.currentTimeMillis()
                if (remaining <= 0L) break
                try {
                    parameterSetsLock.wait(minOf(remaining, DESCRIBE_SPROP_POLL_MS))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }

    private fun cachedSpropFmtp(): String? {
        val parameterSets = latestParameterSets
        val sps = parameterSets.sps ?: return null
        val pps = parameterSets.pps ?: return null
        val spsValue = RtspTransport.encodeBase64NoWrap(sps)
        val ppsValue = RtspTransport.encodeBase64NoWrap(pps)
        val profile = if (sps.size >= 4) {
            "%02X%02X%02X".format(
                Locale.US,
                sps[1].toInt() and 0xFF,
                sps[2].toInt() and 0xFF,
                sps[3].toInt() and 0xFF
            )
        } else {
            null
        }
        return buildString {
            append("packetization-mode=1")
            profile?.let { append(";profile-level-id=").append(it) }
            append(";sprop-parameter-sets=").append(spsValue).append(",").append(ppsValue)
        }
    }

    private fun nalType(nal: ByteArray): Int {
        return if (nal.isNotEmpty()) nal[0].toInt() and 0x1F else -1
    }

    private fun buildAnnexBConfig(sps: ByteArray, pps: ByteArray): ByteArray {
        return byteArrayOf(0, 0, 0, 1) + sps + byteArrayOf(0, 0, 0, 1) + pps
    }

    /*
     * RTSP request handling.
     */

    private fun handleClient(socket: Socket) {
        val client = RtspClient(
            socket = socket,
            output = BufferedOutputStream(socket.getOutputStream(), STREAM_WRITE_BUFFER_BYTES),
            sessionId = UUID.randomUUID().toString().replace("-", ""),
            audioSampleRate = activeAudioSampleRate
        )
        try {
            socket.soTimeout = 30_000
            val reader = RtspStreamReader(BufferedInputStream(socket.getInputStream(), STREAM_READ_BUFFER_BYTES))
            while (running.get() && !socket.isClosed) {
                val requestLine = reader.readRequestLine() ?: break
                val headers = linkedMapOf<String, String>()
                while (true) {
                    val line = reader.readHeaderLine() ?: break
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).trim().lowercase(Locale.US)] =
                            line.substring(separator + 1).trim()
                    }
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLength in 1..MAX_REQUEST_BODY_BYTES) {
                    if (!reader.skipBytesExact(contentLength)) break
                }
                handleRequest(client, requestLine, headers)
                if (!running.get() || socket.isClosed) break
            }
        } catch (_: Exception) {
            // RTSP clients commonly disconnect without a TEARDOWN.
        } finally {
            removeClient(client)
        }
    }

    private fun handleRequest(
        client: RtspClient,
        requestLine: String,
        headers: Map<String, String>
    ) {
        val parts = requestLine.split(" ")
        val method = parts.getOrNull(0)?.uppercase(Locale.US).orEmpty()
        val target = parts.getOrNull(1).orEmpty()
        val cSeq = headers["cseq"] ?: "1"
        when (method) {
            "OPTIONS" -> writeRtspResponse(
                client,
                cSeq,
                extraHeaders = listOf("Public: OPTIONS, DESCRIBE, SETUP, PLAY, GET_PARAMETER, TEARDOWN")
            )
            "DESCRIBE" -> {
                if (!hasCachedParameterSets() && streamRequestHandler()) {
                    waitForParameterSets(DESCRIBE_SPROP_WAIT_MS)
                }
                val body = buildSdp(target)
                writeRtspResponse(
                    client,
                    cSeq,
                    extraHeaders = listOf(
                        "Content-Base: ${target.substringBeforeLast('/')}/",
                        "Content-Type: application/sdp",
                        "Content-Length: ${body.toByteArray(StandardCharsets.UTF_8).size}"
                    ),
                    body = body
                )
            }
            "SETUP" -> handleSetup(client, target, cSeq, headers["transport"].orEmpty())
            "PLAY" -> {
                if (!streamRequestHandler()) {
                    writeRtspResponse(client, cSeq, status = "503 Service Unavailable")
                    return
                }
                client.socket.soTimeout = 0
                if (!client.playing) {
                    client.mediaQueue.resetForPlay(awaitKeyFrame = client.videoSetup)
                }
                val anchor = ensureClockAnchor()
                val nowBootUs = bootTimeUsProvider()
                val rtpInfo = buildRtpInfoHeader(client, target, anchor, nowBootUs)
                val responseHeaders = buildList {
                    add("Session: ${client.sessionId}")
                    add("Range: npt=now-")
                    if (rtpInfo.isNotEmpty()) add("RTP-Info: $rtpInfo")
                }
                writeRtspResponse(
                    client,
                    cSeq,
                    extraHeaders = responseHeaders
                )
                client.playing = true
                clients.addIfAbsent(client)
                startClientMediaWriter(client)
                clientCountChanged()
                if (client.videoSetup) {
                    runCatching { keyframeRequestHandler?.invoke() }
                }
            }
            "GET_PARAMETER" -> writeRtspResponse(client, cSeq, extraHeaders = listOf("Session: ${client.sessionId}"))
            "TEARDOWN" -> {
                writeRtspResponse(client, cSeq, extraHeaders = listOf("Session: ${client.sessionId}"))
                removeClient(client)
            }
            else -> writeRtspResponse(client, cSeq, status = "405 Method Not Allowed")
        }
    }

    private fun buildRtpInfoHeader(
        client: RtspClient,
        target: String,
        anchor: RtspClockAnchor,
        nowBootUs: Long
    ): String {
        val base = target.substringBefore("?").trimEnd('/')
        val entries = mutableListOf<String>()
        if (client.videoSetup) {
            val url = client.videoTrackUrl ?: "$base/trackID=0"
            val seq = client.videoSequence and 0xFFFF
            val rtpTime = anchor.videoRtpTimestamp(nowBootUs).toLong() and 0xFFFF_FFFFL
            entries += "url=$url;seq=$seq;rtptime=$rtpTime"
        }
        if (client.audioSetup) {
            val url = client.audioTrackUrl ?: "$base/trackID=1"
            val seq = client.audioSequence and 0xFFFF
            val rtpTime = anchor.audioRtpTimestamp(nowBootUs, client.audioSampleRate).toLong() and 0xFFFF_FFFFL
            entries += "url=$url;seq=$seq;rtptime=$rtpTime"
        }
        return entries.joinToString(",")
    }

    private fun handleSetup(
        client: RtspClient,
        target: String,
        cSeq: String,
        transport: String
    ) {
        val isAudio = target.contains("trackID=1", ignoreCase = true)
        if (isAudio && !audioAvailableProvider()) {
            writeRtspResponse(client, cSeq, status = "404 Not Found")
            return
        }
        // FFmpeg often probes UDP first. A 461 lets it retry SETUP over TCP,
        // whereas accepting UDP and responding with TCP aborts playback.
        val offer = RtspTransport.tcpOffer(transport)
        if (offer == null) {
            writeRtspResponse(client, cSeq, status = "461 Unsupported Transport")
            return
        }
        val channels = parseInterleavedChannels(offer) ?: if (isAudio) 2 to 3 else 0 to 1
        if (isAudio) {
            client.audioRtpChannel = channels.first
            client.audioRtcpChannel = channels.second
            client.audioTrackUrl = target
            client.audioSampleRate = activeAudioSampleRate
            client.audioSetup = true
        } else {
            client.videoRtpChannel = channels.first
            client.videoRtcpChannel = channels.second
            client.videoTrackUrl = target
            client.videoSetup = true
        }
        writeRtspResponse(
            client,
            cSeq,
            extraHeaders = listOf(
                "Transport: RTP/AVP/TCP;unicast;interleaved=${channels.first}-${channels.second}",
                "Session: ${client.sessionId}"
            )
        )
    }

    private fun buildSdp(target: String): String {
        val base = target.substringBefore("?").trimEnd('/')
        val sampleRate = activeAudioSampleRate
        val audioConfigHex = RtspTransport.aacAudioSpecificConfigHex(sampleRate, AUDIO_CHANNELS)
        return buildString {
            append("v=0\r\n")
            append("o=- 0 0 IN IP4 0.0.0.0\r\n")
            append("s=MultiLens IP Cam\r\n")
            append("c=IN IP4 0.0.0.0\r\n")
            append("t=0 0\r\n")
            append("a=control:*\r\n")
            append("m=video 0 RTP/AVP/TCP $H264_PAYLOAD_TYPE\r\n")
            append("a=rtpmap:$H264_PAYLOAD_TYPE H264/90000\r\n")
            append("a=fmtp:$H264_PAYLOAD_TYPE ${cachedSpropFmtp() ?: "packetization-mode=1"}\r\n")
            append("a=control:$base/trackID=0\r\n")
            if (audioAvailableProvider()) {
                append("m=audio 0 RTP/AVP/TCP $AAC_PAYLOAD_TYPE\r\n")
                append("a=rtpmap:$AAC_PAYLOAD_TYPE mpeg4-generic/$sampleRate/$AUDIO_CHANNELS\r\n")
                append("a=fmtp:$AAC_PAYLOAD_TYPE streamtype=5;profile-level-id=1;mode=AAC-hbr;config=$audioConfigHex;SizeLength=13;IndexLength=3;IndexDeltaLength=3\r\n")
                append("a=control:$base/trackID=1\r\n")
            }
        }
    }

    private fun writeRtspResponse(
        client: RtspClient,
        cSeq: String,
        status: String = "200 OK",
        extraHeaders: List<String> = emptyList(),
        body: String = ""
    ) {
        val response = buildString {
            append("RTSP/1.0 $status\r\n")
            append("CSeq: $cSeq\r\n")
            extraHeaders.forEach { append(it).append("\r\n") }
            if (body.isEmpty()) append("Content-Length: 0\r\n")
            append("\r\n")
            append(body)
        }
        writeClientBytes(client, response.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeH264NalLocked(client: RtspClient, nal: ByteArray, timestamp: Int, marker: Boolean) {
        if (nal.isEmpty()) return
        if (nal.size <= MAX_RTP_PAYLOAD_SIZE) {
            writeInterleavedRtpLocked(
                client = client,
                channel = client.videoRtpChannel,
                payloadType = H264_PAYLOAD_TYPE,
                marker = marker,
                sequence = client.videoSequence++,
                timestamp = timestamp,
                ssrc = client.videoSsrc,
                payload = nal
            )
            client.videoPacketCount += 1
            client.videoOctetCount += nal.size
            return
        }

        val nalHeader = nal[0].toInt() and 0xFF
        val fuIndicator = ((nalHeader and 0xE0) or 28).toByte()
        val nalType = nalHeader and 0x1F
        var offset = 1
        while (offset < nal.size) {
            val remaining = nal.size - offset
            val chunkSize = minOf(MAX_RTP_PAYLOAD_SIZE - 2, remaining)
            val start = offset == 1
            val end = remaining == chunkSize
            val fuHeader = ((if (start) 0x80 else 0) or (if (end) 0x40 else 0) or nalType).toByte()
            val payload = ByteArray(chunkSize + 2)
            payload[0] = fuIndicator
            payload[1] = fuHeader
            nal.copyInto(payload, 2, offset, offset + chunkSize)
            writeInterleavedRtpLocked(
                client = client,
                channel = client.videoRtpChannel,
                payloadType = H264_PAYLOAD_TYPE,
                marker = marker && end,
                sequence = client.videoSequence++,
                timestamp = timestamp,
                ssrc = client.videoSsrc,
                payload = payload
            )
            client.videoPacketCount += 1
            client.videoOctetCount += payload.size
            offset += chunkSize
        }
    }

    private fun writeInterleavedRtpLocked(
        client: RtspClient,
        channel: Int,
        payloadType: Int,
        marker: Boolean,
        sequence: Int,
        timestamp: Int,
        ssrc: Int,
        payload: ByteArray
    ) {
        val packetSize = RTP_HEADER_SIZE + payload.size
        val packet = ByteArray(4 + packetSize)
        packet[0] = '$'.code.toByte()
        packet[1] = channel.toByte()
        packet[2] = ((packetSize shr 8) and 0xFF).toByte()
        packet[3] = (packetSize and 0xFF).toByte()
        packet[4] = 0x80.toByte()
        packet[5] = ((if (marker) 0x80 else 0) or payloadType).toByte()
        writeShort(packet, 6, sequence)
        RtspTransport.writeInt(packet, 8, timestamp)
        RtspTransport.writeInt(packet, 12, ssrc)
        payload.copyInto(packet, 16)
        client.output.write(packet)
    }

    private fun writeInterleavedFrameLocked(
        client: RtspClient,
        channel: Int,
        payload: ByteArray
    ) {
        val frame = ByteArray(4 + payload.size)
        frame[0] = '$'.code.toByte()
        frame[1] = channel.toByte()
        frame[2] = ((payload.size shr 8) and 0xFF).toByte()
        frame[3] = (payload.size and 0xFF).toByte()
        payload.copyInto(frame, 4)
        client.output.write(frame)
    }

    private fun writeClientBytes(client: RtspClient, bytes: ByteArray) {
        synchronized(client.writeLock) {
            client.output.write(bytes)
            client.output.flush()
        }
    }

    private fun removeClient(client: RtspClient) {
        client.closed.set(true)
        client.playing = false
        client.mediaQueue.clear()
        client.writerTask?.cancel(true)
        val removed = clients.remove(client)
        runCatching { client.socket.close() }
        if (removed) clientCountChanged()
    }

    private fun parseInterleavedChannels(transport: String): Pair<Int, Int>? {
        val value = transport
            .split(';')
            .firstOrNull { it.trim().startsWith("interleaved=", ignoreCase = true) }
            ?.substringAfter('=')
            ?: return null
        val first = value.substringBefore('-').toIntOrNull() ?: return null
        val second = value.substringAfter('-', "").toIntOrNull() ?: (first + 1)
        return first to second
    }

    private fun stripAdtsHeader(bytes: ByteArray): ByteArray {
        if (bytes.size <= ADTS_HEADER_SIZE) return bytes
        val hasAdts = bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xF0) == 0xF0
        if (!hasAdts) return bytes
        val protectionAbsent = (bytes[1].toInt() and 0x01) != 0
        val headerSize = if (protectionAbsent) ADTS_HEADER_SIZE else ADTS_HEADER_SIZE + 2
        return if (bytes.size > headerSize) bytes.copyOfRange(headerSize, bytes.size) else ByteArray(0)
    }

    private companion object {
        const val H264_PAYLOAD_TYPE = 96
        const val AAC_PAYLOAD_TYPE = 97
        const val AUDIO_CHANNELS = 1
        const val RTP_HEADER_SIZE = 12
        const val ADTS_HEADER_SIZE = 7
        const val MAX_RTP_PAYLOAD_SIZE = 1_200
        const val SOCKET_SEND_BUFFER_BYTES = 64 * 1024
        const val STREAM_WRITE_BUFFER_BYTES = 32 * 1024
        const val STREAM_READ_BUFFER_BYTES = 8 * 1024
        const val VIDEO_QUEUE_CAPACITY = IsolatedRtspMediaQueue.DEFAULT_VIDEO_CAPACITY
        const val AUDIO_QUEUE_CAPACITY = IsolatedRtspMediaQueue.DEFAULT_AUDIO_CAPACITY
        const val RTCP_SR_INTERVAL_US = 1_000_000L
        const val DESCRIBE_SPROP_WAIT_MS = 450L
        const val DESCRIBE_SPROP_POLL_MS = 15L
        const val MAX_REQUEST_BODY_BYTES = 64 * 1024
        const val TAG = "RtspServer"
        val ssrcCounter = AtomicInteger(0x13572468)
        val rtpBaseCounter = AtomicInteger(0x0100_0000)

        fun nextSsrc(): Int = ssrcCounter.addAndGet(0x01010101)

        fun writeShort(out: ByteArray, offset: Int, value: Int) {
            out[offset] = ((value shr 8) and 0xFF).toByte()
            out[offset + 1] = (value and 0xFF).toByte()
        }

        fun splitAnnexBNalUnits(bytes: ByteArray): List<ByteArray> {
            val starts = mutableListOf<Int>()
            var index = 0
            while (index < bytes.size - 3) {
                val startCodeSize = startCodeSize(bytes, index)
                if (startCodeSize > 0) {
                    starts += index
                    index += startCodeSize
                } else {
                    index += 1
                }
            }
            if (starts.isEmpty()) return listOf(bytes)
            return starts.mapIndexedNotNull { i, start ->
                val nalStart = start + startCodeSize(bytes, start)
                val nalEnd = starts.getOrNull(i + 1) ?: bytes.size
                if (nalStart < nalEnd) bytes.copyOfRange(nalStart, nalEnd) else null
            }
        }

        fun startCodeSize(bytes: ByteArray, offset: Int): Int {
            if (
                offset + 3 < bytes.size &&
                bytes[offset] == 0.toByte() &&
                bytes[offset + 1] == 0.toByte() &&
                bytes[offset + 2] == 0.toByte() &&
                bytes[offset + 3] == 1.toByte()
            ) {
                return 4
            }
            if (
                offset + 2 < bytes.size &&
                bytes[offset] == 0.toByte() &&
                bytes[offset + 1] == 0.toByte() &&
                bytes[offset + 2] == 1.toByte()
            ) {
                return 3
            }
            return 0
        }
    }
}
