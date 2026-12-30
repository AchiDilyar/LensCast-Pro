package com.opencode.multilensipcam

import org.junit.Assert.*
import org.junit.Test

class StreamControlsTest {
    @Test fun rearZoomStopsFollowFlagshipSetClampUltrawideAndCapAt10x() {
        assertEquals(10f, PreviewZoom.MAX_ZOOM_RATIO, 0.0001f)
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 6f, 10f), PreviewZoom.DIAL_MARKS)
        assertEquals(listOf(0.6f, 1f, 3f, 6f), PreviewZoom.stops(0.6f, 20f))
        assertEquals(listOf(0.6f, 1f, 3f, 6f), PreviewZoom.stops(0.5f, 10f))
        assertEquals(listOf(0.7f, 1f, 3f), PreviewZoom.stops(0.7f, 3f))
        assertEquals(listOf(1f, 3f, 6f), PreviewZoom.stops(1f, 8f))
        assertEquals(listOf(1f), PreviewZoom.stops(1f, 1.5f))
        assertTrue(PreviewZoom.stops(1f, 1f).isEmpty())
    }

    @Test fun frontZoomStopsAreConservativeAndHideWhenUnsupported() {
        assertEquals(listOf(1f, 2f), PreviewZoom.stops(1f, 4f, isFrontFacing = true))
        assertEquals(listOf(1f, 1.8f), PreviewZoom.stops(1f, 1.8f, isFrontFacing = true))
        assertEquals(listOf(1f, 1.5f), PreviewZoom.stops(1f, 1.5f, isFrontFacing = true))
        assertTrue(PreviewZoom.stops(1f, 1.4f, isFrontFacing = true).isEmpty())
        assertTrue(PreviewZoom.stops(1f, 1f, isFrontFacing = true).isEmpty())
    }

    @Test fun zoomWheelIsContinuousReversibleAndBounded() {
        val tenTicksDp = 10f * PreviewZoom.TICK_SPACING_DP
        val zoom = PreviewZoom.drag(1f, tenTicksDp, 0.6f, PreviewZoom.MAX_ZOOM_RATIO)
        assertEquals(2f, zoom, 0.001f)
        assertEquals(1f, PreviewZoom.drag(zoom, -tenTicksDp, 0.6f, PreviewZoom.MAX_ZOOM_RATIO), 0.0001f)
        assertEquals(0.6f, PreviewZoom.drag(1f, -500f, 0.6f, PreviewZoom.MAX_ZOOM_RATIO))
        assertEquals(10f, PreviewZoom.drag(3f, 500f, 0.6f, PreviewZoom.MAX_ZOOM_RATIO))
    }

    @Test fun logicalCamerasWinOverPhysicalIdsAndScanOrder() {
        fun camera(id: String, front: Boolean = false) = CameraLensOption(id, null, id, if (front) 0 else 1)
        val cameras = listOf(
            camera("3"),
            camera("0").copy(physicalCameraId = "4"),
            camera("2"),
            camera("4"),
            camera("1", true),
            camera("0"),
            camera("7", true)
        )
        val options = CameraOptionPresentation.buildSelectableOptions(cameras, true)
        assertEquals(listOf("0", "1"), options.map { it.logicalCameraId })
        assertEquals(listOf("后置", "前置"), options.map { it.label })
        assertTrue(options.all { it.isLogicalSelection })
        val fallback = CameraOptionPresentation.buildSelectableOptions(listOf(camera("5", true), camera("9")), false)
        assertEquals(listOf("9", "5"), fallback.map { it.logicalCameraId })
    }

    @Test fun zoomLabelsEnforceOneDecimalPrecision() {
        assertEquals("0.6×", PreviewZoom.label(0.6f))
        assertEquals("0.7×", PreviewZoom.label(0.67f))
        assertEquals("3×", PreviewZoom.label(3f))
        assertEquals("6×", PreviewZoom.label(6f))
        assertEquals("10×", PreviewZoom.label(10f))
        assertEquals("1.3×", PreviewZoom.label(1.25f))
        assertFalse(PreviewZoom.isSelected(3f, 3.12f))
    }

    @Test fun mergedStopSlotAndCompactZoomFormatMatchFlagshipRules() {
        val stops = listOf(0.6f, 1f, 3f, 6f)
        assertEquals(0.6f, NativePreviewZoom.activeStopForRatio(stops, 0.5f))
        assertEquals(0.6f, NativePreviewZoom.activeStopForRatio(stops, 0.6f))
        assertEquals(0.6f, NativePreviewZoom.activeStopForRatio(stops, 0.8f))
        assertEquals(1f, NativePreviewZoom.activeStopForRatio(stops, 1.0f))
        assertEquals(1f, NativePreviewZoom.activeStopForRatio(stops, 1.5f))
        assertEquals(1f, NativePreviewZoom.activeStopForRatio(stops, 2.9f))
        assertEquals(3f, NativePreviewZoom.activeStopForRatio(stops, 3.0f))
        assertEquals(3f, NativePreviewZoom.activeStopForRatio(stops, 4.0f))
        assertEquals(6f, NativePreviewZoom.activeStopForRatio(stops, 6.0f))
        assertEquals(6f, NativePreviewZoom.activeStopForRatio(stops, 10.0f))
        assertNull(NativePreviewZoom.activeStopForRatio(emptyList(), 1.0f))

        assertEquals("0.6", NativePreviewZoom.formatCompactZoom(0.6f, withSuffix = false))
        assertEquals("0.6×", NativePreviewZoom.formatCompactZoom(0.6f, withSuffix = true))
        assertEquals("1", NativePreviewZoom.formatCompactZoom(1.0f, withSuffix = false))
        assertEquals("1×", NativePreviewZoom.formatCompactZoom(1.0f, withSuffix = true))
        assertEquals("1.5×", NativePreviewZoom.formatCompactZoom(1.52f, withSuffix = true))
        assertEquals("4×", NativePreviewZoom.formatCompactZoom(4.0f, withSuffix = true))
        assertEquals("10×", NativePreviewZoom.formatCompactZoom(10.0f, withSuffix = true))
    }

    @Test fun fixedFpsTiersSupport30_60_120WithoutUnlimited() {
        assertEquals(listOf(30, 60, 120), FrameRatePolicy.FIXED_TIERS)
        assertTrue(FrameRatePolicy.permits60(16_683_350L))
        assertTrue(FrameRatePolicy.permits60(0L))
        assertFalse(FrameRatePolicy.permits60(33_333_333L))
        assertTrue(FrameRatePolicy.permits120(8_333_333L))
        assertTrue(FrameRatePolicy.permits120(0L))
        assertFalse(FrameRatePolicy.permits120(16_666_667L))

        val upperBounds = listOf(15, 30, 60, 120)
        assertEquals(listOf(30), FrameRatePolicy.supportedFixedTiers(upperBounds, supports60 = false, supports120 = false))
        assertEquals(listOf(30, 60), FrameRatePolicy.supportedFixedTiers(upperBounds, supports60 = true, supports120 = false))
        assertEquals(listOf(30, 60, 120), FrameRatePolicy.supportedFixedTiers(upperBounds, supports60 = true, supports120 = true))
        assertEquals(listOf(30), FrameRatePolicy.supportedFixedTiers(emptyList(), supports60 = false, supports120 = false))
    }

    @Test fun streamQualityTiersMapKeyPercentAndJpegQuality() {
        assertEquals(StreamQualityTier.MEDIUM, StreamControlOptions.defaultQualityTier)
        assertEquals(75, StreamControlOptions.defaultQuality)
        assertEquals(listOf(50, 75, 100), StreamControlOptions.qualityOptions)

        assertEquals(50, StreamQualityTier.LOW.percent)
        assertEquals(50, StreamQualityTier.LOW.jpegQuality)
        assertEquals(75, StreamQualityTier.MEDIUM.percent)
        assertEquals(75, StreamQualityTier.MEDIUM.jpegQuality)
        assertEquals(100, StreamQualityTier.HIGH.percent)
        assertEquals(98, StreamQualityTier.HIGH.jpegQuality)

        assertEquals(StreamQualityTier.LOW, StreamQualityTier.fromKey("low"))
        assertEquals(StreamQualityTier.MEDIUM, StreamQualityTier.fromKey("MEDIUM"))
        assertEquals(StreamQualityTier.HIGH, StreamQualityTier.fromKey("high"))
        assertNull(StreamQualityTier.fromKey("ultra"))

        assertEquals(StreamQualityTier.LOW, StreamQualityTier.fromPercent(40))
        assertEquals(StreamQualityTier.LOW, StreamQualityTier.fromPercent(55))
        assertEquals(StreamQualityTier.MEDIUM, StreamQualityTier.fromPercent(70))
        assertEquals(StreamQualityTier.MEDIUM, StreamQualityTier.fromPercent(80))
        assertEquals(StreamQualityTier.HIGH, StreamQualityTier.fromPercent(90))
        assertEquals(StreamQualityTier.HIGH, StreamQualityTier.fromPercent(100))
    }

    @Test fun videoOverlayThemesAndFiveSizeTiersParseCleanly() {
        assertEquals("capsule", VideoOverlayTheme.CAPSULE.key)
        assertEquals("monitor_hud", VideoOverlayTheme.MONITOR_HUD.key)
        assertEquals("film_line", VideoOverlayTheme.FILM_LINE.key)

        assertEquals(VideoOverlayTheme.CAPSULE, VideoOverlayTheme.fromKey("capsule"))
        assertEquals(VideoOverlayTheme.MONITOR_HUD, VideoOverlayTheme.fromKey("MONITOR_HUD"))
        assertEquals(VideoOverlayTheme.FILM_LINE, VideoOverlayTheme.fromKey("film_line"))
        assertEquals(VideoOverlayTheme.CAPSULE, VideoOverlayTheme.fromKey("unknown"))
        assertEquals(VideoOverlayTheme.CAPSULE, VideoOverlayTheme.fromKey(null))

        assertEquals(
            listOf(15, 30, 50, 75, 100),
            VideoOverlaySizeTier.entries.map { it.percent }
        )
        assertEquals(VideoOverlaySizeTier.XS, VideoOverlaySizeTier.fromKey("xs"))
        assertEquals(VideoOverlaySizeTier.S, VideoOverlaySizeTier.fromKey("S"))
        assertEquals(VideoOverlaySizeTier.M, VideoOverlaySizeTier.fromKey("m"))
        assertEquals(VideoOverlaySizeTier.L, VideoOverlaySizeTier.fromKey("L"))
        assertEquals(VideoOverlaySizeTier.XL, VideoOverlaySizeTier.fromKey("xl"))
        assertNull(VideoOverlaySizeTier.fromKey("xxl"))

        assertEquals(VideoOverlaySizeTier.XS, VideoOverlaySizeTier.fromPercent(10))
        assertEquals(VideoOverlaySizeTier.S, VideoOverlaySizeTier.fromPercent(25))
        assertEquals(VideoOverlaySizeTier.M, VideoOverlaySizeTier.fromPercent(50))
        assertEquals(VideoOverlaySizeTier.L, VideoOverlaySizeTier.fromPercent(72))
        assertEquals(VideoOverlaySizeTier.XL, VideoOverlaySizeTier.fromPercent(95))
    }

    @Test fun webApiQueryParserExtractsQualityTierAndWatermarkTheme() {
        val cmd = WebApiQueryParser.controlCommand(
            mapOf(
                "fps" to "120",
                "qualityTier" to "high",
                "videoOverlay" to "true",
                "videoOverlayTheme" to "monitor_hud",
                "videoOverlaySize" to "50"
            )
        )
        assertEquals(120, cmd.fps)
        assertEquals("high", cmd.qualityTier)
        assertEquals(true, cmd.videoOverlayEnabled)
        assertEquals("monitor_hud", cmd.videoOverlayTheme)
        assertEquals(50, cmd.videoOverlaySize)
    }

    @Test fun webDashboardEnforcesBrutalistFlatZeroRadiusAndUpdatedWatermarkControls() {
        val html = WebDashboardPage.render("v1.0.0 (200)")
        assertTrue(html.contains("<title>全镜直播Pro · LensCast Pro</title>"))
        assertTrue(html.contains("border-radius: 0 !important;"))
        assertTrue(html.contains("120"))
        assertTrue(html.contains("monitor_hud"))
        assertTrue(html.contains("film_line"))
        assertTrue(html.contains("capsule"))
        // Updated watermark naming, ordering (size above style), and 5 fixed size buttons
        assertTrue(html.contains("信息水印"))
        assertTrue(html.contains("水印尺寸"))
        assertTrue(html.contains("水印样式"))
        assertTrue(html.indexOf("水印尺寸") < html.indexOf("水印样式"))
        assertTrue(html.contains("cols-5"))
        assertTrue(html.contains("极小"))
        assertTrue(html.contains("标准"))
        assertTrue(html.contains("极大"))
        // Zero non-zero border-radius declarations anywhere in CSS
        val nonZeroRadius = Regex("""border-radius\s*:\s*(?!\s*0(?:\s|;|!important))[^;]+;""")
        assertFalse("Found non-zero border-radius in WebDashboardPage", nonZeroRadius.containsMatchIn(html))
        // No top brand header bar, no live preview heading, no status pill, no legacy clutter
        assertFalse(html.contains("topbar"))
        assertFalse(html.contains("brand-badge"))
        assertFalse(html.contains("status-pill"))
        assertFalse(html.contains("实时预览"))
        assertFalse(html.contains("Live Preview"))
        assertFalse(html.contains("Send this feedback string back to Codex"))
        assertFalse(html.contains("skin-sunrise"))
        assertFalse(html.contains("unlimitedFps"))
    }

    @Test fun rtspOnlyAcceptsTheOfferedTcpTransport() {
        val udp = "RTP/AVP/UDP;unicast;client_port=5000-5001"
        val tcp = "RTP/AVP/TCP;unicast;interleaved=2-3"
        assertNull(RtspTransport.tcpOffer(udp))
        assertEquals(tcp, RtspTransport.tcpOffer("$udp, $tcp"))
        assertEquals(tcp, RtspTransport.tcpOffer(tcp))
    }

    @Test fun dashboardAndCleanRoutesRemainSeparate() {
        assertEquals(WebHttpRoute.INDEX, WebHttpRoutes.resolve("/"))
        assertEquals(WebHttpRoute.CLEAN_FEED, WebHttpRoutes.resolve("/clean"))
        assertEquals(WebHttpRoute.CLEAN_FEED, WebHttpRoutes.resolve("/clean/"))
        assertEquals(WebHttpRoute.MJPEG, WebHttpRoutes.resolve("/video"))
        assertEquals(WebHttpRoute.MJPEG, WebHttpRoutes.resolve("/video.mjpeg"))
        assertTrue(WebCleanFeedPage.html.contains("<title>LensCast Pro</title>"))
        assertFalse(WebCleanFeedPage.html.contains("/api/control"))
        assertFalse(WebCleanFeedPage.html.contains("<button"))
    }
}
