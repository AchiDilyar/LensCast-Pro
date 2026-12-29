package com.opencode.multilensipcam

object RtspTransport {
    fun tcpOffer(transport: String): String? = transport.split(',')
        .map { it.trim() }
        .firstOrNull { it.substringBefore(';').trim().equals("RTP/AVP/TCP", ignoreCase = true) }
}
