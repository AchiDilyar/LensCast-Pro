package com.opencode.multilensipcam

import android.graphics.SurfaceTexture
import android.util.Size

data class StreamingStartRequest(
    val cameraScanInProgress: Boolean,
    val option: CameraLensOption?,
    val previewTexture: SurfaceTexture?,
    val capabilities: CameraCapabilities?,
    val selectedOutputSize: Size?,
    val useFullMjpegSize: Boolean,
    val streamQuality: Int,
    val selectedTargetFps: Int?,
    val runtimeControls: NativeRuntimeControlValues?,
    val focusMode: FocusMode,
    val mjpegPipeline: MjpegPipeline
)

class StreamingSessionController(
    private val repository: CameraLensRepository,
    private val server: MjpegHttpServer,
    private val streamer: CameraStreamer,
    private val startRequestProvider: () -> StreamingStartRequest,
    private val setPanelOpen: (Boolean) -> Unit,
    private val setKeepScreenOn: (Boolean) -> Unit,
    private val updatePreviewPresentation: (Size, Int) -> Unit,
    private val updatePreviewFillMode: () -> Unit,
    private val updateStreamingUiState: () -> Unit,
    private val updateUrl: () -> Unit,
    private val updateParameterSummary: () -> Unit,
    private val updateStatus: (String) -> Unit,
    private val audioEnabledProvider: () -> Boolean,
    private val audioPermissionGranted: () -> Boolean,
    private val startAudio: () -> Unit,
    private val stopAudio: () -> Unit,
    private val runOnUiThread: (() -> Unit) -> Unit
) {
    @Volatile
    var isStreaming: Boolean = false
        private set

    var isPreviewing = false
        private set

    @Volatile
    var h264EnabledForSession: Boolean = false
        private set

    fun start() = openCamera(live = true)

    fun preview() {
        if (!isStreaming && !isPreviewing) openCamera(live = false)
    }

    fun releasePreview() {
        if (!isPreviewing) return
        isPreviewing = false
        streamer.stop()
    }

    private fun openCamera(live: Boolean) {
        val request = startRequestProvider()
        if (request.cameraScanInProgress) {
            updateStatus("Camera scan in progress")
            return
        }
        val option = request.option ?: return
        val texture = request.previewTexture
        if (texture == null) {
            updateStatus("Preview surface not ready")
            return
        }
        val capabilities = request.capabilities ?: return
        val runtimeControls = request.runtimeControls ?: return

        val config = CameraStreamConfigs.build(
            repository = repository,
            option = option,
            capabilities = capabilities,
            selectedOutputSize = request.selectedOutputSize,
            useFullMjpegSize = request.useFullMjpegSize,
            streamQuality = request.streamQuality,
            selectedTargetFps = request.selectedTargetFps,
            runtimeControls = runtimeControls,
            focusMode = request.focusMode,
            h264Enabled = live && h264EnabledForSession,
            mjpegPipeline = request.mjpegPipeline
        )

        updatePreviewPresentation(config.outputSize, capabilities.sensorOrientation)
        if (live) server.start()
        isStreaming = live
        isPreviewing = !live
        try {
            streamer.start(config, texture)
        } catch (_: SecurityException) {
            stop("Camera permission required")
            return
        }
        if (!live) {
            updateStatus("Ready")
            return
        }
        if (audioEnabledProvider() && audioPermissionGranted()) {
            startAudio()
        }
        setPanelOpen(false)
        setKeepScreenOn(true)
        updatePreviewPresentation(config.outputSize, capabilities.sensorOrientation)
        updatePreviewFillMode()
        updateStreamingUiState()
        updateUrl()
        updateParameterSummary()
        updateStatus("Streaming")
    }

    fun restart(reason: String, restartAudio: Boolean = true) {
        if (isPreviewing) {
            openCamera(live = false)
            return
        }
        if (!isStreaming) return
        updateStatus(reason)
        if (restartAudio) {
            stopAudio()
        }
        start()
    }

    @Suppress("UNUSED_PARAMETER")
    fun stop(status: String, keepServerAlive: Boolean = false) {
        isStreaming = false
        isPreviewing = false
        h264EnabledForSession = false
        stopAudio()
        streamer.stop()
        server.closeActiveStreams()
        setPanelOpen(false)
        setKeepScreenOn(false)
        updatePreviewFillMode()
        updateStreamingUiState()
        updateUrl()
        updateParameterSummary()
        updateStatus(status)
    }

    fun handleH264StreamRequest(): Boolean {
        if (!isStreaming) return false
        if (h264EnabledForSession) {
            streamer.requestSyncFrame()
            return true
        }
        h264EnabledForSession = true
        runOnUiThread {
            if (isStreaming) {
                restart("H.264 stream requested", restartAudio = false)
            }
        }
        return true
    }

    fun requestH264SyncFrame() {
        if (isStreaming && h264EnabledForSession) {
            streamer.requestSyncFrame()
        }
    }

    fun stopH264AfterIdle(status: String) {
        if (!isStreaming || !h264EnabledForSession) return
        h264EnabledForSession = false
        runOnUiThread {
            if (isStreaming) {
                restart(status, restartAudio = false)
            }
        }
    }

    fun shutdown() {
        isStreaming = false
        isPreviewing = false
        h264EnabledForSession = false
        stopAudio()
        streamer.stop()
        server.stop()
        setKeepScreenOn(false)
    }
}
