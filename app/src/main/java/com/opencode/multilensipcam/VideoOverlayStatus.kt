package com.opencode.multilensipcam

enum class VideoOverlayTheme(val key: String) {
    CAPSULE("capsule"),
    MONITOR_HUD("monitor_hud"),
    FILM_LINE("film_line");

    companion object {
        fun fromKey(key: String?): VideoOverlayTheme =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: CAPSULE
    }
}

enum class VideoOverlaySizeTier(val key: String, val percent: Int) {
    XS("xs", 15),
    S("s", 30),
    M("m", 50),
    L("l", 75),
    XL("xl", 100);

    companion object {
        fun fromKey(key: String?): VideoOverlaySizeTier? =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) }

        fun fromPercent(percent: Int): VideoOverlaySizeTier =
            entries.minByOrNull { kotlin.math.abs(it.percent - percent) } ?: M
    }
}

data class VideoOverlayStatus(
    val enabled: Boolean,
    val sizePercent: Int,
    val batteryPercent: Int?,
    val charging: Boolean,
    val theme: VideoOverlayTheme = VideoOverlayTheme.CAPSULE
) {
    val sizeTier: VideoOverlaySizeTier
        get() = VideoOverlaySizeTier.fromPercent(sizePercent)

    val targetWidthPx: Float
        get() = videoOverlayTargetWidthPx(sizePercent)
}

const val VIDEO_OVERLAY_SIZE_MIN_PERCENT = 1
const val VIDEO_OVERLAY_SIZE_MAX_PERCENT = 100
private const val VIDEO_OVERLAY_WIDTH_MIN_PX = 280f
private const val VIDEO_OVERLAY_WIDTH_MAX_PX = 1400f

fun videoOverlayTargetWidthPx(sizePercent: Int): Float {
    val normalized = (sizePercent.coerceIn(VIDEO_OVERLAY_SIZE_MIN_PERCENT, VIDEO_OVERLAY_SIZE_MAX_PERCENT) - 1) / 99f
    return VIDEO_OVERLAY_WIDTH_MIN_PX + ((VIDEO_OVERLAY_WIDTH_MAX_PX - VIDEO_OVERLAY_WIDTH_MIN_PX) * normalized)
}
