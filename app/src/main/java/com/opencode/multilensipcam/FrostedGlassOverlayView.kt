package com.opencode.multilensipcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver

/** The UI supplies geometry and draws a single tint. Camera pixels stay on the GPU. */
class FrostedGlassOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private lateinit var preview: AutoFitTextureView
    private lateinit var paramBar: View
    private lateinit var optionTray: View
    private lateinit var manualFocusDock: View
    private lateinit var zoomContainer: View
    private lateinit var zoomDial: ZoomDialView

    private val outline = Path()
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8C101014.toInt() }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22FFFFFF
        strokeWidth = 0.6f * resources.displayMetrics.density
    }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { updatePanes() }

    fun attach(
        previewView: AutoFitTextureView,
        paramBar: View,
        optionTray: View,
        manualFocusDock: View,
        zoomContainer: View,
        zoomDial: ZoomDialView
    ) {
        preview = previewView
        this.paramBar = paramBar
        this.optionTray = optionTray
        this.manualFocusDock = manualFocusDock
        this.zoomContainer = zoomContainer
        this.zoomDial = zoomDial
        if (isAttachedToWindow) {
            zoomDial.onWheelVisibilityChanged = ::updatePanes
            updatePanes()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Rotation may remove and reinsert the viewfinder. Include GONE transitions.
        viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        if (::zoomDial.isInitialized) zoomDial.onWheelVisibilityChanged = ::updatePanes
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        if (::zoomDial.isInitialized) zoomDial.onWheelVisibilityChanged = null
        super.onDetachedFromWindow()
    }

    private fun updatePanes() {
        if (!::preview.isInitialized) return
        val previewW = preview.width
        val previewH = preview.height
        outline.rewind()
        val panes = ArrayList<GlassPane>(4)
        fun add(bounds: RectF, radius: Float) {
            // Winding fill avoids double tint where controls overlap. GL uses preview-local pixels.
            outline.addRoundRect(bounds, radius, radius, Path.Direction.CW)
            if (previewW > 0 && previewH > 0) {
                panes.add(GlassPane(bounds.centerX() - preview.x, bounds.centerY() - preview.y,
                    bounds.width() / 2, bounds.height() / 2, radius))
            }
        }
        fun control(view: View, pill: Boolean = false) {
            if (view.visibility != VISIBLE || view.width == 0 || view.height == 0 || view.alpha <= 0f) return
            val bounds = RectF(view.x, view.y, view.x + view.width, view.y + view.height)
            add(bounds, if (pill) minOf(bounds.width(), bounds.height()) / 2 else 0f)
        }
        control(paramBar)
        control(optionTray)
        control(manualFocusDock, pill = true)
        control(zoomContainer, pill = true)
        val wheel = RectF()
        if (zoomDial.visibility == VISIBLE && zoomDial.getWheelBounds(wheel)) {
            wheel.offset(zoomDial.x, zoomDial.y)
            add(wheel, wheel.width() / 2)
        }
        preview.glassPaneSnapshot = if (previewW > 0 && previewH > 0) {
            GlassPaneSnapshot(previewW, previewH, panes)
        } else {
            GlassPaneSnapshot.EMPTY
        }
        invalidate()
    }

    @Suppress("DEPRECATION")
    override fun onDraw(canvas: Canvas) {
        canvas.save()
        if (Build.VERSION.SDK_INT >= 26) canvas.clipOutPath(outline)
        else canvas.clipPath(outline, Region.Op.DIFFERENCE)
        for (i in 1..2) {
            val x = width * i / 3f
            val y = height * i / 3f
            canvas.drawLine(x, 0f, x, height.toFloat(), grid)
            canvas.drawLine(0f, y, width.toFloat(), y, grid)
        }
        canvas.restore()
        canvas.drawPath(outline, tint)
    }
}
