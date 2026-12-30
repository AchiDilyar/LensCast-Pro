package com.opencode.multilensipcam

data class WebStreamControlSelection(
    val mjpegPipeline: MjpegPipeline,
    val mjpegFullSize: Boolean,
    val requiresRestart: Boolean
)

object WebStreamControlSelections {
    fun resolve(
        command: WebControlCommand,
        currentMjpegPipeline: MjpegPipeline,
        currentMjpegFullSize: Boolean
    ): WebStreamControlSelection {
        val nextMjpegPipeline = MjpegPipeline.fromControlValue(command.jpegPipeline) ?: currentMjpegPipeline
        val nextMjpegFullSize = command.mjpegFullSize ?: currentMjpegFullSize
        return WebStreamControlSelection(
            mjpegPipeline = nextMjpegPipeline,
            mjpegFullSize = nextMjpegFullSize,
            requiresRestart = nextMjpegPipeline != currentMjpegPipeline || nextMjpegFullSize != currentMjpegFullSize
        )
    }
}
