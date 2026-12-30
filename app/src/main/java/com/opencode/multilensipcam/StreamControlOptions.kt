package com.opencode.multilensipcam

import android.util.Size

enum class StreamQualityTier(val key: String, val percent: Int, val jpegQuality: Int) {
    LOW("low", 50, 50),
    MEDIUM("medium", 75, 75),
    HIGH("high", 100, 98);

    companion object {
        fun fromKey(key: String?): StreamQualityTier? =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) }

        fun fromPercent(percent: Int): StreamQualityTier =
            entries.minByOrNull { kotlin.math.abs(it.percent - percent) } ?: MEDIUM
    }
}

data class StreamPreset(
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val quality: Int
)

data class StreamFpsSelection(
    val targetFps: Int?,
    val unlimitedFpsSelected: Boolean = false
)

data class StreamPresetSelection(
    val outputSize: Size,
    val manualResolutionMode: Boolean,
    val targetFps: Int,
    val streamQuality: Int
)

object StreamControlOptions {
    val defaultQualityTier: StreamQualityTier = StreamQualityTier.MEDIUM
    val defaultQuality: Int = StreamQualityTier.MEDIUM.percent
    val qualityOptions: List<Int> = StreamQualityTier.entries.map { it.percent }

    val preset1080p30 = StreamPreset("1080p 30fps 75%", 1920, 1080, 30, 75)
    val preset4k30 = StreamPreset("4K 30fps 75%", 3840, 2160, 30, 75)
    val preset720p30 = StreamPreset("720p 30fps 100%", 1280, 720, 30, 100)
    val preset720p60 = StreamPreset("720p 60fps 75%", 1280, 720, 60, 75)
    val preset1080p60 = StreamPreset("1080p 60fps 75%", 1920, 1080, 60, 75)

    fun presetForKey(key: String): StreamPreset? {
        return when (key) {
            "1080p30" -> preset1080p30
            "4k30" -> preset4k30
            "720p30" -> preset720p30
            "720p60" -> preset720p60
            "1080p60" -> preset1080p60
            else -> null
        }
    }

    fun resolveFpsCommand(
        repository: CameraLensRepository,
        capabilities: CameraCapabilities,
        selectedOutputSize: Size?,
        selectedTargetFps: Int?,
        unlimitedFpsSelected: Boolean = false,
        requestedFps: Int?,
        @Suppress("UNUSED_PARAMETER")
        requestedUnlimitedFps: Boolean? = null
    ): StreamFpsSelection? {
        val outputSize = selectedOutputSize ?: repository.chooseRecommendedSize(capabilities)
        val supportedTiers = repository.supportedFixedFpsTiers(capabilities, outputSize)
        val requestedNearestFps = requestedFps?.let { fps ->
            supportedTiers.minByOrNull { kotlin.math.abs(it - fps) }
        }

        val nextTargetFps = requestedNearestFps
            ?: if (unlimitedFpsSelected) {
                selectedTargetFps?.let { fps ->
                    supportedTiers.minByOrNull { kotlin.math.abs(it - fps) }
                } ?: supportedTiers.firstOrNull { it == 30 }
                    ?: supportedTiers.firstOrNull()
                    ?: repository.chooseRecommendedFps(capabilities)
            } else {
                selectedTargetFps
            }

        val changed = nextTargetFps != selectedTargetFps || unlimitedFpsSelected
        return if (changed) {
            StreamFpsSelection(
                targetFps = nextTargetFps,
                unlimitedFpsSelected = false
            )
        } else {
            null
        }
    }

    fun isPresetSupported(
        repository: CameraLensRepository,
        capabilities: CameraCapabilities,
        preset: StreamPreset
    ): Boolean {
        if (preset.fps < 60) return true
        val presetSize = Size(preset.width, preset.height)
        return presetSize in capabilities.outputSizes &&
            preset.fps in repository.supportedFixedFpsTiers(capabilities, presetSize)
    }

    fun resolvePresetSelection(
        repository: CameraLensRepository,
        capabilities: CameraCapabilities,
        preset: StreamPreset
    ): StreamPresetSelection {
        val outputSize = repository.findSupportedOrNearestSize(capabilities, preset.width, preset.height)
            ?: repository.chooseRecommendedSize(capabilities)
        val supportedTiers = repository.supportedFixedFpsTiers(capabilities, outputSize)
        val targetFps = supportedTiers.minByOrNull { kotlin.math.abs(it - preset.fps) }
            ?: repository.chooseRecommendedFps(capabilities)
        return StreamPresetSelection(
            outputSize = outputSize,
            manualResolutionMode = outputSize !in repository.listSelectableSizes(capabilities),
            targetFps = targetFps,
            streamQuality = nearestQuality(preset.quality)
        )
    }

    fun nearestQuality(value: Int): Int {
        return StreamQualityTier.fromPercent(value).percent
    }
}
