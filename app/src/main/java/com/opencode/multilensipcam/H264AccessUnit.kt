package com.opencode.multilensipcam

data class H264AccessUnit @JvmOverloads constructor(
    val bytes: ByteArray,
    val isKeyFrame: Boolean,
    val isCodecConfig: Boolean = false,
    val presentationTimeUs: Long = 0L
)
