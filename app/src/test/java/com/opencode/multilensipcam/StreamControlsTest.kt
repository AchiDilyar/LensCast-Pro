package com.opencode.multilensipcam

import org.junit.Assert.*
import org.junit.Test

class StreamControlsTest {
    @Test fun zoomStopsAreLensSpecific() {
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 6f, 10f), PreviewZoom.stops(0.6f, 20f))
        assertEquals(listOf(3f, 6f, 8f), PreviewZoom.stops(3f, 8f))
        assertEquals(listOf(1f, 1.5f), PreviewZoom.stops(1f, 1.5f))
        assertTrue(PreviewZoom.stops(1f, 1f).isEmpty())
    }

    @Test fun zoomLabelsKeepFractionalValues() {
        assertEquals("0.6×", PreviewZoom.label(0.6f))
        assertEquals("3×", PreviewZoom.label(3f))
        assertEquals("1.25×", PreviewZoom.label(1.25f))
        assertFalse(PreviewZoom.isSelected(3f, 3.12f))
    }

    @Test fun highFrameRatePresetsKeepTheirOwnResolutionAndRate() {
        val hd = StreamControlOptions.presetForKey("720p60")!!
        val fullHd = StreamControlOptions.presetForKey("1080p60")!!
        assertEquals(720, hd.height)
        assertEquals(1080, fullHd.height)
        assertEquals(60, hd.fps)
        assertEquals(60, fullHd.fps)
        assertEquals(30, StreamControlOptions.presetForKey("720p30")!!.fps)
    }

    @Test fun slowerResolutionsExclude60AndRetainOrdinaryRates() {
        val rates = listOf(30, 30, 15, 60, 120)
        assertEquals(listOf(15, 30), FrameRatePolicy.options(rates, false))
        assertEquals(listOf(15, 30, 60), FrameRatePolicy.options(rates, true))
        assertTrue(FrameRatePolicy.permits60(16_683_350L))
        assertTrue(FrameRatePolicy.permits60(0L))
        assertFalse(FrameRatePolicy.permits60(33_333_333L))
    }

    @Test fun rtspOnlyAcceptsTheOfferedTcpTransport() {
        val udp = "RTP/AVP/UDP;unicast;client_port=5000-5001"
        val tcp = "RTP/AVP/TCP;unicast;interleaved=2-3"
        assertNull(RtspTransport.tcpOffer(udp))
        assertEquals(tcp, RtspTransport.tcpOffer(udp + ", " + tcp))
        assertEquals(tcp, RtspTransport.tcpOffer(tcp))
    }

    @Test fun dashboardAndCleanRoutesRemainSeparate() {
        assertEquals(WebHttpRoute.INDEX, WebHttpRoutes.resolve("/"))
        assertEquals(WebHttpRoute.CLEAN_FEED, WebHttpRoutes.resolve("/clean"))
        assertEquals(WebHttpRoute.CLEAN_FEED, WebHttpRoutes.resolve("/clean/"))
        assertEquals(WebHttpRoute.MJPEG, WebHttpRoutes.resolve("/video"))
        assertEquals(WebHttpRoute.MJPEG, WebHttpRoutes.resolve("/video.mjpeg"))
        assertFalse(WebCleanFeedPage.html.contains("/api/control"))
        assertFalse(WebCleanFeedPage.html.contains("<button"))
    }
}
