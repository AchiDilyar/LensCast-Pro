package com.opencode.multilensipcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ModernVideoOverlayRenderer {
    private var cachedOverlay: CachedOverlay? = null

    @Synchronized
    fun drawOnCanvas(
        canvas: Canvas,
        frameWidth: Int,
        frameHeight: Int,
        timestamp: String,
        status: VideoOverlayStatus
    ) {
        if (!status.enabled || frameWidth <= 0 || frameHeight <= 0) return
        val overlay = getOrRenderOverlay(frameWidth, timestamp, status) ?: return
        val destX = ((frameWidth - overlay.marginX - overlay.width).coerceAtLeast(0)) and 1.inv()
        val destY = overlay.marginY.coerceIn(0, (frameHeight - overlay.height).coerceAtLeast(0)) and 1.inv()
        canvas.drawBitmap(overlay.bitmap, destX.toFloat(), destY.toFloat(), null)
    }

    @Synchronized
    fun blendOntoNv21(
        nv21: ByteArray,
        width: Int,
        height: Int,
        timestamp: String,
        status: VideoOverlayStatus
    ) {
        if (!status.enabled || width <= 0 || height <= 0) return
        val ySize = width * height
        if (nv21.size < ySize + (ySize / 2)) return
        val overlay = getOrRenderOverlay(width, timestamp, status) ?: return

        val destX = ((width - overlay.marginX - overlay.width).coerceAtLeast(0)) and 1.inv()
        val destY = overlay.marginY.coerceIn(0, (height - overlay.height).coerceAtLeast(0)) and 1.inv()
        val copyW = min(overlay.width, width - destX)
        val copyH = min(overlay.height, height - destY)
        if (copyW <= 0 || copyH <= 0) return

        val srcW = overlay.width
        val overlayY = overlay.yPlane
        val overlayU = overlay.uPlane
        val overlayV = overlay.vPlane
        val overlayA = overlay.aPlane

        // Alpha-blend Y (luma) plane strictly inside the overlay bounding box.
        for (row in 0 until copyH) {
            val srcRowBase = row * srcW
            val dstRowBase = (destY + row) * width + destX
            for (col in 0 until copyW) {
                val srcIdx = srcRowBase + col
                val alpha = overlayA[srcIdx].toInt() and 0xFF
                if (alpha == 0) continue
                val dstIdx = dstRowBase + col
                if (alpha == 255) {
                    nv21[dstIdx] = overlayY[srcIdx]
                } else {
                    val invA = 255 - alpha
                    val srcYVal = overlayY[srcIdx].toInt() and 0xFF
                    val dstYVal = nv21[dstIdx].toInt() and 0xFF
                    nv21[dstIdx] = ((srcYVal * alpha + dstYVal * invA + 127) / 255).toByte()
                }
            }
        }

        // Alpha-blend interleaved VU (chroma) plane at 2x2 subsampled cells.
        var row = 0
        while (row < copyH && destY + row < height) {
            val uvRowStart = ySize + ((destY + row) shr 1) * width
            val row0Base = row * srcW
            val hasRow1 = row + 1 < copyH
            val row1Base = if (hasRow1) (row + 1) * srcW else row0Base
            var col = 0
            while (col < copyW && destX + col + 1 < width) {
                val hasCol1 = col + 1 < copyW
                val idx00 = row0Base + col
                val a00 = overlayA[idx00].toInt() and 0xFF
                val a01 = if (hasCol1) overlayA[idx00 + 1].toInt() and 0xFF else 0
                val a10 = if (hasRow1) overlayA[row1Base + col].toInt() and 0xFF else 0
                val a11 = if (hasRow1 && hasCol1) overlayA[row1Base + col + 1].toInt() and 0xFF else 0

                val aSum = a00 + a01 + a10 + a11
                if (aSum > 0) {
                    var uWeighted = (overlayU[idx00].toInt() and 0xFF) * a00
                    var vWeighted = (overlayV[idx00].toInt() and 0xFF) * a00
                    if (a01 > 0) {
                        uWeighted += (overlayU[idx00 + 1].toInt() and 0xFF) * a01
                        vWeighted += (overlayV[idx00 + 1].toInt() and 0xFF) * a01
                    }
                    if (a10 > 0) {
                        uWeighted += (overlayU[row1Base + col].toInt() and 0xFF) * a10
                        vWeighted += (overlayV[row1Base + col].toInt() and 0xFF) * a10
                    }
                    if (a11 > 0) {
                        uWeighted += (overlayU[row1Base + col + 1].toInt() and 0xFF) * a11
                        vWeighted += (overlayV[row1Base + col + 1].toInt() and 0xFF) * a11
                    }
                    val samples = (if (hasRow1) 2 else 1) * (if (hasCol1) 2 else 1)
                    val avgA = (aSum + (samples shr 1)) / samples
                    val srcUVal = uWeighted / aSum
                    val srcVVal = vWeighted / aSum
                    val uvIdx = uvRowStart + destX + col
                    if (uvIdx + 1 < nv21.size) {
                        if (avgA >= 255) {
                            nv21[uvIdx] = srcVVal.toByte()
                            nv21[uvIdx + 1] = srcUVal.toByte()
                        } else {
                            val invA = 255 - avgA
                            val dstVVal = nv21[uvIdx].toInt() and 0xFF
                            val dstUVal = nv21[uvIdx + 1].toInt() and 0xFF
                            nv21[uvIdx] = ((srcVVal * avgA + dstVVal * invA + 127) / 255).toByte()
                            nv21[uvIdx + 1] = ((srcUVal * avgA + dstUVal * invA + 127) / 255).toByte()
                        }
                    }
                }
                col += 2
            }
            row += 2
        }
    }

    private fun getOrRenderOverlay(
        frameWidth: Int,
        timestamp: String,
        status: VideoOverlayStatus
    ): CachedOverlay? {
        val batteryPercent = status.batteryPercent?.coerceIn(0, 100)
        val clampedSize = status.sizePercent.coerceIn(
            VIDEO_OVERLAY_SIZE_MIN_PERCENT,
            VIDEO_OVERLAY_SIZE_MAX_PERCENT
        )
        val key = OverlayBitmapKey(
            timestamp = timestamp,
            batteryPercent = batteryPercent,
            charging = status.charging,
            theme = status.theme,
            sizePercent = clampedSize,
            frameWidth = frameWidth
        )
        val existing = cachedOverlay
        if (existing != null && existing.key == key) {
            return existing
        }

        val marginX = (frameWidth * 0.022f).roundToInt().coerceIn(10, 56)
        val marginY = (frameWidth * 0.018f).roundToInt().coerceIn(10, 48)
        val maxAllowedWidth = (frameWidth - marginX * 2).coerceAtLeast(64).toFloat()
        val normalized = (clampedSize - 1) / 99f
        val baseTextSize = (frameWidth * (0.0125f + normalized * 0.0215f)).coerceIn(13f, 92f)

        val bitmap = when (status.theme) {
            VideoOverlayTheme.CAPSULE -> renderCapsuleBitmap(
                timestamp = timestamp,
                batteryPercent = batteryPercent,
                charging = status.charging,
                baseTextSize = baseTextSize,
                maxWidth = maxAllowedWidth
            )
            VideoOverlayTheme.MONITOR_HUD -> renderMonitorHudBitmap(
                timestamp = timestamp,
                batteryPercent = batteryPercent,
                charging = status.charging,
                baseTextSize = baseTextSize,
                maxWidth = maxAllowedWidth
            )
            VideoOverlayTheme.FILM_LINE -> renderFilmLineBitmap(
                timestamp = timestamp,
                batteryPercent = batteryPercent,
                charging = status.charging,
                baseTextSize = baseTextSize,
                maxWidth = maxAllowedWidth
            )
        } ?: return null

        val rendered = buildCachedOverlay(key, bitmap, marginX, marginY)
        existing?.bitmap?.recycle()
        cachedOverlay = rendered
        return rendered
    }

    private fun renderCapsuleBitmap(
        timestamp: String,
        batteryPercent: Int?,
        charging: Boolean,
        baseTextSize: Float,
        maxWidth: Float
    ): Bitmap? {
        val batteryLabel = batteryPercent?.let { "$it%" } ?: "--%"
        var textSize = baseTextSize
        val textPaint = createSansPaint(textSize, COLOR_TEXT_PRIMARY, medium = true)
        val pctPaint = createSansPaint(textSize * 0.94f, batteryTextColor(batteryPercent, charging), medium = true)

        fun measureTotalWidth(ts: Float): Float {
            textPaint.textSize = ts
            pctPaint.textSize = ts * 0.94f
            val padX = ts * 0.72f
            val dotSpan = ts * 0.42f
            val dotGap = ts * 0.42f
            val tsWidth = textPaint.measureText(timestamp)
            val divGap = ts * 0.46f
            val batW = ts * 1.18f + ts * 0.14f
            val boltW = if (charging) ts * 0.56f else 0f
            val pctGap = ts * 0.28f
            val pctWidth = pctPaint.measureText(batteryLabel)
            return padX * 2f + dotSpan + dotGap + tsWidth + divGap * 2f + 1.5f + batW + boltW + pctGap + pctWidth
        }

        val initialWidth = measureTotalWidth(textSize)
        if (initialWidth > maxWidth) {
            textSize = (textSize * (maxWidth / initialWidth)).coerceAtLeast(10f)
        }
        val totalWidth = measureTotalWidth(textSize)
        val strokeW = max(1f, textSize * 0.048f)
        val padY = textSize * 0.36f
        val pillHeight = textSize + padY * 2f
        val bmpW = ceil(totalWidth + strokeW * 2f).toInt().coerceAtLeast(2)
        val bmpH = ceil(pillHeight + strokeW * 2f).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val pillRect = RectF(strokeW, strokeW, bmpW - strokeW, bmpH - strokeW)
        val radius = pillRect.height() / 2f

        // Frosted obsidian pill fill + crisp 1px border.
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_CAPSULE_BG
        }
        canvas.drawRoundRect(pillRect, radius, radius, fillPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = COLOR_CAPSULE_BORDER
        }
        canvas.drawRoundRect(pillRect, radius, radius, borderPaint)

        val centerY = pillRect.centerY()
        var cursorX = pillRect.left + textSize * 0.72f

        // Hasselblad Amber indicator dot with subtle halo.
        val dotRadius = textSize * 0.20f
        val dotCenterX = cursorX + dotRadius
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_AMBER_HALO
        }
        canvas.drawCircle(dotCenterX, centerY, dotRadius * 1.85f, haloPaint)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_AMBER
        }
        canvas.drawCircle(dotCenterX, centerY, dotRadius, dotPaint)
        cursorX += textSize * 0.42f + textSize * 0.42f

        // Clean sans-serif timestamp (tabular numerals).
        val tsBaseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(timestamp, cursorX, tsBaseline, textPaint)
        cursorX += textPaint.measureText(timestamp) + textSize * 0.46f

        // Subtle hairline divider.
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, textSize * 0.045f)
            color = COLOR_DIVIDER
        }
        val divHalfH = textSize * 0.38f
        canvas.drawLine(cursorX, centerY - divHalfH, cursorX, centerY + divHalfH, dividerPaint)
        cursorX += textSize * 0.46f

        // Sleek vector battery icon.
        val batBodyW = textSize * 1.16f
        val batBodyH = textSize * 0.60f
        drawVectorBatteryIcon(
            canvas = canvas,
            left = cursorX,
            centerY = centerY,
            bodyWidth = batBodyW,
            bodyHeight = batBodyH,
            batteryPercent = batteryPercent,
            charging = charging
        )
        cursorX += batBodyW + textSize * 0.16f

        if (charging) {
            cursorX += textSize * 0.12f
            drawChargingBolt(
                canvas = canvas,
                centerX = cursorX + textSize * 0.18f,
                centerY = centerY,
                height = textSize * 0.66f,
                color = COLOR_AMBER,
                withShadow = false
            )
            cursorX += textSize * 0.44f
        }

        cursorX += textSize * 0.28f
        val pctBaseline = centerY - (pctPaint.descent() + pctPaint.ascent()) / 2f
        canvas.drawText(batteryLabel, cursorX, pctBaseline, pctPaint)

        return bitmap
    }

    private fun renderMonitorHudBitmap(
        timestamp: String,
        batteryPercent: Int?,
        charging: Boolean,
        baseTextSize: Float,
        maxWidth: Float
    ): Bitmap? {
        val hasSpace = timestamp.contains(' ')
        val datePart = if (hasSpace) timestamp.substringBefore(' ') else ""
        val timePart = if (hasSpace) timestamp.substringAfter(' ') else timestamp
        val batteryLabel = batteryPercent?.let { "$it%" } ?: "--%"

        var textSize = baseTextSize
        val recPaint = createSansPaint(textSize * 0.74f, COLOR_LIVE_RED, bold = true).apply {
            letterSpacing = 0.08f
        }
        val timePaint = createMonoPaint(textSize * 1.02f, COLOR_TEXT_PRIMARY, bold = true)
        val datePaint = createMonoPaint(textSize * 0.78f, COLOR_TEXT_SECONDARY, bold = false)
        val pctPaint = createMonoPaint(textSize * 0.84f, batteryTextColor(batteryPercent, charging), bold = true)

        fun measureTotalWidth(ts: Float): Float {
            recPaint.textSize = ts * 0.74f
            timePaint.textSize = ts * 1.02f
            datePaint.textSize = ts * 0.78f
            pctPaint.textSize = ts * 0.84f
            val padX = ts * 0.64f
            val recBlock = ts * 0.42f + ts * 0.24f + recPaint.measureText("REC")
            val divSpan = ts * 0.86f
            val dateSpan = if (datePart.isNotEmpty()) ts * 0.42f + datePaint.measureText(datePart) else 0f
            val timeBlock = timePaint.measureText(timePart) + dateSpan
            val barW = ts * 1.48f
            val boltW = if (charging) ts * 0.52f else 0f
            val batBlock = barW + boltW + ts * 0.30f + pctPaint.measureText(batteryLabel)
            return padX * 2f + recBlock + divSpan + timeBlock + divSpan + batBlock
        }

        val initialWidth = measureTotalWidth(textSize)
        if (initialWidth > maxWidth) {
            textSize = (textSize * (maxWidth / initialWidth)).coerceAtLeast(10f)
        }
        val totalWidth = measureTotalWidth(textSize)
        val strokeW = max(1f, textSize * 0.048f)
        val padY = textSize * 0.34f
        val plateHeight = textSize * 1.05f + padY * 2f
        val bmpW = ceil(totalWidth + strokeW * 2f).toInt().coerceAtLeast(2)
        val bmpH = ceil(plateHeight + strokeW * 2f).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val plateRect = RectF(strokeW, strokeW, bmpW - strokeW, bmpH - strokeW)
        val cornerR = textSize * 0.18f

        // Broadcast viewfinder matte glass background + precision hairline frame.
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_HUD_BG
        }
        canvas.drawRoundRect(plateRect, cornerR, cornerR, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = COLOR_HUD_BORDER
        }
        canvas.drawRoundRect(plateRect, cornerR, cornerR, borderPaint)

        // Signature viewfinder L-corner brackets.
        val tickLen = textSize * 0.30f
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.3f, textSize * 0.06f)
            strokeCap = Paint.Cap.SQUARE
            color = COLOR_HUD_BRACKET
        }
        drawCornerBrackets(canvas, plateRect, tickLen, tickPaint)

        val centerY = plateRect.centerY()
        var cursorX = plateRect.left + textSize * 0.64f

        // Live Red REC dot + REC label.
        val dotR = textSize * 0.20f
        val dotCx = cursorX + dotR
        val redHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_LIVE_RED_HALO
        }
        canvas.drawCircle(dotCx, centerY, dotR * 1.85f, redHalo)
        val redDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_LIVE_RED
        }
        canvas.drawCircle(dotCx, centerY, dotR, redDot)
        cursorX += textSize * 0.42f + textSize * 0.24f

        val recBaseline = centerY - (recPaint.descent() + recPaint.ascent()) / 2f
        canvas.drawText("REC", cursorX, recBaseline, recPaint)
        cursorX += recPaint.measureText("REC") + textSize * 0.43f

        // First vertical divider.
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, textSize * 0.045f)
            color = COLOR_DIVIDER
        }
        val divHalfH = textSize * 0.42f
        canvas.drawLine(cursorX, centerY - divHalfH, cursorX, centerY + divHalfH, dividerPaint)
        cursorX += textSize * 0.43f

        // Tabular monospace timecode + date.
        val timeBaseline = centerY - (timePaint.descent() + timePaint.ascent()) / 2f
        canvas.drawText(timePart, cursorX, timeBaseline, timePaint)
        cursorX += timePaint.measureText(timePart)

        if (datePart.isNotEmpty()) {
            cursorX += textSize * 0.42f
            val dateBaseline = centerY - (datePaint.descent() + datePaint.ascent()) / 2f
            canvas.drawText(datePart, cursorX, dateBaseline, datePaint)
            cursorX += datePaint.measureText(datePart)
        }

        // Second vertical divider.
        cursorX += textSize * 0.43f
        canvas.drawLine(cursorX, centerY - divHalfH, cursorX, centerY + divHalfH, dividerPaint)
        cursorX += textSize * 0.43f

        // Broadcast horizontal battery bar + optional charging bolt + percentage.
        val barW = textSize * 1.48f
        val barH = max(4f, textSize * 0.30f)
        val barRect = RectF(cursorX, centerY - barH / 2f, cursorX + barW, centerY + barH / 2f)
        val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_HUD_BAR_TRACK
        }
        canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, barTrackPaint)

        val levelFraction = ((batteryPercent ?: 0).coerceIn(0, 100)) / 100f
        if (levelFraction > 0f) {
            val fillW = max(barH, barW * levelFraction).coerceAtMost(barW)
            val fillRect = RectF(barRect.left, barRect.top, barRect.left + fillW, barRect.bottom)
            val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = batteryFillColor(batteryPercent, charging)
            }
            canvas.drawRoundRect(fillRect, barH / 2f, barH / 2f, barFillPaint)
        }
        cursorX += barW

        if (charging) {
            cursorX += textSize * 0.12f
            drawChargingBolt(
                canvas = canvas,
                centerX = cursorX + textSize * 0.16f,
                centerY = centerY,
                height = textSize * 0.62f,
                color = COLOR_AMBER,
                withShadow = false
            )
            cursorX += textSize * 0.40f
        }

        cursorX += textSize * 0.30f
        val pctBaseline = centerY - (pctPaint.descent() + pctPaint.ascent()) / 2f
        canvas.drawText(batteryLabel, cursorX, pctBaseline, pctPaint)

        return bitmap
    }

    private fun renderFilmLineBitmap(
        timestamp: String,
        batteryPercent: Int?,
        charging: Boolean,
        baseTextSize: Float,
        maxWidth: Float
    ): Bitmap? {
        val batteryLabel = batteryPercent?.let { "$it%" } ?: "--%"
        var textSize = baseTextSize
        val textPaint = createSansPaint(textSize, COLOR_FILM_WHITE, medium = true)
        val dotPaint = createSansPaint(textSize, COLOR_AMBER, bold = true)
        val pctPaint = createSansPaint(textSize * 0.94f, batteryTextColor(batteryPercent, charging, filmMode = true), medium = false)

        fun measureTotalWidth(ts: Float): Float {
            textPaint.textSize = ts
            dotPaint.textSize = ts
            pctPaint.textSize = ts * 0.94f
            val shadowPad = ts * 0.34f
            val barW = max(2.5f, ts * 0.13f)
            val barGap = ts * 0.44f
            val tsW = textPaint.measureText(timestamp)
            val sepW = ts * 0.34f * 2f + dotPaint.measureText("·")
            val boltW = if (charging) ts * 0.48f else 0f
            val pctW = pctPaint.measureText(batteryLabel)
            return shadowPad * 2f + barW + barGap + tsW + sepW + boltW + pctW
        }

        val initialWidth = measureTotalWidth(textSize)
        if (initialWidth > maxWidth) {
            textSize = (textSize * (maxWidth / initialWidth)).coerceAtLeast(10f)
        }
        val totalWidth = measureTotalWidth(textSize)
        val shadowPad = textSize * 0.34f
        val shadowRadius = max(2.5f, textSize * 0.22f)
        val shadowDy = max(1f, textSize * 0.08f)

        textPaint.setShadowLayer(shadowRadius, 0f, shadowDy, COLOR_DROP_SHADOW)
        dotPaint.setShadowLayer(shadowRadius, 0f, shadowDy, COLOR_DROP_SHADOW)
        pctPaint.setShadowLayer(shadowRadius, 0f, shadowDy, COLOR_DROP_SHADOW)

        val contentHeight = textSize * 1.15f
        val bmpW = ceil(totalWidth).toInt().coerceAtLeast(2)
        val bmpH = ceil(contentHeight + shadowPad * 2f).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val centerY = bmpH / 2f
        var cursorX = shadowPad

        // Ultra-clean thin Hasselblad Amber vertical accent bar.
        val barW = max(2.5f, textSize * 0.13f)
        val barH = textSize * 1.02f
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_AMBER
            setShadowLayer(shadowRadius, 0f, shadowDy, COLOR_DROP_SHADOW)
        }
        val barRect = RectF(cursorX, centerY - barH / 2f, cursorX + barW, centerY + barH / 2f)
        canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, barPaint)
        cursorX += barW + textSize * 0.44f

        // Crisp white typography with soft drop shadow.
        val tsBaseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(timestamp, cursorX, tsBaseline, textPaint)
        cursorX += textPaint.measureText(timestamp) + textSize * 0.34f

        val dotBaseline = centerY - (dotPaint.descent() + dotPaint.ascent()) / 2f
        canvas.drawText("·", cursorX, dotBaseline, dotPaint)
        cursorX += dotPaint.measureText("·") + textSize * 0.34f

        if (charging) {
            drawChargingBolt(
                canvas = canvas,
                centerX = cursorX + textSize * 0.18f,
                centerY = centerY,
                height = textSize * 0.64f,
                color = COLOR_AMBER,
                withShadow = true
            )
            cursorX += textSize * 0.48f
        }

        val pctBaseline = centerY - (pctPaint.descent() + pctPaint.ascent()) / 2f
        canvas.drawText(batteryLabel, cursorX, pctBaseline, pctPaint)

        return bitmap
    }

    private fun drawVectorBatteryIcon(
        canvas: Canvas,
        left: Float,
        centerY: Float,
        bodyWidth: Float,
        bodyHeight: Float,
        batteryPercent: Int?,
        charging: Boolean
    ) {
        val strokeW = max(1.2f, bodyHeight * 0.11f)
        val top = centerY - bodyHeight / 2f
        val bodyRect = RectF(left, top, left + bodyWidth, top + bodyHeight)
        val cornerR = bodyHeight * 0.26f

        val outlineColor = if (!charging && batteryPercent != null && batteryPercent <= 20) {
            COLOR_LIVE_RED
        } else {
            COLOR_BATTERY_OUTLINE
        }
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = outlineColor
        }
        canvas.drawRoundRect(bodyRect, cornerR, cornerR, outlinePaint)

        // Positive terminal nub on right edge.
        val nubW = max(1.6f, bodyHeight * 0.15f)
        val nubH = bodyHeight * 0.42f
        val nubRect = RectF(
            bodyRect.right + strokeW * 0.6f,
            centerY - nubH / 2f,
            bodyRect.right + strokeW * 0.6f + nubW,
            centerY + nubH / 2f
        )
        val nubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = outlineColor
        }
        canvas.drawRoundRect(nubRect, nubW * 0.5f, nubW * 0.5f, nubPaint)

        // Inner charge level bar.
        val inset = strokeW * 1.65f
        val innerMaxW = (bodyWidth - inset * 2f).coerceAtLeast(1f)
        val innerH = (bodyHeight - inset * 2f).coerceAtLeast(1f)
        val fraction = ((batteryPercent ?: 0).coerceIn(0, 100)) / 100f
        if (fraction > 0f) {
            val fillW = max(innerH * 0.5f, innerMaxW * fraction).coerceAtMost(innerMaxW)
            val fillRect = RectF(
                bodyRect.left + inset,
                bodyRect.top + inset,
                bodyRect.left + inset + fillW,
                bodyRect.bottom - inset
            )
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = batteryFillColor(batteryPercent, charging)
            }
            val innerR = (cornerR - inset * 0.6f).coerceAtLeast(1f)
            canvas.drawRoundRect(fillRect, innerR, innerR, fillPaint)
        }
    }

    private fun drawChargingBolt(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        height: Float,
        color: Int,
        withShadow: Boolean
    ) {
        val halfH = height / 2f
        val halfW = height * 0.34f
        val path = Path().apply {
            moveTo(centerX + halfW * 0.25f, centerY - halfH)
            lineTo(centerX - halfW, centerY + halfH * 0.08f)
            lineTo(centerX - halfW * 0.08f, centerY + halfH * 0.08f)
            lineTo(centerX - halfW * 0.25f, centerY + halfH)
            lineTo(centerX + halfW, centerY - halfH * 0.08f)
            lineTo(centerX + halfW * 0.08f, centerY - halfH * 0.08f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
            if (withShadow) {
                setShadowLayer(max(2f, height * 0.25f), 0f, max(1f, height * 0.1f), COLOR_DROP_SHADOW)
            }
        }
        canvas.drawPath(path, paint)
    }

    private fun drawCornerBrackets(
        canvas: Canvas,
        rect: RectF,
        len: Float,
        paint: Paint
    ) {
        val l = rect.left
        val t = rect.top
        val r = rect.right
        val b = rect.bottom
        // Top-left
        canvas.drawLine(l, t, l + len, t, paint)
        canvas.drawLine(l, t, l, t + len, paint)
        // Top-right
        canvas.drawLine(r - len, t, r, t, paint)
        canvas.drawLine(r, t, r, t + len, paint)
        // Bottom-left
        canvas.drawLine(l, b, l + len, b, paint)
        canvas.drawLine(l, b - len, l, b, paint)
        // Bottom-right
        canvas.drawLine(r - len, b, r, b, paint)
        canvas.drawLine(r, b - len, r, b, paint)
    }

    private fun createSansPaint(
        textSize: Float,
        color: Int,
        medium: Boolean = false,
        bold: Boolean = false
    ): Paint {
        val typeface = when {
            bold -> Typeface.create("sans-serif", Typeface.BOLD)
            medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else -> Typeface.create("sans-serif", Typeface.NORMAL)
        }
        return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.textSize = textSize
            this.color = color
            this.typeface = typeface
            this.fontFeatureSettings = "tnum"
        }
    }

    private fun createMonoPaint(
        textSize: Float,
        color: Int,
        bold: Boolean
    ): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.textSize = textSize
            this.color = color
            this.typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
            this.fontFeatureSettings = "tnum"
        }
    }

    private fun batteryFillColor(batteryPercent: Int?, charging: Boolean): Int {
        return when {
            charging -> COLOR_AMBER
            batteryPercent != null && batteryPercent <= 20 -> COLOR_LIVE_RED
            else -> COLOR_TEXT_PRIMARY
        }
    }

    private fun batteryTextColor(
        batteryPercent: Int?,
        charging: Boolean,
        filmMode: Boolean = false
    ): Int {
        return when {
            charging -> COLOR_AMBER
            batteryPercent != null && batteryPercent <= 20 -> COLOR_LIVE_RED_SOFT
            filmMode -> COLOR_FILM_WHITE
            else -> COLOR_TEXT_SUBTLE
        }
    }

    private fun buildCachedOverlay(
        key: OverlayBitmapKey,
        bitmap: Bitmap,
        marginX: Int,
        marginY: Int
    ): CachedOverlay {
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val yPlane = ByteArray(count)
        val uPlane = ByteArray(count)
        val vPlane = ByteArray(count)
        val aPlane = ByteArray(count)

        for (i in 0 until count) {
            val argb = pixels[i]
            val a = (argb ushr 24) and 0xFF
            aPlane[i] = a.toByte()
            if (a == 0) continue
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            // Full-range BT.601 RGB -> YCbCr matching Android YuvImage NV21 convention.
            val y = ((77 * r + 150 * g + 29 * b + 128) shr 8).coerceIn(0, 255)
            val u = (((-43 * r - 85 * g + 128 * b + 128) shr 8) + 128).coerceIn(0, 255)
            val v = (((128 * r - 107 * g - 21 * b + 128) shr 8) + 128).coerceIn(0, 255)
            yPlane[i] = y.toByte()
            uPlane[i] = u.toByte()
            vPlane[i] = v.toByte()
        }

        return CachedOverlay(
            key = key,
            bitmap = bitmap,
            yPlane = yPlane,
            uPlane = uPlane,
            vPlane = vPlane,
            aPlane = aPlane,
            width = w,
            height = h,
            marginX = marginX,
            marginY = marginY
        )
    }

    private data class OverlayBitmapKey(
        val timestamp: String,
        val batteryPercent: Int?,
        val charging: Boolean,
        val theme: VideoOverlayTheme,
        val sizePercent: Int,
        val frameWidth: Int
    )

    private class CachedOverlay(
        val key: OverlayBitmapKey,
        val bitmap: Bitmap,
        val yPlane: ByteArray,
        val uPlane: ByteArray,
        val vPlane: ByteArray,
        val aPlane: ByteArray,
        val width: Int,
        val height: Int,
        val marginX: Int,
        val marginY: Int
    )

    private companion object {
        const val COLOR_AMBER = 0xFFFF8A1F.toInt()
        const val COLOR_AMBER_HALO = 0x45FF8A1F
        const val COLOR_LIVE_RED = 0xFFFF3B30.toInt()
        const val COLOR_LIVE_RED_SOFT = 0xFFFF6961.toInt()
        const val COLOR_LIVE_RED_HALO = 0x48FF3B30
        const val COLOR_CAPSULE_BG = 0xB8121215.toInt()
        const val COLOR_CAPSULE_BORDER = 0x38FFFFFF
        const val COLOR_HUD_BG = 0xB80B0B0E.toInt()
        const val COLOR_HUD_BORDER = 0x2CFFFFFF
        const val COLOR_HUD_BRACKET = 0x68FFFFFF
        const val COLOR_HUD_BAR_TRACK = 0x30FFFFFF
        const val COLOR_DIVIDER = 0x34FFFFFF
        const val COLOR_BATTERY_OUTLINE = 0xD8F5F5F7.toInt()
        const val COLOR_TEXT_PRIMARY = 0xFFF5F5F7.toInt()
        const val COLOR_TEXT_SUBTLE = 0xE0E5E5EA.toInt()
        const val COLOR_TEXT_SECONDARY = 0xFFA2A6B2.toInt()
        const val COLOR_FILM_WHITE = 0xFFF8F8FA.toInt()
        const val COLOR_DROP_SHADOW = 0xCC000000.toInt()
    }
}
