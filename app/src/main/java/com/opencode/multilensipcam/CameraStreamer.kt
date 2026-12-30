package com.opencode.multilensipcam

import android.graphics.ImageFormat
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Range
import android.view.Surface
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

class CameraStreamer(
    private val cameraManager: CameraManager,
    private val onFrame: (MjpegFrame) -> Unit,
    private val onH264AccessUnit: (H264AccessUnit) -> Unit,
    private val onStatus: (String) -> Unit,
    private val videoOverlayStatusProvider: () -> VideoOverlayStatus = { VideoOverlayStatus(false, 25, null, false) },
    private val mjpegOutputRotationProvider: () -> Int = { 0 },
    private val mjpegConsumerActive: () -> Boolean = { true }
) {
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var imageReaderThread: HandlerThread? = null
    private var imageReaderHandler: Handler? = null
    private var sessionExecutor: ExecutorService? = null
    private var encodeExecutor: ExecutorService? = null
    private var nv21CaptureBuffer: ByteArray = ByteArray(0)
    private var nv21RotateBuffer: ByteArray = ByteArray(0)
    private var uRowScratch: ByteArray = ByteArray(0)
    private var vRowScratch: ByteArray = ByteArray(0)
    private val jpegOutputBuffer = ByteArrayOutputStream(192 * 1024)
    private var currentRequestBuilder: CaptureRequest.Builder? = null
    private var currentConfig: CameraStreamConfig? = null
    private var currentCharacteristics: CameraCharacteristics? = null
    private val encodeInFlight = AtomicBoolean(false)
    private var nextFrameDeadlineMs = 0L
    private val videoEncoderLock = Any()
    private var videoEncoder: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var encoderDrainExecutor: ExecutorService? = null
    private val encoderRunning = AtomicBoolean(false)
    private var sourceFramesSeen = 0L
    private var sourceFramesEncoded = 0L
    private var sourceFramesDroppedByFpsGate = 0L
    private var sourceFramesDroppedByEncoderBusy = 0L
    private var activeMjpegPipeline: MjpegPipeline = MjpegPipeline.YUV_JPEG
    @Volatile
    private var streamDebugState: CameraStreamDebugState = CameraStreamDebugState.stopped()
    private var currentSessionMode: String = "stopped"
    private var currentSessionModeReason: String? = null
    private var currentRequestTemplate: String? = null
    private var currentTargetSurfaces: List<String> = emptyList()
    private var highSpeedSessionActive: Boolean = false
    private var activePreviewSurface: Surface? = null
    private var activeReaderSurface: Surface? = null
    private var activeEncoderSurface: Surface? = null
    private val streamGeneration = AtomicLong(0L)
    private val overlayTimeFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.US)
    private val overlayRenderer = ModernVideoOverlayRenderer()
    private var activeAfRegions: Array<MeteringRectangle>? = null
    private var activeAeRegions: Array<MeteringRectangle>? = null
    private var tapToFocusActive: Boolean = false
    @Volatile
    private var aeLocked: Boolean = false
    private val focusResetRunnable = Runnable { resetTapToFocusToContinuous() }

    fun start(config: CameraStreamConfig, textureView: SurfaceTexture) {
        stop()
        val generation = streamGeneration.incrementAndGet()
        startThread()
        resetFrameMetrics()
        currentConfig = config
        currentCharacteristics = cameraManager.getCameraCharacteristics(config.option.logicalCameraId)
        activeMjpegPipeline = resolveMjpegPipeline(config, currentCharacteristics)
        updateStreamDebugState(
            sessionMode = "opening",
            sessionModeReason = config.highSpeedVideoFallbackReason,
            requestTemplate = null,
            targetSurfaces = emptyList(),
            highSpeedActive = false
        )
        encodeExecutor = Executors.newSingleThreadExecutor()
        if (config.h264Enabled) {
            try {
                startVideoEncoder(config)
            } catch (error: Exception) {
                stopVideoEncoder()
                currentConfig = config.copy(h264Enabled = false, highSpeedVideoEnabled = false)
                onStatus("H.264 unavailable: ${error.message}. Continuing with MJPEG")
            }
        } else {
            onStatus("Opening MJPEG-only stream")
        }

        val previewWidth = config.previewSize.width
        val previewHeight = config.previewSize.height
        textureView.setDefaultBufferSize(previewWidth, previewHeight)
        val previewSurface = Surface(textureView)

        val imageFormat = when (activeMjpegPipeline) {
            MjpegPipeline.YUV_JPEG -> ImageFormat.YUV_420_888
            MjpegPipeline.CAMERA_JPEG -> ImageFormat.JPEG
        }
        imageReader = ImageReader.newInstance(
            config.mjpegSize.width,
            config.mjpegSize.height,
            imageFormat,
            3
        ).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                sourceFramesSeen += 1
                val activeConfig = currentConfig
                if (activeConfig == null) {
                    image.close()
                    return@setOnImageAvailableListener
                }
                if (!mjpegConsumerActive()) {
                    image.close()
                    return@setOnImageAvailableListener
                }
                val frameIntervalMs = max(1, 1000 / max(1, activeConfig.targetFps))
                val nowMs = SystemClock.elapsedRealtime()
                val aeUpper = activeConfig.targetFpsRange?.upper
                val shouldSoftwareGate = aeUpper != null && aeUpper > activeConfig.targetFps
                if (shouldSoftwareGate && nowMs < nextFrameDeadlineMs - 2L) {
                    sourceFramesDroppedByFpsGate += 1
                    image.close()
                    return@setOnImageAvailableListener
                }
                if (!encodeInFlight.compareAndSet(false, true)) {
                    sourceFramesDroppedByEncoderBusy += 1
                    image.close()
                    return@setOnImageAvailableListener
                }
                nextFrameDeadlineMs = nowMs + frameIntervalMs
                val pipeline = activeMjpegPipeline
                val copiedFrame = try {
                    copyCapturedFrame(image, pipeline)
                } catch (_: Exception) {
                    encodeInFlight.set(false)
                    image.close()
                    return@setOnImageAvailableListener
                }
                image.close()

                val executor = encodeExecutor
                if (executor == null) {
                    encodeInFlight.set(false)
                    return@setOnImageAvailableListener
                }
                executor.execute {
                    try {
                        val encodeStartedAtMs = SystemClock.elapsedRealtime()
                        val outputRotationDegrees = normalizeOutputRotationDegrees(mjpegOutputRotationProvider())
                        val overlayStatus = videoOverlayStatusProvider()
                        val jpeg = when (copiedFrame) {
                            is CopiedFrame.Yuv -> yuv420ToJpegFromNv21(
                                nv21 = copiedFrame.nv21,
                                width = copiedFrame.width,
                                height = copiedFrame.height,
                                yuvToNv21DurationMs = copiedFrame.yuvToNv21DurationMs,
                                jpegQuality = activeConfig.jpegQuality,
                                outputRotationDegrees = outputRotationDegrees,
                                overlayStatus = overlayStatus
                            )

                            is CopiedFrame.CameraJpeg -> cameraJpegBytesToResult(copiedFrame.bytes)
                        }
                        val rotationRemainingAfterEncode = normalizeOutputRotationDegrees(
                            outputRotationDegrees - jpeg.rotationAppliedBeforeEncodeDegrees
                        )
                        val overlayPendingStatus = if (jpeg.overlayAppliedBeforeEncode) {
                            overlayStatus.copy(enabled = false)
                        } else {
                            overlayStatus
                        }
                        val transformResult = if (rotationRemainingAfterEncode == 0 && !overlayPendingStatus.enabled) {
                            OutputTransformResult(jpeg.bytes, 0L, 0L)
                        } else {
                            applyOutputTransformIfNeeded(
                                sourceJpeg = jpeg.bytes,
                                rotationDegrees = rotationRemainingAfterEncode,
                                jpegQuality = activeConfig.jpegQuality,
                                overlayStatus = overlayPendingStatus
                            )
                        }
                        val frameWidth = if (outputRotationDegrees == 90 || outputRotationDegrees == 270) {
                            copiedFrame.height
                        } else {
                            copiedFrame.width
                        }
                        val frameHeight = if (outputRotationDegrees == 90 || outputRotationDegrees == 270) {
                            copiedFrame.width
                        } else {
                            copiedFrame.height
                        }
                        val generatedAtMs = SystemClock.elapsedRealtime()
                        sourceFramesEncoded += 1
                        val frame = MjpegFrame(
                            bytes = transformResult.bytes,
                            pipeline = pipeline,
                            width = frameWidth,
                            height = frameHeight,
                            outputRotationDegrees = outputRotationDegrees,
                            jpegQuality = activeConfig.jpegQuality.coerceIn(30, 98),
                            targetFps = activeConfig.targetFps,
                            capturedAtElapsedMs = nowMs,
                            generatedAtElapsedMs = generatedAtMs,
                            encodeDurationMs = generatedAtMs - encodeStartedAtMs,
                            yuvToNv21DurationMs = jpeg.yuvToNv21DurationMs,
                            jpegCompressDurationMs = jpeg.jpegCompressDurationMs,
                            outputTransformDurationMs = transformResult.transformDurationMs,
                            overlayRenderDurationMs = jpeg.overlayRenderDurationMs + transformResult.overlayRenderDurationMs,
                            sourceFramesSeen = sourceFramesSeen,
                            sourceFramesEncoded = sourceFramesEncoded,
                            sourceFramesDropped = sourceFramesDroppedByFpsGate + sourceFramesDroppedByEncoderBusy,
                            sourceFramesDroppedByFpsGate = sourceFramesDroppedByFpsGate,
                            sourceFramesDroppedByEncoderBusy = sourceFramesDroppedByEncoderBusy
                        )
                        onFrame(frame)
                    } catch (_: Exception) {
                        // Keep streaming alive if encode or consumer fails.
                    } finally {
                        encodeInFlight.set(false)
                    }
                }
            }, imageReaderHandler)
        }

        onStatus("Opening ${config.option.label} at ${config.outputSize.width}x${config.outputSize.height} (preview ${previewWidth}x${previewHeight}, ${activeMjpegPipeline.label})")
        try {
            cameraManager.openCamera(
                config.option.logicalCameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!isCurrentStreamGeneration(generation)) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        createSession(camera, config.option, previewSurface, generation)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        onStatus("Camera disconnected")
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        onStatus("Camera error: $error")
                        camera.close()
                    }
                },
                backgroundHandler
            )
        } catch (denied: SecurityException) {
            previewSurface.release()
            stop()
            throw denied
        }
    }

    fun stop() {
        streamGeneration.incrementAndGet()
        backgroundHandler?.removeCallbacks(focusResetRunnable)
        activeAfRegions = null
        activeAeRegions = null
        tapToFocusActive = false
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        runCatching { cameraDevice?.close() }
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        runCatching { sessionExecutor?.shutdownNow() }
        runCatching { encodeExecutor?.shutdownNow() }
        stopVideoEncoder()
        captureSession = null
        cameraDevice = null
        imageReader = null
        sessionExecutor = null
        encodeExecutor = null
        currentRequestBuilder = null
        currentConfig = null
        currentCharacteristics = null
        encodeInFlight.set(false)
        streamDebugState = CameraStreamDebugState.stopped()
        currentSessionMode = "stopped"
        currentSessionModeReason = null
        currentRequestTemplate = null
        currentTargetSurfaces = emptyList()
        highSpeedSessionActive = false
        activePreviewSurface = null
        activeReaderSurface = null
        activeEncoderSurface = null
        stopThread()
    }

    fun debugState(): CameraStreamDebugState = streamDebugState

    private fun resetFrameMetrics() {
        nextFrameDeadlineMs = 0L
        sourceFramesSeen = 0L
        sourceFramesEncoded = 0L
        sourceFramesDroppedByFpsGate = 0L
        sourceFramesDroppedByEncoderBusy = 0L
    }

    private fun resolveMjpegPipeline(
        config: CameraStreamConfig,
        characteristics: CameraCharacteristics?
    ): MjpegPipeline {
        val jpegSizes = characteristics
            ?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.toList()
            .orEmpty()
        val cameraJpegSupported = jpegSizes.any { size ->
            size.width == config.mjpegSize.width && size.height == config.mjpegSize.height
        }
        if (config.mjpegPipeline == MjpegPipeline.CAMERA_JPEG) {
            return if (cameraJpegSupported) {
                MjpegPipeline.CAMERA_JPEG
            } else {
                onStatus("Camera JPEG output unsupported at ${config.mjpegSize.width}x${config.mjpegSize.height}; using YUV")
                MjpegPipeline.YUV_JPEG
            }
        }

        return MjpegPipeline.YUV_JPEG
    }

    fun updateRuntimeControls(
        streamQuality: Int,
        zoomRatio: Float?,
        focusMode: FocusMode,
        focusDistance: Float?,
        exposureCompensation: Int,
        torchEnabled: Boolean,
        exposureLocked: Boolean = aeLocked
    ) {
        val previousQuality = currentConfig?.streamQuality
        val wasAeLocked = aeLocked
        aeLocked = exposureLocked
        val qualityTier = StreamQualityTier.fromPercent(streamQuality)
        currentConfig = currentConfig?.copy(
            jpegQuality = qualityTier.jpegQuality,
            streamQuality = qualityTier.percent,
            zoomRatio = zoomRatio,
            focusMode = focusMode,
            focusDistance = focusDistance,
            exposureCompensation = exposureCompensation,
            torchEnabled = torchEnabled
        )
        if (previousQuality != qualityTier.percent) currentConfig?.let(::updateVideoEncoderBitrate)
        backgroundHandler?.post {
            if (focusMode == FocusMode.MANUAL) {
                backgroundHandler?.removeCallbacks(focusResetRunnable)
                tapToFocusActive = false
                activeAfRegions = null
            }
            if (wasAeLocked && !exposureLocked && !tapToFocusActive) {
                activeAeRegions = null
            }
            rebuildRepeatingRequest()
        }
    }

    fun setExposureLocked(locked: Boolean) {
        aeLocked = locked
        backgroundHandler?.post {
            if (!locked && !tapToFocusActive) {
                activeAeRegions = null
            }
            rebuildRepeatingRequest()
        }
    }

    fun triggerTapToFocus(
        normalizedX: Float,
        normalizedY: Float,
        sensorOrientation: Int,
        isFrontFacing: Boolean,
        displayRotation: Int
    ) {
        val handler = backgroundHandler ?: return
        handler.post {
            performTapToFocus(
                normalizedX = normalizedX,
                normalizedY = normalizedY,
                sensorOrientation = sensorOrientation,
                isFrontFacing = isFrontFacing,
                displayRotation = displayRotation
            )
        }
    }

    fun onMjpegDemandStateChanged() {
        backgroundHandler?.post { rebuildRepeatingRequest() }
    }

    fun requestSyncFrame() {
        synchronized(videoEncoderLock) {
            if (!encoderRunning.get()) return
            val codec = videoEncoder ?: return
            runCatching {
                codec.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                })
            }
        }
    }

    private fun createSession(
        camera: CameraDevice,
        option: CameraLensOption,
        previewSurface: Surface,
        generation: Long
    ) {
        if (!isCurrentCameraStream(generation, camera)) {
            return
        }
        val readerSurface = imageReader?.surface ?: return
        val encoderSurface = encoderInputSurface
        val config = currentConfig ?: return
        activePreviewSurface = previewSurface
        activeReaderSurface = readerSurface
        activeEncoderSurface = encoderSurface
        val highSpeedFallback = highSpeedFallbackReason(config, option, encoderSurface)
        if (highSpeedFallback == null && encoderSurface != null) {
            createHighSpeedSession(camera, previewSurface, readerSurface, encoderSurface, generation)
            return
        } else if (config.highSpeedVideoEnabled) {
            updateStreamDebugState(
                sessionMode = "regular",
                sessionModeReason = highSpeedFallback,
                requestTemplate = null,
                targetSurfaces = emptyList(),
                highSpeedActive = false
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && option.physicalCameraId != null) {
            runCatching {
                createPhysicalSession(camera, option.physicalCameraId, previewSurface, readerSurface, encoderSurface, generation)
            }.onFailure {
                onStatus("Physical session fallback")
                if (isCurrentCameraStream(generation, camera)) {
                    createLogicalSession(camera, previewSurface, readerSurface, encoderSurface, generation)
                }
            }
            return
        }

        createLogicalSession(camera, previewSurface, readerSurface, encoderSurface, generation)
    }

    private fun highSpeedFallbackReason(
        config: CameraStreamConfig,
        option: CameraLensOption,
        encoderSurface: Surface?
    ): String? {
        if (!config.highSpeedVideoEnabled) {
            return config.highSpeedVideoFallbackReason ?: "high-speed-not-requested"
        }
        return when {
            option.physicalCameraId != null -> "physical-camera-session-uses-regular-mode"
            encoderSurface == null -> "encoder-surface-unavailable"
            else -> null
        }
    }

    private fun createHighSpeedSession(
        camera: CameraDevice,
        previewSurface: Surface,
        readerSurface: Surface,
        encoderSurface: Surface,
        generation: Long
    ) {
        if (!isCurrentCameraStream(generation, camera)) {
            return
        }
        updateStreamDebugState(
            sessionMode = "constrained-high-speed-configuring",
            sessionModeReason = currentConfig?.let(::highSpeedSessionModeReason),
            requestTemplate = null,
            targetSurfaces = listOf("preview", "h264Encoder"),
            highSpeedActive = false
        )
        runCatching {
            camera.createConstrainedHighSpeedCaptureSession(
                listOf(previewSurface, encoderSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!isCurrentCameraStream(generation, camera)) {
                            runCatching { session.close() }
                            return
                        }
                        val highSpeedSession = session as? CameraConstrainedHighSpeedCaptureSession
                        if (highSpeedSession == null) {
                            onStatus("High-speed session unavailable; using regular session")
                            runCatching { session.close() }
                            highSpeedSessionActive = false
                            updateStreamDebugState(
                                sessionMode = "regular",
                                sessionModeReason = "configured-session-not-high-speed",
                                requestTemplate = null,
                                targetSurfaces = emptyList(),
                                highSpeedActive = false
                            )
                            createLogicalSession(camera, previewSurface, readerSurface, encoderSurface, generation)
                            return
                        }
                        captureSession = session
                        startHighSpeedRepeating(camera, previewSurface, encoderSurface, highSpeedSession, generation)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (!isCurrentCameraStream(generation, camera)) {
                            runCatching { session.close() }
                            return
                        }
                        onStatus("High-speed session failed; using regular session")
                        runCatching { session.close() }
                        highSpeedSessionActive = false
                        updateStreamDebugState(
                            sessionMode = "regular",
                            sessionModeReason = "high-speed-configure-failed",
                            requestTemplate = null,
                            targetSurfaces = emptyList(),
                            highSpeedActive = false
                        )
                        createLogicalSession(camera, previewSurface, readerSurface, encoderSurface, generation)
                    }
                },
                backgroundHandler
            )
        }.onFailure {
            if (!isCurrentCameraStream(generation, camera)) {
                return@onFailure
            }
            onStatus("High-speed session rejected; using regular session")
            highSpeedSessionActive = false
            updateStreamDebugState(
                sessionMode = "regular",
                sessionModeReason = "high-speed-create-rejected",
                requestTemplate = null,
                targetSurfaces = emptyList(),
                highSpeedActive = false
            )
            createLogicalSession(camera, previewSurface, readerSurface, encoderSurface, generation)
        }
    }

    private fun createLogicalSession(
        camera: CameraDevice,
        previewSurface: Surface,
        readerSurface: Surface,
        encoderSurface: Surface?,
        generation: Long
    ) {
        if (!isCurrentCameraStream(generation, camera)) {
            return
        }
        camera.createCaptureSession(
            listOfNotNull(previewSurface, readerSurface, encoderSurface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!isCurrentCameraStream(generation, camera)) {
                        runCatching { session.close() }
                        return
                    }
                    captureSession = session
                    highSpeedSessionActive = false
                    startRepeating(camera, previewSurface, readerSurface, encoderSurface, generation)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (!isCurrentCameraStream(generation, camera)) {
                        runCatching { session.close() }
                        return
                    }
                    onStatus("Failed to configure session")
                }
            },
            backgroundHandler
        )
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createPhysicalSession(
        camera: CameraDevice,
        physicalCameraId: String,
        previewSurface: Surface,
        readerSurface: Surface,
        encoderSurface: Surface?,
        generation: Long
    ) {
        if (!isCurrentCameraStream(generation, camera)) {
            return
        }
        val previewOutput = OutputConfiguration(previewSurface).apply {
            setPhysicalCameraId(physicalCameraId)
        }
        val readerOutput = OutputConfiguration(readerSurface).apply {
            setPhysicalCameraId(physicalCameraId)
        }
        val outputs = mutableListOf(previewOutput, readerOutput)
        if (encoderSurface != null) {
            outputs += OutputConfiguration(encoderSurface).apply {
                setPhysicalCameraId(physicalCameraId)
            }
        }

        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (!isCurrentCameraStream(generation, camera)) {
                    runCatching { session.close() }
                    return
                }
                captureSession = session
                highSpeedSessionActive = false
                startRepeating(camera, previewSurface, readerSurface, encoderSurface, generation)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (!isCurrentCameraStream(generation, camera)) {
                    runCatching { session.close() }
                    return
                }
                onStatus("Failed to configure physical session")
            }
        }

        val executor = Executors.newSingleThreadExecutor()
        sessionExecutor = executor
        val sessionConfiguration = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            executor,
            stateCallback
        )

        camera.createCaptureSession(sessionConfiguration)
    }

    private fun startRepeating(
        camera: CameraDevice,
        previewSurface: Surface,
        readerSurface: Surface,
        encoderSurface: Surface?,
        generation: Long
    ) {
        currentSessionMode = if (encoderSurface != null) "regular-video" else "regular-mjpeg"
        currentSessionModeReason = currentConfig?.highSpeedVideoFallbackReason ?: streamDebugState.sessionModeReason
        currentRequestTemplate = "TEMPLATE_PREVIEW"
        highSpeedSessionActive = false

        rebuildRepeatingRequest(camera, generation)
        onStatus("Streaming")
    }

    private fun startHighSpeedRepeating(
        camera: CameraDevice,
        previewSurface: Surface,
        encoderSurface: Surface,
        session: CameraConstrainedHighSpeedCaptureSession,
        generation: Long
    ) {
        if (!isCurrentCameraStream(generation, camera) || captureSession !== session) {
            runCatching { session.close() }
            return
        }
        currentRequestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(previewSurface)
            addTarget(encoderSurface)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        }
        currentSessionMode = "constrained-high-speed"
        currentSessionModeReason = currentConfig?.let(::highSpeedSessionModeReason)
        currentRequestTemplate = "TEMPLATE_RECORD"
        currentTargetSurfaces = listOf("preview", "h264Encoder")
        highSpeedSessionActive = true

        if (rebuildRepeatingRequest(camera, generation)) {
            onStatus("Streaming H.264 high-speed")
        }
    }

    private fun rebuildRepeatingRequest(
        capturedCamera: CameraDevice? = cameraDevice,
        capturedGeneration: Long = streamGeneration.get()
    ): Boolean {
        val session = captureSession ?: return false
        val config = currentConfig ?: return false
        if (!highSpeedSessionActive) {
            val previewSurface = activePreviewSurface ?: return false
            val readerSurface = activeReaderSurface
            val encoderSurface = activeEncoderSurface
            val includeReaderSurface = readerSurface != null && mjpegConsumerActive()
            currentRequestBuilder = createRegularRequestBuilder(
                camera = cameraDeviceForRequest(capturedCamera),
                previewSurface = previewSurface,
                readerSurface = if (includeReaderSurface) readerSurface else null,
                encoderSurface = encoderSurface
            ) ?: return false
            currentRequestTemplate = "TEMPLATE_PREVIEW"
            currentTargetSurfaces = listOfNotNull(
                "preview",
                if (includeReaderSurface) "mjpegImageReader" else null,
                encoderSurface?.let { "h264Encoder" }
            )
        }
        val activeBuilder = currentRequestBuilder ?: return false
        applyControls(activeBuilder, config, currentCharacteristics)

        val highSpeedSession = if (highSpeedSessionActive) {
            session as? CameraConstrainedHighSpeedCaptureSession
        } else {
            null
        }

        if (highSpeedSession != null) {
            val highSpeedRequests = try {
                highSpeedSession.createHighSpeedRequestList(activeBuilder.build())
            } catch (exception: Exception) {
                handleHighSpeedRepeatingFailure(
                    "high-speed-request-list-failed",
                    exception,
                    session,
                    capturedCamera,
                    capturedGeneration
                )
                return false
            }
            return runCatching {
                highSpeedSession.setRepeatingBurst(highSpeedRequests, null, backgroundHandler)
                updateStreamDebugState(
                    sessionMode = currentSessionMode,
                    sessionModeReason = currentSessionModeReason,
                    requestTemplate = currentRequestTemplate,
                    targetSurfaces = currentTargetSurfaces,
                    highSpeedActive = true
                )
            }.onFailure {
                handleHighSpeedRepeatingFailure(
                    "high-speed-repeating-burst-failed",
                    it,
                    session,
                    capturedCamera,
                    capturedGeneration
                )
            }.isSuccess
        }

        return runCatching {
            session.setRepeatingRequest(activeBuilder.build(), null, backgroundHandler)
            updateStreamDebugState(
                sessionMode = currentSessionMode,
                sessionModeReason = currentSessionModeReason,
                requestTemplate = currentRequestTemplate,
                targetSurfaces = currentTargetSurfaces,
                highSpeedActive = false
            )
        }.onFailure {
            onStatus("Failed to update request: ${it.javaClass.simpleName}")
        }.isSuccess
    }

    private fun createRegularRequestBuilder(
        camera: CameraDevice?,
        previewSurface: Surface,
        readerSurface: Surface?,
        encoderSurface: Surface?
    ): CaptureRequest.Builder? {
        return camera?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)?.apply {
            addTarget(previewSurface)
            if (readerSurface != null) {
                addTarget(readerSurface)
            }
            if (encoderSurface != null) {
                addTarget(encoderSurface)
            }
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        }
    }

    private fun performTapToFocus(
        normalizedX: Float,
        normalizedY: Float,
        sensorOrientation: Int,
        isFrontFacing: Boolean,
        displayRotation: Int
    ) {
        val session = captureSession ?: return
        val config = currentConfig ?: return
        val characteristics = currentCharacteristics ?: return
        val camera = cameraDevice ?: return
        val activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        if (activeArray.width() <= 0 || activeArray.height() <= 0) return

        val maxAfRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAfRegions <= 0 && maxAeRegions <= 0) return

        val zoom = (config.zoomRatio ?: 1f).coerceAtLeast(1f)
        val visibleRect = if (zoom > 1f) {
            val cropW = (activeArray.width() / zoom).toInt().coerceAtLeast(1)
            val cropH = (activeArray.height() / zoom).toInt().coerceAtLeast(1)
            val left = activeArray.left + (activeArray.width() - cropW) / 2
            val top = activeArray.top + (activeArray.height() - cropH) / 2
            Rect(left, top, left + cropW, top + cropH)
        } else {
            Rect(activeArray)
        }

        val displayDegrees = when (displayRotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> ((displayRotation % 360) + 360) % 360
        }
        val clampedX = normalizedX.coerceIn(0f, 1f)
        val clampedY = normalizedY.coerceIn(0f, 1f)
        val unmirroredX = if (isFrontFacing) 1f - clampedX else clampedX
        val unmirroredY = clampedY
        val relativeRotation = if (isFrontFacing) {
            (sensorOrientation + displayDegrees) % 360
        } else {
            (sensorOrientation - displayDegrees + 360) % 360
        }
        val (sensorNormX, sensorNormY) = when (relativeRotation) {
            90 -> unmirroredY to (1f - unmirroredX)
            180 -> (1f - unmirroredX) to (1f - unmirroredY)
            270 -> (1f - unmirroredY) to unmirroredX
            else -> unmirroredX to unmirroredY
        }

        val centerX = visibleRect.left + (sensorNormX * visibleRect.width()).toInt()
        val centerY = visibleRect.top + (sensorNormY * visibleRect.height()).toInt()
        val halfW = (visibleRect.width() * 0.06f).toInt().coerceAtLeast(1)
        val halfH = (visibleRect.height() * 0.06f).toInt().coerceAtLeast(1)
        val left = (centerX - halfW).coerceIn(visibleRect.left, (visibleRect.right - 1).coerceAtLeast(visibleRect.left))
        val top = (centerY - halfH).coerceIn(visibleRect.top, (visibleRect.bottom - 1).coerceAtLeast(visibleRect.top))
        val right = (centerX + halfW).coerceIn((left + 1).coerceAtMost(visibleRect.right), visibleRect.right)
        val bottom = (centerY + halfH).coerceIn((top + 1).coerceAtMost(visibleRect.bottom), visibleRect.bottom)
        val meteringRect = MeteringRectangle(
            Rect(left, top, right, bottom),
            MeteringRectangle.METERING_WEIGHT_MAX
        )

        backgroundHandler?.removeCallbacks(focusResetRunnable)
        val availableAfModes = characteristics
            .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?.toList()
            .orEmpty()
        val canAfAuto = config.focusMode == FocusMode.AUTO &&
            maxAfRegions > 0 &&
            CaptureRequest.CONTROL_AF_MODE_AUTO in availableAfModes

        activeAfRegions = if (maxAfRegions > 0 && config.focusMode == FocusMode.AUTO) {
            arrayOf(meteringRect)
        } else {
            null
        }
        activeAeRegions = if (maxAeRegions > 0) {
            arrayOf(meteringRect)
        } else {
            null
        }
        tapToFocusActive = canAfAuto

        if (canAfAuto) {
            if (highSpeedSessionActive) {
                val highSpeedSession = session as? CameraConstrainedHighSpeedCaptureSession
                val hsBuilder = currentRequestBuilder
                if (highSpeedSession != null && hsBuilder != null) {
                    applyControls(hsBuilder, config, characteristics)
                    hsBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    activeAfRegions?.let { hsBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, it) }
                    activeAeRegions?.let { hsBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, it) }
                    hsBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                    runCatching {
                        val burst = highSpeedSession.createHighSpeedRequestList(hsBuilder.build())
                        highSpeedSession.captureBurst(burst, null, backgroundHandler)
                    }
                }
            } else {
                val previewSurface = activePreviewSurface
                if (previewSurface != null) {
                    val includeReader = activeReaderSurface != null && mjpegConsumerActive()
                    val triggerBuilder = createRegularRequestBuilder(
                        camera = camera,
                        previewSurface = previewSurface,
                        readerSurface = if (includeReader) activeReaderSurface else null,
                        encoderSurface = activeEncoderSurface
                    )
                    if (triggerBuilder != null) {
                        applyControls(triggerBuilder, config, characteristics)
                        triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                        activeAfRegions?.let { triggerBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, it) }
                        activeAeRegions?.let { triggerBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, it) }
                        triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                        runCatching { session.capture(triggerBuilder.build(), null, backgroundHandler) }
                    }
                }
            }
        }

        rebuildRepeatingRequest()
        backgroundHandler?.postDelayed(focusResetRunnable, TAP_TO_FOCUS_RESET_DELAY_MS)
    }

    private fun resetTapToFocusToContinuous() {
        if (!tapToFocusActive && activeAfRegions == null && activeAeRegions == null) return
        tapToFocusActive = false
        activeAfRegions = null
        if (!aeLocked) {
            activeAeRegions = null
        }
        if (captureSession != null && currentConfig != null) {
            rebuildRepeatingRequest()
        }
    }

    private fun cameraDeviceForRequest(explicit: CameraDevice?): CameraDevice? {
        return explicit ?: cameraDevice
    }

    private fun handleHighSpeedRepeatingFailure(
        reason: String,
        exception: Throwable,
        expectedSession: CameraCaptureSession,
        capturedCamera: CameraDevice?,
        capturedGeneration: Long
    ) {
        if (
            capturedCamera == null ||
            !isCurrentCameraStream(capturedGeneration, capturedCamera) ||
            captureSession !== expectedSession ||
            currentConfig == null
        ) {
            return
        }
        onStatus("High-speed request failed; using regular session: ${exception.javaClass.simpleName}")
        fallbackToRegularSession(reason, expectedSession, capturedCamera, capturedGeneration)
    }

    private fun fallbackToRegularSession(
        reason: String,
        expectedSession: CameraCaptureSession,
        capturedCamera: CameraDevice,
        capturedGeneration: Long
    ) {
        if (
            !isCurrentCameraStream(capturedGeneration, capturedCamera) ||
            captureSession !== expectedSession ||
            currentConfig == null
        ) {
            return
        }
        val previewSurface = activePreviewSurface ?: return
        val readerSurface = activeReaderSurface ?: return
        val encoderSurface = activeEncoderSurface
        if (
            !isCurrentCameraStream(capturedGeneration, capturedCamera) ||
            captureSession !== expectedSession
        ) {
            return
        }
        runCatching { expectedSession.stopRepeating() }
        runCatching { expectedSession.close() }
        if (captureSession === expectedSession) {
            captureSession = null
        } else {
            return
        }
        highSpeedSessionActive = false
        updateStreamDebugState(
            sessionMode = "regular",
            sessionModeReason = reason,
            requestTemplate = null,
            targetSurfaces = emptyList(),
            highSpeedActive = false
        )
        if (
            isCurrentCameraStream(capturedGeneration, capturedCamera) &&
            captureSession == null
        ) {
            createLogicalSession(capturedCamera, previewSurface, readerSurface, encoderSurface, capturedGeneration)
        }
    }

    private fun isCurrentStreamGeneration(generation: Long): Boolean {
        return streamGeneration.get() == generation && currentConfig != null
    }

    private fun isCurrentCameraStream(generation: Long, camera: CameraDevice): Boolean {
        return isCurrentStreamGeneration(generation) && cameraDevice === camera
    }

    private fun applyControls(
        builder: CaptureRequest.Builder,
        config: CameraStreamConfig,
        characteristics: CameraCharacteristics?
    ) {
        effectiveTargetFpsRange(config, highSpeedSessionActive)
            ?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        builder.set(CaptureRequest.JPEG_QUALITY, config.jpegQuality.coerceIn(30, 98).toByte())
        applyVideoStabilization(builder, characteristics)
        applyZoom(builder, config.zoomRatio, characteristics)
        applyExposure(builder, config.exposureCompensation, characteristics)
        applyFocus(builder, config, characteristics)
        applyTorch(builder, config.torchEnabled, characteristics)
    }

    private fun applyVideoStabilization(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics?
    ) {
        val modes = characteristics
            ?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.toList()
            .orEmpty()
        if (highSpeedSessionActive) {
            if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF in modes) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }
            return
        }

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in modes
        ) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            )
            return
        }

        if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in modes) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
            return
        }

        val oisModes = characteristics
            ?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.toList()
            .orEmpty()
        if (CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON in oisModes) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        }
    }

    private fun applyZoom(
        builder: CaptureRequest.Builder,
        zoomRatio: Float?,
        characteristics: CameraCharacteristics?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zoomRatioRange = characteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoomRatioRange != null && zoomRatio != null) {
                builder.set(
                    CaptureRequest.CONTROL_ZOOM_RATIO,
                    zoomRatio.coerceIn(zoomRatioRange.lower, zoomRatioRange.upper)
                )
                return
            }
        }
        applyCropZoomFallback(builder, zoomRatio, characteristics)
    }

    private fun applyExposure(
        builder: CaptureRequest.Builder,
        exposureCompensation: Int,
        characteristics: CameraCharacteristics?
    ) {
        val exposureRange = characteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (exposureRange != null) {
            builder.set(
                CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                exposureCompensation.coerceIn(exposureRange.lower, exposureRange.upper)
            )
        }
        val aeLockSupported = characteristics?.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) != false
        if (aeLockSupported) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, aeLocked)
        }
        val maxAeRegions = characteristics?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAeRegions > 0) {
            val aeRegions = activeAeRegions
            if (aeRegions != null) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRegions)
            } else if (highSpeedSessionActive) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, EMPTY_METERING_REGIONS)
            }
        }
    }

    private fun applyFocus(
        builder: CaptureRequest.Builder,
        config: CameraStreamConfig,
        characteristics: CameraCharacteristics?
    ) {
        val availableModes = characteristics
            ?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?.toList()
            .orEmpty()
        val maxAfRegions = characteristics?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0

        when (config.focusMode) {
            FocusMode.AUTO -> {
                val afMode = if (tapToFocusActive && CaptureRequest.CONTROL_AF_MODE_AUTO in availableModes) {
                    CaptureRequest.CONTROL_AF_MODE_AUTO
                } else {
                    when {
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in availableModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in availableModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                        CaptureRequest.CONTROL_AF_MODE_AUTO in availableModes -> CaptureRequest.CONTROL_AF_MODE_AUTO
                        else -> CaptureRequest.CONTROL_AF_MODE_OFF
                    }
                }
                builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
                if (maxAfRegions > 0) {
                    val afRegions = activeAfRegions
                    if (afRegions != null) {
                        builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRegions)
                    } else if (highSpeedSessionActive) {
                        builder.set(CaptureRequest.CONTROL_AF_REGIONS, EMPTY_METERING_REGIONS)
                    }
                }
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }

            FocusMode.MANUAL -> {
                val manualAllowed = CaptureRequest.CONTROL_AF_MODE_OFF in availableModes
                builder.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    if (manualAllowed) CaptureRequest.CONTROL_AF_MODE_OFF else CaptureRequest.CONTROL_AF_MODE_AUTO
                )
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                if (manualAllowed) {
                    builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, config.focusDistance ?: 0f)
                }
            }
        }
    }

    private fun applyTorch(
        builder: CaptureRequest.Builder,
        torchEnabled: Boolean,
        characteristics: CameraCharacteristics?
    ) {
        val flashAvailable = characteristics?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (!flashAvailable) {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            return
        }
        builder.set(
            CaptureRequest.FLASH_MODE,
            if (torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
        )
    }

    private fun updateStreamDebugState(
        sessionMode: String,
        sessionModeReason: String?,
        requestTemplate: String?,
        targetSurfaces: List<String>,
        highSpeedActive: Boolean
    ) {
        val config = currentConfig
        val characteristics = currentCharacteristics
        val builder = currentRequestBuilder
        streamDebugState = CameraStreamDebugState(
            cameraId = config?.option?.logicalCameraId,
            physicalCameraId = config?.option?.physicalCameraId,
            outputSize = config?.outputSize?.let(::sizeLabel),
            mjpegSize = config?.mjpegSize?.let(::sizeLabel),
            targetFps = config?.targetFps,
            targetFpsRange = config?.let { effectiveTargetFpsRange(it, highSpeedActive) }?.let(::rangeLabel),
            h264Enabled = config?.h264Enabled == true,
            mjpegPipeline = activeMjpegPipeline.controlValue,
            highSpeedRequested = config?.highSpeedVideoEnabled == true,
            highSpeedActive = highSpeedActive,
            sessionMode = sessionMode,
            sessionModeReason = preservedSessionModeReason(sessionMode, sessionModeReason),
            requestTemplate = requestTemplate,
            targetSurfaces = targetSurfaces,
            requestedZoomRatio = config?.zoomRatio,
            appliedZoomRatio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder?.get(CaptureRequest.CONTROL_ZOOM_RATIO)
            } else {
                null
            },
            cropRegion = builder?.get(CaptureRequest.SCALER_CROP_REGION)?.let(::rectLabel),
            activeArraySize = characteristics
                ?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?.let(::rectLabel),
            videoStabilizationMode = builder
                ?.get(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)
                ?.let(::videoStabilizationLabel)
        )
    }

    private fun applyCropZoomFallback(
        builder: CaptureRequest.Builder,
        zoomRatio: Float?,
        characteristics: CameraCharacteristics?
    ) {
        val rect = characteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val ratio = zoomRatio ?: 1f
        if (ratio <= 1f) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, rect)
            return
        }

        val cropWidth = (rect.width() / ratio).toInt().coerceAtLeast(1)
        val cropHeight = (rect.height() / ratio).toInt().coerceAtLeast(1)
        val left = rect.left + (rect.width() - cropWidth) / 2
        val top = rect.top + (rect.height() - cropHeight) / 2
        builder.set(
            CaptureRequest.SCALER_CROP_REGION,
            Rect(left, top, left + cropWidth, top + cropHeight)
        )
    }

    private fun effectiveTargetFpsRange(config: CameraStreamConfig, highSpeedActive: Boolean): Range<Int>? {
        return if (highSpeedActive) {
            config.targetFpsRange
        } else {
            config.regularFallbackFpsRange ?: config.targetFpsRange
        }
    }

    private fun highSpeedSessionModeReason(config: CameraStreamConfig): String? {
        val range = config.targetFpsRange ?: return null
        return if (range.lower != range.upper) "high-speed-variable-range" else null
    }

    private fun preservedSessionModeReason(sessionMode: String, sessionModeReason: String?): String? {
        return sessionModeReason ?: streamDebugState.sessionModeReason.takeIf { sessionMode.startsWith("regular") }
    }

    private fun sizeLabel(size: android.util.Size): String = "${size.width}x${size.height}"

    private fun rangeLabel(range: android.util.Range<Int>): String = "${range.lower}-${range.upper}"

    private fun rectLabel(rect: Rect): String = "${rect.left},${rect.top},${rect.right},${rect.bottom}"

    private fun videoStabilizationLabel(mode: Int): String {
        return when (mode) {
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF -> "OFF"
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON -> "ON"
            2 -> "PREVIEW_STABILIZATION"
            else -> "UNKNOWN_$mode"
        }
    }

    private fun startThread() {
        backgroundThread = HandlerThread("CameraStreamer").also { thread ->
            thread.start()
            backgroundHandler = Handler(thread.looper)
        }
        imageReaderThread = HandlerThread("MjpegImageReader").also { thread ->
            thread.start()
            imageReaderHandler = Handler(thread.looper)
        }
    }

    private fun stopThread() {
        imageReaderThread?.quitSafely()
        imageReaderThread?.join()
        imageReaderThread = null
        imageReaderHandler = null
        backgroundThread?.quitSafely()
        backgroundThread?.join()
        backgroundThread = null
        backgroundHandler = null
    }

    private data class JpegEncodeResult(
        val bytes: ByteArray,
        val rotationAppliedBeforeEncodeDegrees: Int,
        val yuvToNv21DurationMs: Long,
        val jpegCompressDurationMs: Long,
        val overlayAppliedBeforeEncode: Boolean,
        val overlayRenderDurationMs: Long
    )

    private sealed class CopiedFrame {
        abstract val width: Int
        abstract val height: Int

        data class Yuv(
            val nv21: ByteArray,
            override val width: Int,
            override val height: Int,
            val yuvToNv21DurationMs: Long
        ) : CopiedFrame()

        data class CameraJpeg(
            val bytes: ByteArray,
            override val width: Int,
            override val height: Int
        ) : CopiedFrame()
    }

    private fun copyCapturedFrame(image: Image, pipeline: MjpegPipeline): CopiedFrame {
        return when (pipeline) {
            MjpegPipeline.YUV_JPEG -> {
                val convertStartedAtMs = SystemClock.elapsedRealtime()
                val nv21 = yuv420888ToNv21(image)
                CopiedFrame.Yuv(
                    nv21 = nv21,
                    width = image.width,
                    height = image.height,
                    yuvToNv21DurationMs = SystemClock.elapsedRealtime() - convertStartedAtMs
                )
            }

            MjpegPipeline.CAMERA_JPEG -> CopiedFrame.CameraJpeg(
                bytes = copyCameraJpegBytes(image),
                width = image.width,
                height = image.height
            )
        }
    }

    private fun copyCameraJpegBytes(image: Image): ByteArray {
        val buffer = image.planes.firstOrNull()?.buffer?.duplicate()
        if (buffer == null) return ByteArray(0)
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    private fun cameraJpegBytesToResult(bytes: ByteArray): JpegEncodeResult {
        return JpegEncodeResult(
            bytes = bytes,
            rotationAppliedBeforeEncodeDegrees = 0,
            yuvToNv21DurationMs = 0,
            jpegCompressDurationMs = 0,
            overlayAppliedBeforeEncode = false,
            overlayRenderDurationMs = 0
        )
    }

    private fun yuv420ToJpegFromNv21(
        nv21: ByteArray,
        width: Int,
        height: Int,
        yuvToNv21DurationMs: Long,
        jpegQuality: Int,
        outputRotationDegrees: Int,
        overlayStatus: VideoOverlayStatus
    ): JpegEncodeResult {
        val normalizedOutputRotation = normalizeOutputRotationDegrees(outputRotationDegrees)
        val activeNv21: ByteArray
        val encodedWidth: Int
        val encodedHeight: Int
        when (normalizedOutputRotation) {
            90 -> {
                val dst = obtainNv21RotateBuffer(nv21.size)
                rotateNv21By90(nv21, dst, width, height)
                activeNv21 = dst
                encodedWidth = height
                encodedHeight = width
            }
            180 -> {
                rotateNv21By180InPlace(nv21, width, height)
                activeNv21 = nv21
                encodedWidth = width
                encodedHeight = height
            }
            270 -> {
                val dst = obtainNv21RotateBuffer(nv21.size)
                rotateNv21By270(nv21, dst, width, height)
                activeNv21 = dst
                encodedWidth = height
                encodedHeight = width
            }
            else -> {
                activeNv21 = nv21
                encodedWidth = width
                encodedHeight = height
            }
        }
        var overlayAppliedBeforeEncode = false
        var overlayRenderDurationMs = 0L
        if (overlayStatus.enabled) {
            val timestamp = synchronized(overlayTimeFormat) {
                overlayTimeFormat.format(Date())
            }
            val overlayStartedAtMs = SystemClock.elapsedRealtime()
            runCatching {
                overlayRenderer.blendOntoNv21(
                    nv21 = activeNv21,
                    width = encodedWidth,
                    height = encodedHeight,
                    timestamp = timestamp,
                    status = overlayStatus
                )
            }.onSuccess {
                overlayAppliedBeforeEncode = true
                overlayRenderDurationMs = SystemClock.elapsedRealtime() - overlayStartedAtMs
            }
        }
        val yuvImage = YuvImage(activeNv21, ImageFormat.NV21, encodedWidth, encodedHeight, null)
        val compressStartedAtMs = SystemClock.elapsedRealtime()
        jpegOutputBuffer.reset()
        yuvImage.compressToJpeg(
            Rect(0, 0, encodedWidth, encodedHeight),
            jpegQuality.coerceIn(30, 98),
            jpegOutputBuffer
        )
        val jpeg = jpegOutputBuffer.toByteArray()
        return JpegEncodeResult(
            bytes = jpeg,
            rotationAppliedBeforeEncodeDegrees = normalizedOutputRotation,
            yuvToNv21DurationMs = yuvToNv21DurationMs,
            jpegCompressDurationMs = SystemClock.elapsedRealtime() - compressStartedAtMs,
            overlayAppliedBeforeEncode = overlayAppliedBeforeEncode,
            overlayRenderDurationMs = overlayRenderDurationMs
        )
    }

    private fun obtainNv21CaptureBuffer(requiredSize: Int): ByteArray {
        var buffer = nv21CaptureBuffer
        if (buffer.size != requiredSize) {
            buffer = ByteArray(requiredSize)
            nv21CaptureBuffer = buffer
        }
        return buffer
    }

    private fun obtainNv21RotateBuffer(requiredSize: Int): ByteArray {
        var buffer = nv21RotateBuffer
        if (buffer.size != requiredSize) {
            buffer = ByteArray(requiredSize)
            nv21RotateBuffer = buffer
        }
        return buffer
    }

    private fun yuv420888ToNv21(image: Image): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = ySize shr 1
        val out = obtainNv21CaptureBuffer(ySize + uvSize)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()

        val yRowStride = yPlane.rowStride
        val uvRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        if (yRowStride == width) {
            yBuffer.position(0)
            yBuffer.get(out, 0, ySize)
        } else {
            var position = 0
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                yBuffer.get(out, position, width)
                position += width
            }
        }

        val uvWidth = width shr 1
        val uvHeight = height shr 1
        val scratchStride = max(uvRowStride, vRowStride)
        if (uRowScratch.size < scratchStride) {
            uRowScratch = ByteArray(scratchStride)
        }
        if (vRowScratch.size < scratchStride) {
            vRowScratch = ByteArray(scratchStride)
        }
        val uRow = uRowScratch
        val vRow = vRowScratch
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        var uvPosition = ySize
        if (uvPixelStride == 2 && vPixelStride == 2 && uvRowStride == vRowStride) {
            val rowSpan = uvWidth shl 1
            for (row in 0 until uvHeight) {
                val rowStart = row * uvRowStride
                val uLen = minOf(uvRowStride, uLimit - rowStart)
                val vLen = minOf(vRowStride, vLimit - rowStart)
                if (uLen <= 0 || vLen <= 0) break
                uBuffer.position(rowStart)
                vBuffer.position(rowStart)
                uBuffer.get(uRow, 0, uLen)
                vBuffer.get(vRow, 0, vLen)
                val maxOffset = minOf(rowSpan - 1, uLen, vLen)
                var offset = 0
                while (offset < maxOffset) {
                    out[uvPosition++] = vRow[offset]
                    out[uvPosition++] = uRow[offset]
                    offset += 2
                }
            }
        } else if (uvPixelStride == 1 && vPixelStride == 1) {
            for (row in 0 until uvHeight) {
                val uStart = row * uvRowStride
                val vStart = row * vRowStride
                val uLen = minOf(uvWidth, uLimit - uStart)
                val vLen = minOf(uvWidth, vLimit - vStart)
                if (uLen <= 0 || vLen <= 0) break
                uBuffer.position(uStart)
                vBuffer.position(vStart)
                uBuffer.get(uRow, 0, uLen)
                vBuffer.get(vRow, 0, vLen)
                val cols = minOf(uvWidth, uLen, vLen)
                for (col in 0 until cols) {
                    out[uvPosition++] = vRow[col]
                    out[uvPosition++] = uRow[col]
                }
            }
        } else {
            for (row in 0 until uvHeight) {
                val uStart = row * uvRowStride
                val vStart = row * vRowStride
                val uLen = minOf(uvRowStride, uLimit - uStart)
                val vLen = minOf(vRowStride, vLimit - vStart)
                if (uLen <= 0 || vLen <= 0) break
                uBuffer.position(uStart)
                vBuffer.position(vStart)
                uBuffer.get(uRow, 0, uLen)
                vBuffer.get(vRow, 0, vLen)
                for (col in 0 until uvWidth) {
                    val vOff = col * vPixelStride
                    val uOff = col * uvPixelStride
                    if (vOff >= vLen || uOff >= uLen) break
                    out[uvPosition++] = vRow[vOff]
                    out[uvPosition++] = uRow[uOff]
                }
            }
        }

        return out
    }

    private fun rotateNv21By90(src: ByteArray, dst: ByteArray, srcW: Int, srcH: Int) {
        val ySize = srcW * srcH
        var dstIdx = 0
        for (x in 0 until srcW) {
            var srcIdx = (srcH - 1) * srcW + x
            for (i in 0 until srcH) {
                dst[dstIdx++] = src[srcIdx]
                srcIdx -= srcW
            }
        }

        val halfW = srcW shr 1
        val halfH = srcH shr 1
        var uvDstIdx = ySize
        for (cx in 0 until halfW) {
            var uvSrcIdx = ySize + (halfH - 1) * srcW + (cx shl 1)
            for (i in 0 until halfH) {
                dst[uvDstIdx++] = src[uvSrcIdx]
                dst[uvDstIdx++] = src[uvSrcIdx + 1]
                uvSrcIdx -= srcW
            }
        }
    }

    private fun rotateNv21By270(src: ByteArray, dst: ByteArray, srcW: Int, srcH: Int) {
        val ySize = srcW * srcH
        var dstIdx = 0
        for (x in srcW - 1 downTo 0) {
            var srcIdx = x
            for (i in 0 until srcH) {
                dst[dstIdx++] = src[srcIdx]
                srcIdx += srcW
            }
        }

        val halfW = srcW shr 1
        val halfH = srcH shr 1
        var uvDstIdx = ySize
        for (cx in halfW - 1 downTo 0) {
            var uvSrcIdx = ySize + (cx shl 1)
            for (i in 0 until halfH) {
                dst[uvDstIdx++] = src[uvSrcIdx]
                dst[uvDstIdx++] = src[uvSrcIdx + 1]
                uvSrcIdx += srcW
            }
        }
    }

    private fun rotateNv21By180InPlace(nv21: ByteArray, width: Int, height: Int) {
        val ySize = width * height
        var yStart = 0
        var yEnd = ySize - 1
        while (yStart < yEnd) {
            val temp = nv21[yStart]
            nv21[yStart] = nv21[yEnd]
            nv21[yEnd] = temp
            yStart += 1
            yEnd -= 1
        }

        var uvStart = ySize
        var uvEnd = nv21.size - 2
        while (uvStart < uvEnd) {
            val leftV = nv21[uvStart]
            val leftU = nv21[uvStart + 1]
            nv21[uvStart] = nv21[uvEnd]
            nv21[uvStart + 1] = nv21[uvEnd + 1]
            nv21[uvEnd] = leftV
            nv21[uvEnd + 1] = leftU
            uvStart += 2
            uvEnd -= 2
        }
    }

    private data class OutputTransformResult(
        val bytes: ByteArray,
        val transformDurationMs: Long,
        val overlayRenderDurationMs: Long
    )

    private fun applyOutputTransformIfNeeded(
        sourceJpeg: ByteArray,
        rotationDegrees: Int,
        jpegQuality: Int,
        overlayStatus: VideoOverlayStatus
    ): OutputTransformResult {
        if (sourceJpeg.isEmpty()) {
            return OutputTransformResult(sourceJpeg, 0, 0)
        }
        val transformStartedAtMs = SystemClock.elapsedRealtime()
        val normalizedRotation = normalizeOutputRotationDegrees(rotationDegrees)
        if (normalizedRotation == 0 && !overlayStatus.enabled) {
            return OutputTransformResult(sourceJpeg, 0, 0)
        }
        return runCatching {
            val decodeOptions = BitmapFactory.Options().apply {
                inMutable = overlayStatus.enabled
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(sourceJpeg, 0, sourceJpeg.size, decodeOptions)
                ?: return OutputTransformResult(sourceJpeg, 0, 0)
            val rotatedBitmap = if (normalizedRotation == 0) {
                decoded
            } else {
                Bitmap.createBitmap(
                    decoded,
                    0,
                    0,
                    decoded.width,
                    decoded.height,
                    Matrix().apply { postRotate(normalizedRotation.toFloat()) },
                    true
                )
            }
            if (rotatedBitmap !== decoded) {
                decoded.recycle()
            }

            var overlayRenderDurationMs = 0L
            val targetBitmap = if (overlayStatus.enabled) {
                val mutableBitmap = if (rotatedBitmap.isMutable) {
                    rotatedBitmap
                } else {
                    val copy = rotatedBitmap.copy(Bitmap.Config.ARGB_8888, true) ?: run {
                        if (rotatedBitmap !== decoded) {
                            rotatedBitmap.recycle()
                        } else {
                            decoded.recycle()
                        }
                        return OutputTransformResult(sourceJpeg, 0, 0)
                    }
                    if (copy !== rotatedBitmap) {
                        rotatedBitmap.recycle()
                    }
                    copy
                }

                val canvas = Canvas(mutableBitmap)
                val timestamp = synchronized(overlayTimeFormat) {
                    overlayTimeFormat.format(Date())
                }
                val overlayStartedAtMs = SystemClock.elapsedRealtime()
                overlayRenderer.drawOnCanvas(
                    canvas = canvas,
                    frameWidth = mutableBitmap.width,
                    frameHeight = mutableBitmap.height,
                    timestamp = timestamp,
                    status = overlayStatus
                )
                overlayRenderDurationMs = SystemClock.elapsedRealtime() - overlayStartedAtMs
                mutableBitmap
            } else {
                rotatedBitmap
            }

            val encoded = ByteArrayOutputStream().use { output ->
                targetBitmap.compress(
                    Bitmap.CompressFormat.JPEG,
                    jpegQuality.coerceIn(30, 98),
                    output
                )
                output.toByteArray()
            }
            targetBitmap.recycle()
            OutputTransformResult(
                bytes = encoded,
                transformDurationMs = SystemClock.elapsedRealtime() - transformStartedAtMs,
                overlayRenderDurationMs = overlayRenderDurationMs
            )
        }.getOrElse {
            OutputTransformResult(sourceJpeg, 0, 0)
        }
    }

    private fun normalizeOutputRotationDegrees(rotationDegrees: Int): Int {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        return when (normalized) {
            0, 90, 180, 270 -> normalized
            else -> 0
        }
    }

    private enum class VideoEncoderFormatTier {
        ULTRA_LOW_LATENCY_BASELINE,
        LOW_LATENCY_BASELINE,
        ULTRA_LOW_LATENCY,
        CONSERVATIVE_LOW_LATENCY,
        MINIMAL_COMPAT
    }

    private fun startVideoEncoder(config: CameraStreamConfig) {
        val width = config.outputSize.width
        val height = config.outputSize.height
        val bitrate = calculateBitrate(width, height, config.targetFps, config.streamQuality)
        val codec = configureVideoEncoderCodec(width, height, config.targetFps, bitrate)
        val timestampSource = currentCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        val timestampNormalizer = VideoTimestampNormalizer(
            sensorTimestampSourceIsRealtime =
                timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        )
        synchronized(videoEncoderLock) {
            videoEncoder = codec
            encoderInputSurface = codec.createInputSurface()
            codec.start()
            encoderRunning.set(true)
        }
        encoderDrainExecutor = Executors.newSingleThreadExecutor().also { executor ->
            executor.execute { drainVideoEncoder(codec, timestampNormalizer) }
        }
        onStatus("H.264 encoder ready (${bitrate / 1_000_000.0} Mbps)")
    }

    private fun configureVideoEncoderCodec(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int
    ): MediaCodec {
        var lastError: Exception? = null
        for (tier in VideoEncoderFormatTier.values()) {
            val format = createVideoEncoderFormat(width, height, fps, bitrate, tier)
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return codec
            } catch (error: Exception) {
                lastError = error
                runCatching { codec.release() }
            }
        }
        throw lastError ?: IllegalStateException("Unable to configure H.264 encoder")
    }

    private fun createVideoEncoderFormat(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        tier: VideoEncoderFormatTier
    ): MediaFormat {
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            when (tier) {
                VideoEncoderFormatTier.ULTRA_LOW_LATENCY_BASELINE -> {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(fps * 2, 120))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, selectAvcLevel(width, height, fps))
                }
                VideoEncoderFormatTier.LOW_LATENCY_BASELINE -> {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, selectAvcLevel(width, height, fps))
                }
                VideoEncoderFormatTier.ULTRA_LOW_LATENCY -> {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(fps * 2, 120))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                VideoEncoderFormatTier.CONSERVATIVE_LOW_LATENCY -> {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                }
                VideoEncoderFormatTier.MINIMAL_COMPAT -> Unit
            }
        }
    }

    private fun selectAvcLevel(width: Int, height: Int, fps: Int): Int {
        val macroblocksPerFrame = ((width + 15) / 16).toLong() * ((height + 15) / 16).toLong()
        val macroblocksPerSecond = macroblocksPerFrame * fps.coerceAtLeast(1)
        return when {
            macroblocksPerFrame <= 3_600L && macroblocksPerSecond <= 108_000L ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel31
            macroblocksPerFrame <= 5_120L && macroblocksPerSecond <= 216_000L ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel32
            macroblocksPerFrame <= 8_192L && macroblocksPerSecond <= 245_760L ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel4
            macroblocksPerFrame <= 8_704L && macroblocksPerSecond <= 522_240L ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel42
            macroblocksPerFrame <= 36_864L && macroblocksPerSecond <= 983_040L ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel51
            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
        }
    }

    private fun updateVideoEncoderBitrate(config: CameraStreamConfig) {
        val bitrate = calculateBitrate(
            width = config.outputSize.width,
            height = config.outputSize.height,
            fps = config.targetFps,
            quality = config.streamQuality
        )
        synchronized(videoEncoderLock) {
            val codec = videoEncoder ?: return
            runCatching {
                codec.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate)
                })
                onStatus("Updated H.264 bitrate (${bitrate / 1_000_000.0} Mbps)")
            }
        }
    }

    private fun stopVideoEncoder() {
        encoderRunning.set(false)
        runCatching { encoderDrainExecutor?.shutdownNow() }
        encoderDrainExecutor = null
        synchronized(videoEncoderLock) {
            runCatching { encoderInputSurface?.release() }
            encoderInputSurface = null
            runCatching { videoEncoder?.stop() }
            runCatching { videoEncoder?.release() }
            videoEncoder = null
        }
    }

    private fun drainVideoEncoder(codec: MediaCodec, timestampNormalizer: VideoTimestampNormalizer) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        val bufferInfo = MediaCodec.BufferInfo()
        // Some AVC encoders reject KEY_PREPEND_HEADER_TO_SYNC_FRAMES during configure.
        // Keep the current SPS/PPS here so a viewer can join at any key frame.
        var headers: ByteArray? = null
        while (encoderRunning.get()) {
            val index = try {
                codec.dequeueOutputBuffer(bufferInfo, 20_000)
            } catch (_: Exception) {
                break
            }

            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val codecConfig = buildCodecConfig(codec.outputFormat)
                    if (codecConfig != null) {
                        headers = codecConfig
                        onH264AccessUnit(
                            H264AccessUnit(
                                bytes = codecConfig,
                                isKeyFrame = false,
                                isCodecConfig = true,
                                presentationTimeUs = SystemClock.elapsedRealtimeNanos() / 1_000L
                            )
                        )
                    }
                }

                index >= 0 -> {
                    val outputBuffer = codec.getOutputBuffer(index)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        outputBuffer.get(bytes)
                        val annexB = toAnnexB(bytes)
                        val isCodecConfig =
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKeyFrame =
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (annexB.isNotEmpty()) {
                            if (isCodecConfig) headers = annexB
                            val prefix = headers
                            val payload = if (isKeyFrame && !isCodecConfig && prefix != null &&
                                !annexB.startsWithBytes(prefix)
                            ) prefix + annexB else annexB
                            val nowBootUs = SystemClock.elapsedRealtimeNanos() / 1_000L
                            val presentationTimeUs = if (isCodecConfig) {
                                nowBootUs
                            } else {
                                val nowMonoUs = System.nanoTime() / 1_000L
                                timestampNormalizer.normalize(
                                    rawPtsUs = bufferInfo.presentationTimeUs,
                                    nowBootUs = nowBootUs,
                                    nowMonoUs = nowMonoUs
                                )
                            }
                            onH264AccessUnit(
                                H264AccessUnit(
                                    bytes = payload,
                                    isKeyFrame = isKeyFrame,
                                    isCodecConfig = isCodecConfig,
                                    presentationTimeUs = presentationTimeUs
                                )
                            )
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun buildCodecConfig(format: MediaFormat): ByteArray? {
        val csd0 = format.getByteBuffer("csd-0")?.let { byteBufferToArray(it) }
        val csd1 = format.getByteBuffer("csd-1")?.let { byteBufferToArray(it) }
        if (csd0 == null && csd1 == null) {
            return null
        }
        val output = ByteArrayOutputStream()
        csd0?.let { output.write(withStartCode(it)) }
        csd1?.let { output.write(withStartCode(it)) }
        return output.toByteArray()
    }

    private fun toAnnexB(sample: ByteArray): ByteArray {
        if (sample.size >= 4 &&
            sample[0] == 0.toByte() &&
            sample[1] == 0.toByte() &&
            ((sample[2] == 0.toByte() && sample[3] == 1.toByte()) || sample[2] == 1.toByte())
        ) {
            return sample
        }

        val output = ByteArrayOutputStream(sample.size + 32)
        var offset = 0
        while (offset + 4 <= sample.size) {
            val length = ((sample[offset].toInt() and 0xFF) shl 24) or
                ((sample[offset + 1].toInt() and 0xFF) shl 16) or
                ((sample[offset + 2].toInt() and 0xFF) shl 8) or
                (sample[offset + 3].toInt() and 0xFF)
            offset += 4
            if (length <= 0 || offset + length > sample.size) {
                return withStartCode(sample)
            }
            output.write(byteArrayOf(0, 0, 0, 1))
            output.write(sample, offset, length)
            offset += length
        }
        return output.toByteArray()
    }

    private fun withStartCode(bytes: ByteArray): ByteArray {
        return if (bytes.size >= 4 &&
            bytes[0] == 0.toByte() &&
            bytes[1] == 0.toByte() &&
            ((bytes[2] == 0.toByte() && bytes[3] == 1.toByte()) || bytes[2] == 1.toByte())
        ) {
            bytes
        } else {
            byteArrayOf(0, 0, 0, 1) + bytes
        }
    }

    private fun byteBufferToArray(buffer: java.nio.ByteBuffer): ByteArray {
        val duplicate = buffer.duplicate()
        duplicate.clear()
        val bytes = ByteArray(duplicate.remaining())
        duplicate.get(bytes)
        return bytes
    }

    private fun calculateBitrate(width: Int, height: Int, fps: Int, quality: Int): Int {
        val safeFps = fps.coerceAtLeast(1)
        val effectiveFps = when {
            safeFps <= 30 -> safeFps.toDouble()
            safeFps <= 60 -> 30.0 + (safeFps - 30) * 0.65
            else -> 49.5 + (safeFps - 60) * 0.45
        }
        val tier = StreamQualityTier.fromPercent(quality)
        val bitsPerPixelFrame = when (tier) {
            StreamQualityTier.LOW -> 0.055
            StreamQualityTier.MEDIUM -> 0.100
            StreamQualityTier.HIGH -> 0.165
        }
        val pixelCount = width.toLong() * height.toLong()
        val resolutionEfficiency = if (pixelCount > 2_073_600L) {
            (2_073_600.0 / pixelCount.toDouble()).pow(0.25)
        } else {
            1.0
        }
        val bitrate = (pixelCount.toDouble() * effectiveFps * bitsPerPixelFrame * resolutionEfficiency).toLong()
        return bitrate.coerceIn(800_000L, 20_000_000L).toInt()
    }

    private companion object {
        const val TAP_TO_FOCUS_RESET_DELAY_MS = 2_500L
        val EMPTY_METERING_REGIONS = arrayOf(MeteringRectangle(0, 0, 0, 0, 0))
    }
}

/**
 * Normalizes Camera2/MediaCodec H.264 output presentation timestamps into the shared
 * CLOCK_BOOTTIME microsecond domain (SystemClock.elapsedRealtimeNanos() / 1_000L).
 */
internal class VideoTimestampNormalizer(
    private val sensorTimestampSourceIsRealtime: Boolean,
    private val fallbackEncodeDelayUs: Long = DEFAULT_FALLBACK_ENCODE_DELAY_US,
    private val maxPlausibleDriftUs: Long = DEFAULT_MAX_PLAUSIBLE_DRIFT_US
) {
    private var lastNormalizedUs: Long = Long.MIN_VALUE

    fun reset() {
        lastNormalizedUs = Long.MIN_VALUE
    }

    fun normalize(rawPtsUs: Long, nowBootUs: Long, nowMonoUs: Long): Long {
        val bootMinusMonoUs = nowBootUs - nowMonoUs
        val candidateUs = if (rawPtsUs > 0L) {
            val primaryUs = if (sensorTimestampSourceIsRealtime) {
                rawPtsUs
            } else {
                rawPtsUs + bootMinusMonoUs
            }
            val secondaryUs = if (sensorTimestampSourceIsRealtime) {
                rawPtsUs + bootMinusMonoUs
            } else {
                rawPtsUs
            }
            when {
                abs(primaryUs - nowBootUs) <= maxPlausibleDriftUs -> primaryUs
                abs(secondaryUs - nowBootUs) <= maxPlausibleDriftUs -> secondaryUs
                else -> (nowBootUs - fallbackEncodeDelayUs).coerceAtLeast(0L)
            }
        } else {
            (nowBootUs - fallbackEncodeDelayUs).coerceAtLeast(0L)
        }

        val monotonicUs = if (lastNormalizedUs != Long.MIN_VALUE && candidateUs < lastNormalizedUs) {
            lastNormalizedUs
        } else {
            candidateUs
        }
        lastNormalizedUs = monotonicUs
        return monotonicUs
    }

    companion object {
        const val DEFAULT_FALLBACK_ENCODE_DELAY_US = 30_000L
        const val DEFAULT_MAX_PLAUSIBLE_DRIFT_US = 2_000_000L
    }
}
