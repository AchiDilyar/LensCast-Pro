package com.opencode.multilensipcam

import android.util.Range
import android.util.Size

data class ResolutionEntry(
    val label: String,
    val size: Size
)

data class FpsEntry(
    val label: String,
    val value: Int,
    val supported: Boolean
)

data class NativeControlSnapshot(
    val capabilities: CameraCapabilities,
    val resolutionEntries: List<ResolutionEntry>,
    val supportedFpsTiers: List<Int>,
    val fpsEntries: List<FpsEntry>,
    val availableFocusModes: List<FocusMode>,
    val selectedOutputSize: Size,
    val selectedTargetFps: Int,
    val selectedFocusMode: FocusMode,
    val selectedZoomRatio: Float?,
    val selectedFocusDistance: Float?,
    val selectedExposureCompensation: Int,
    val selectedTorchEnabled: Boolean,
    val zoomRange: Range<Float>?,
    val manualFocusSupported: Boolean,
    val exposureRange: Range<Int>?,
    val showFocusDistance: Boolean
)

object NativeControlSnapshots {
    fun resolve(
        repository: CameraLensRepository,
        option: CameraLensOption,
        capabilities: CameraCapabilities,
        allOptions: List<CameraLensOption>,
        selectedOutputSize: Size?,
        selectedTargetFps: Int?,
        selectedFocusMode: FocusMode,
        selectedZoomRatio: Float?,
        selectedFocusDistance: Float?,
        selectedExposureCompensation: Int,
        selectedTorchEnabled: Boolean,
        resetCameraSpecificValues: Boolean
    ): NativeControlSnapshot {
        val selectableSizes = repository.listSelectableSizes(capabilities)
        val resolutionEntries = selectableSizes.map { size ->
            ResolutionEntry(label = repository.sizeLabel(size), size = size)
        }
        val zoomRange = NativeZoomControls.effectiveRange(repository, option, capabilities, allOptions)
        val manualFocusSupported = repository.hasManualFocus(capabilities)
        val exposureRange = capabilities.exposureCompensationRange
        val availableFocusModes = if (manualFocusSupported) {
            listOf(FocusMode.AUTO, FocusMode.MANUAL)
        } else {
            listOf(FocusMode.AUTO)
        }
        val resolvedFocusMode = if (resetCameraSpecificValues) {
            FocusMode.AUTO
        } else {
            selectedFocusMode.takeIf { it in availableFocusModes } ?: FocusMode.AUTO
        }
        val resolvedOutputSize = selectedOutputSize
            ?.takeIf { it in capabilities.outputSizes }
            ?: repository.chooseRecommendedSize(capabilities)
        val supportedFpsTiers = repository.supportedFixedFpsTiers(capabilities, resolvedOutputSize)
        val fpsEntries = FrameRatePolicy.FIXED_TIERS.map { fps ->
            FpsEntry(
                label = "$fps fps",
                value = fps,
                supported = fps in supportedFpsTiers
            )
        }
        val resolvedTargetFps = selectedTargetFps
            ?.takeIf { it in supportedFpsTiers }
            ?: supportedFpsTiers.firstOrNull { it == 30 }
            ?: supportedFpsTiers.firstOrNull()
            ?: 30
        val resolvedZoomRatio = when {
            zoomRange == null -> null
            resetCameraSpecificValues -> NativeZoomControls.defaultRatio(repository, option, capabilities, allOptions)
                ?.coerceIn(zoomRange.lower, zoomRange.upper)
            selectedZoomRatio != null -> selectedZoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
            else -> NativeZoomControls.defaultRatio(repository, option, capabilities, allOptions)
                ?.coerceIn(zoomRange.lower, zoomRange.upper)
        }
        val resolvedFocusDistance = if (resetCameraSpecificValues || selectedFocusDistance == null) {
            0f
        } else {
            selectedFocusDistance.coerceIn(0f, capabilities.minimumFocusDistance)
        }
        val resolvedExposureCompensation = if (resetCameraSpecificValues) {
            0
        } else {
            exposureRange?.let { range ->
                selectedExposureCompensation.coerceIn(range.lower, range.upper)
            } ?: 0
        }
        val resolvedTorchEnabled = capabilities.flashAvailable && !resetCameraSpecificValues && selectedTorchEnabled

        return NativeControlSnapshot(
            capabilities = capabilities,
            resolutionEntries = resolutionEntries,
            supportedFpsTiers = supportedFpsTiers,
            fpsEntries = fpsEntries,
            availableFocusModes = availableFocusModes,
            selectedOutputSize = resolvedOutputSize,
            selectedTargetFps = resolvedTargetFps,
            selectedFocusMode = resolvedFocusMode,
            selectedZoomRatio = resolvedZoomRatio,
            selectedFocusDistance = resolvedFocusDistance,
            selectedExposureCompensation = resolvedExposureCompensation,
            selectedTorchEnabled = resolvedTorchEnabled,
            zoomRange = zoomRange,
            manualFocusSupported = manualFocusSupported,
            exposureRange = exposureRange,
            showFocusDistance = manualFocusSupported && resolvedFocusMode == FocusMode.MANUAL
        )
    }
}
