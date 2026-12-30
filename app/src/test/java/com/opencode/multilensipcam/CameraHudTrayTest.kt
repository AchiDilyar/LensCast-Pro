package com.opencode.multilensipcam

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraHudTrayTest {

    private val sizeItems = listOf(
        CameraHud.ChoiceItem(label = "4K", subtitle = "3840x2160"),
        CameraHud.ChoiceItem(label = "1080P", subtitle = "1920x1080"),
        CameraHud.ChoiceItem(label = "720P", subtitle = "1280x720")
    )

    private val rateItems = listOf(
        CameraHud.ChoiceItem(label = "30", subtitle = "fps", enabled = true),
        CameraHud.ChoiceItem(label = "60", subtitle = "fps", enabled = true),
        CameraHud.ChoiceItem(label = "120", subtitle = "Unsupported", enabled = false)
    )

    private val qualityItems = listOf(
        CameraHud.ChoiceItem(label = "Low", subtitle = "65%"),
        CameraHud.ChoiceItem(label = "Med", subtitle = "80%"),
        CameraHud.ChoiceItem(label = "High", subtitle = "92%")
    )

    @Test
    fun trayLayoutForAllFourRotationsMatchesParamBarPhysicalPinning() {
        val rot0 = CameraHud.trayLayoutForRotation(Surface.ROTATION_0)
        assertFalse(rot0.vertical)
        assertFalse(rot0.reversed)

        val rot90 = CameraHud.trayLayoutForRotation(Surface.ROTATION_90)
        assertTrue(rot90.vertical)
        assertTrue(rot90.reversed)

        val rot270 = CameraHud.trayLayoutForRotation(Surface.ROTATION_270)
        assertTrue(rot270.vertical)
        assertFalse(rot270.reversed)

        val rot180 = CameraHud.trayLayoutForRotation(Surface.ROTATION_180)
        assertFalse(rot180.vertical)
        assertTrue(rot180.reversed)
    }

    @Test
    fun sizeTrayFollowsPhysicalGlassOrderAndPreservesOriginalIndicesAcrossRotations() {
        // ROTATION_0: horizontal L->R = 720P, 1080P, 4K
        val rot0 = orderedFor(Surface.ROTATION_0, CameraHud.TRAY_SIZE, sizeItems)
        assertEquals(listOf("720P", "1080P", "4K"), rot0.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot0.map { it.index })

        // ROTATION_90: vertical T->B = 4K (settings side), 1080P, 720P (flash side)
        val rot90 = orderedFor(Surface.ROTATION_90, CameraHud.TRAY_SIZE, sizeItems)
        assertEquals(listOf("4K", "1080P", "720P"), rot90.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot90.map { it.index })

        // ROTATION_270: vertical T->B = 720P (flash side), 1080P, 4K (settings side)
        val rot270 = orderedFor(Surface.ROTATION_270, CameraHud.TRAY_SIZE, sizeItems)
        assertEquals(listOf("720P", "1080P", "4K"), rot270.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot270.map { it.index })

        // ROTATION_180: horizontal L->R = 4K (settings side), 1080P, 720P (flash side)
        val rot180 = orderedFor(Surface.ROTATION_180, CameraHud.TRAY_SIZE, sizeItems)
        assertEquals(listOf("4K", "1080P", "720P"), rot180.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot180.map { it.index })
    }

    @Test
    fun rateTrayFollowsPhysicalGlassOrderAndPreservesOriginalIndicesAcrossRotations() {
        val rot0 = orderedFor(Surface.ROTATION_0, CameraHud.TRAY_RATE, rateItems)
        assertEquals(listOf("30", "60", "120"), rot0.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot0.map { it.index })

        val rot90 = orderedFor(Surface.ROTATION_90, CameraHud.TRAY_RATE, rateItems)
        assertEquals(listOf("120", "60", "30"), rot90.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot90.map { it.index })

        val rot270 = orderedFor(Surface.ROTATION_270, CameraHud.TRAY_RATE, rateItems)
        assertEquals(listOf("30", "60", "120"), rot270.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot270.map { it.index })

        val rot180 = orderedFor(Surface.ROTATION_180, CameraHud.TRAY_RATE, rateItems)
        assertEquals(listOf("120", "60", "30"), rot180.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot180.map { it.index })
    }

    @Test
    fun qualityTrayFollowsPhysicalGlassOrderAndPreservesOriginalIndicesAcrossRotations() {
        val rot0 = orderedFor(Surface.ROTATION_0, CameraHud.TRAY_QUALITY, qualityItems)
        assertEquals(listOf("Low", "Med", "High"), rot0.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot0.map { it.index })

        val rot90 = orderedFor(Surface.ROTATION_90, CameraHud.TRAY_QUALITY, qualityItems)
        assertEquals(listOf("High", "Med", "Low"), rot90.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot90.map { it.index })

        val rot270 = orderedFor(Surface.ROTATION_270, CameraHud.TRAY_QUALITY, qualityItems)
        assertEquals(listOf("Low", "Med", "High"), rot270.map { it.value.label })
        assertEquals(listOf(0, 1, 2), rot270.map { it.index })

        val rot180 = orderedFor(Surface.ROTATION_180, CameraHud.TRAY_QUALITY, qualityItems)
        assertEquals(listOf("High", "Med", "Low"), rot180.map { it.value.label })
        assertEquals(listOf(2, 1, 0), rot180.map { it.index })
    }

    @Test
    fun sizeTrayHandlesFallbackLabelsAndCustomDimensions() {
        val fallback = listOf(
            CameraHud.ChoiceItem(label = "1440P", subtitle = null),
            CameraHud.ChoiceItem(label = "4K", subtitle = null),
            CameraHud.ChoiceItem(label = "720P", subtitle = null)
        )
        val rot0 = orderedFor(Surface.ROTATION_0, CameraHud.TRAY_SIZE, fallback)
        assertEquals(listOf("720P", "1440P", "4K"), rot0.map { it.value.label })
        assertEquals(listOf(2, 0, 1), rot0.map { it.index })

        val rot90 = orderedFor(Surface.ROTATION_90, CameraHud.TRAY_SIZE, fallback)
        assertEquals(listOf("4K", "1440P", "720P"), rot90.map { it.value.label })
        assertEquals(listOf(1, 0, 2), rot90.map { it.index })
    }

    private fun orderedFor(
        surfaceRotation: Int,
        key: String,
        items: List<CameraHud.ChoiceItem>
    ): List<IndexedValue<CameraHud.ChoiceItem>> {
        val layout = CameraHud.trayLayoutForRotation(surfaceRotation)
        return CameraHud.orderedTrayEntries(key = key, items = items, reversed = layout.reversed)
    }
}
