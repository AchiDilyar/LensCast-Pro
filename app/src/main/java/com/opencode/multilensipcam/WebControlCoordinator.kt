package com.opencode.multilensipcam

/**
 * Applies validated [WebControlCommand] requests on the UI thread, coordinating stream restarts,
 * live runtime camera updates, audio state, and per-frame video watermark overlay updates.
 */
class WebControlCoordinator(
    private val isStreaming: () -> Boolean,
    private val stopStreaming: (String, Boolean) -> Unit,
    private val startStreaming: () -> Unit,
    private val restartStreaming: (String) -> Unit,
    private val getMjpegPipeline: () -> MjpegPipeline,
    private val setMjpegPipeline: (MjpegPipeline) -> Unit,
    private val getMjpegFullSize: () -> Boolean,
    private val setMjpegFullSize: (Boolean) -> Unit,
    private val getVideoOverlayEnabled: () -> Boolean,
    private val setVideoOverlayEnabled: (Boolean) -> Unit,
    private val getVideoOverlayTheme: () -> VideoOverlayTheme,
    private val setVideoOverlayTheme: (VideoOverlayTheme) -> Unit,
    private val setVideoOverlaySize: (Int) -> Unit,
    private val applyAudioControl: (Boolean) -> Unit,
    private val applyWebCameraSelection: (WebControlCommand) -> Boolean,
    private val selectedOption: () -> CameraLensOption?,
    private val resolveCapabilities: (CameraLensOption) -> CameraCapabilities,
    private val setCurrentCapabilities: (CameraCapabilities) -> Unit,
    private val applyWebResolutionSelection: (WebControlCommand, CameraCapabilities) -> Boolean,
    private val applyWebFpsSelection: (WebControlCommand, CameraCapabilities) -> Boolean,
    private val applyWebRuntimeControls: (WebControlCommand, CameraLensOption, CameraCapabilities, Boolean) -> Boolean,
    private val refreshControls: (Boolean) -> Unit,
    private val pushRuntimeControlsIfStreaming: () -> Unit,
    private val updateParameterSummary: () -> Unit
) {
    fun apply(command: WebControlCommand) {
        if (command.stopStreaming || command.streaming == false) {
            stopStreaming("Stopped", true)
            return
        }

        val shouldStartStreaming = command.streaming == true && !isStreaming()
        val effects = WebControlApplyEffects()

        val streamSelection = WebStreamControlSelections.resolve(
            command = command,
            currentMjpegPipeline = getMjpegPipeline(),
            currentMjpegFullSize = getMjpegFullSize()
        )
        if (streamSelection.requiresRestart) {
            setMjpegPipeline(streamSelection.mjpegPipeline)
            setMjpegFullSize(streamSelection.mjpegFullSize)
            effects.requiresRestart = true
        }

        command.videoOverlayEnabled?.let { enabled ->
            if (enabled != getVideoOverlayEnabled()) {
                setVideoOverlayEnabled(enabled)
            }
        }
        command.videoOverlayTheme?.let(VideoOverlayTheme::fromKey)?.let { theme ->
            if (theme != getVideoOverlayTheme()) {
                setVideoOverlayTheme(theme)
            }
        }
        command.videoOverlaySize?.let { size ->
            setVideoOverlaySize(size.coerceIn(VIDEO_OVERLAY_SIZE_MIN_PERCENT, VIDEO_OVERLAY_SIZE_MAX_PERCENT))
        }

        command.audioEnabled?.let { enabled ->
            applyAudioControl(enabled)
        }

        if (applyWebCameraSelection(command)) {
            effects.requiresRestart = true
            effects.cameraChanged = true
        }

        val option = selectedOption() ?: run {
            updateParameterSummary()
            return
        }
        val capabilities = resolveCapabilities(option)
        setCurrentCapabilities(capabilities)

        if (applyWebResolutionSelection(command, capabilities)) {
            effects.requiresRestart = true
        }

        if (applyWebFpsSelection(command, capabilities)) {
            effects.requiresRestart = true
        }

        if (applyWebRuntimeControls(command, option, capabilities, effects.cameraChanged)) {
            effects.runtimeChanged = true
        }

        refreshControls(false)
        if (effects.requiresRestart && !shouldStartStreaming) {
            restartStreaming("Updated from dashboard")
        } else if (shouldStartStreaming && !isStreaming()) {
            startStreaming()
        } else if (effects.runtimeChanged) {
            pushRuntimeControlsIfStreaming()
        } else {
            updateParameterSummary()
        }
    }
}
