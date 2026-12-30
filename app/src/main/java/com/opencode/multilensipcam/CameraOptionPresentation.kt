package com.opencode.multilensipcam

import android.hardware.camera2.CameraCharacteristics

object CameraOptionPresentation {
    // Prefer the public multi-camera devices. Never pin their output to a physical sensor.
    fun buildSelectableOptions(options: List<CameraLensOption>, isChineseUi: Boolean): List<CameraLensOption> {
        val logical = options.filter { it.isLogicalSelection }
        fun pick(facing: Int, preferredId: String, english: String, chinese: String): CameraLensOption? {
            val candidates = logical.filter { it.lensFacing == facing }
            val camera = candidates.find { it.logicalCameraId == preferredId } ?: candidates.firstOrNull()
            return camera?.copy(label = if (isChineseUi) chinese else english)
        }
        return listOfNotNull(
            pick(CameraCharacteristics.LENS_FACING_BACK, "0", "Rear", "后置"),
            pick(CameraCharacteristics.LENS_FACING_FRONT, "1", "Front", "前置")
        ).ifEmpty { logical.take(1) }
    }
}
