package com.opencode.multilensipcam

import android.util.Range

object NativeZoomControls {
    fun effectiveRange(
        repository: CameraLensRepository,
        option: CameraLensOption?,
        capabilities: CameraCapabilities?,
        allOptions: List<CameraLensOption>
    ): Range<Float>? {
        val baseRange = capabilities?.zoomRatioRange ?: return null
        val cappedUpper = minOf(baseRange.upper, PreviewZoom.MAX_ZOOM_RATIO)
        if (cappedUpper <= baseRange.lower) {
            return Range(baseRange.lower, baseRange.lower)
        }
        val selected = option ?: return Range(baseRange.lower, cappedUpper)
        val lowerBound = repository.inferNativeZoomRatio(selected, capabilities, allOptions) ?: baseRange.lower
        return Range(lowerBound.coerceIn(baseRange.lower, cappedUpper), cappedUpper)
    }

    fun defaultRatio(
        repository: CameraLensRepository,
        option: CameraLensOption,
        capabilities: CameraCapabilities,
        allOptions: List<CameraLensOption>
    ): Float? {
        val range = effectiveRange(repository, option, capabilities, allOptions) ?: return null
        return repository.inferNativeZoomRatio(option, capabilities, allOptions) ?: 1f.coerceIn(range.lower, range.upper)
    }
}
