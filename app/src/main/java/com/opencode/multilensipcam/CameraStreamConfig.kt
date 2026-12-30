package com.opencode.multilensipcam

import android.util.Range
import android.util.Size

data class CameraStreamConfig(
    val option: CameraLensOption,
    val outputSize: Size,
    val mjpegSize: Size,
    val previewSize: Size = outputSize,
    val jpegQuality: Int = StreamQualityTier.MEDIUM.jpegQuality,
    val streamQuality: Int = StreamQualityTier.MEDIUM.percent,
    val targetFps: Int = 30,
    val targetFpsRange: Range<Int>? = null,
    val zoomRatio: Float? = null,
    val focusMode: FocusMode = FocusMode.AUTO,
    val focusDistance: Float? = null,
    val exposureCompensation: Int = 0,
    val torchEnabled: Boolean = false,
    val h264Enabled: Boolean = false,
    val mjpegPipeline: MjpegPipeline = MjpegPipeline.YUV_JPEG,
    val highSpeedVideoEnabled: Boolean = false,
    val regularFallbackFpsRange: Range<Int>? = null,
    val highSpeedVideoFallbackReason: String? = null
)

object CameraStreamConfigs {
    fun build(
        repository: CameraLensRepository,
        option: CameraLensOption,
        capabilities: CameraCapabilities,
        selectedOutputSize: Size?,
        useFullMjpegSize: Boolean,
        streamQuality: Int,
        selectedTargetFps: Int?,
        runtimeControls: NativeRuntimeControlValues,
        focusMode: FocusMode,
        h264Enabled: Boolean,
        mjpegPipeline: MjpegPipeline
    ): CameraStreamConfig {
        val outputSize = selectedOutputSize ?: repository.chooseRecommendedSize(capabilities)
        val supportedTiers = repository.supportedFixedFpsTiers(capabilities, outputSize)
        val requestedTargetFps = selectedTargetFps?.let { requested ->
            supportedTiers.minByOrNull { kotlin.math.abs(it - requested) }
        } ?: repository.chooseRecommendedFps(capabilities)

        // Prefer a regular session so the Web preview remains available alongside RTSP.
        val regularHighFps = when (requestedTargetFps) {
            60 -> outputSize in capabilities.regular60Sizes
            120 -> outputSize in capabilities.regular120Sizes
            else -> false
        }
        val highSpeedRange = if (!regularHighFps && h264Enabled && (requestedTargetFps == 60 || requestedTargetFps == 120)) {
            repository.chooseHighSpeedVideoFpsRange(capabilities, outputSize, requestedTargetFps)
        } else {
            null
        }
        val normalTargetRange = repository.chooseTargetFpsRange(capabilities, requestedTargetFps)
        val regularFallbackRange = if (highSpeedRange != null) {
            val fallbackFps = when {
                requestedTargetFps == 120 && outputSize in capabilities.regular60Sizes -> 60
                else -> minOf(requestedTargetFps, 30)
            }
            repository.chooseTargetFpsRange(capabilities, fallbackFps) ?: normalTargetRange
        } else {
            null
        }
        val targetRange = highSpeedRange ?: normalTargetRange
        val selectedFpsHasNoActiveRange = highSpeedRange == null &&
            normalTargetRange?.upper != requestedTargetFps
        val targetFps = if (selectedFpsHasNoActiveRange) {
            normalTargetRange?.upper ?: repository.chooseRecommendedFps(capabilities)
        } else {
            requestedTargetFps
        }
        val highSpeedFallbackReason = when {
            regularHighFps || highSpeedRange != null -> null
            requestedTargetFps < 60 -> null
            !h264Enabled -> "high-speed-video-is-h264-only"
            requestedTargetFps != 60 && requestedTargetFps != 120 -> "high-speed-fps-range-unavailable"
            !capabilities.hasConstrainedHighSpeedVideo -> "camera-lacks-constrained-high-speed-video"
            !repository.supportsHighSpeedVideoFps(capabilities, outputSize, requestedTargetFps) -> "selected-size-not-high-speed"
            else -> "high-speed-fps-range-unavailable"
        }
        val qualityTier = StreamQualityTier.fromPercent(streamQuality)
        val highSpeedEnabled = highSpeedRange != null
        val previewSize = if (highSpeedEnabled) {
            outputSize
        } else {
            repository.choosePreviewSize(capabilities, outputSize)
        }
        return CameraStreamConfig(
            option = option,
            outputSize = outputSize,
            mjpegSize = if (useFullMjpegSize) outputSize else repository.chooseMjpegSize(capabilities, outputSize),
            previewSize = previewSize,
            jpegQuality = qualityTier.jpegQuality,
            streamQuality = qualityTier.percent,
            targetFps = targetFps,
            targetFpsRange = targetRange,
            zoomRatio = runtimeControls.zoomRatio,
            focusMode = focusMode,
            focusDistance = runtimeControls.focusDistance,
            exposureCompensation = runtimeControls.exposureCompensation,
            torchEnabled = runtimeControls.torchEnabled,
            h264Enabled = h264Enabled,
            mjpegPipeline = mjpegPipeline,
            highSpeedVideoEnabled = highSpeedEnabled,
            regularFallbackFpsRange = regularFallbackRange,
            highSpeedVideoFallbackReason = highSpeedFallbackReason
        )
    }
}
