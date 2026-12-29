package com.opencode.multilensipcam

import android.graphics.Color
import android.graphics.Typeface
import android.util.Range
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.opencode.multilensipcam.databinding.ActivityMainBinding

class NativePreviewZoom(
    private val binding: ActivityMainBinding,
    private val dp: (Int) -> Int,
    private val select: (Float) -> Unit
) {
    private var range: Range<Float>? = null

    init {
        binding.zoomFineButton.setOnClickListener {
            val expand = binding.zoomFineRow.visibility != View.VISIBLE
            binding.zoomFineRow.visibility = if (expand) View.VISIBLE else View.GONE
            it.isSelected = expand
        }
    }

    fun configure(newRange: Range<Float>?, value: Float?) {
        if (newRange != range) {
            range = newRange
            val row = binding.zoomStops
            row.removeAllViews()
            if (newRange != null) {
                for (stop in PreviewZoom.stops(newRange.lower, newRange.upper)) {
                    val button = TextView(row.context).apply {
                        text = PreviewZoom.label(stop)
                        gravity = Gravity.CENTER
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setBackgroundResource(R.drawable.bg_zoom_stop)
                        isFocusable = true
                        tag = stop
                        setOnClickListener { select(stop) }
                    }
                    row.addView(button, LinearLayout.LayoutParams(dp(52), dp(48)))
                }
            }
        }
        if (value != null) update(value)
    }

    fun show(visible: Boolean) {
        val enabled = visible && binding.zoomStops.childCount > 0
        binding.zoomContainer.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) {
            binding.zoomFineRow.visibility = View.GONE
            binding.zoomFineButton.isSelected = false
        }
    }

    fun update(value: Float) {
        val limits = range ?: return
        binding.zoomSeekBar.progress = NativeControlFormatters.zoomToProgress(limits, value)
        binding.zoomValueText.text = PreviewZoom.label(value)
        val row = binding.zoomStops
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as TextView
            button.isSelected = PreviewZoom.isSelected(button.tag as Float, value)
            button.setTextColor(if (button.isSelected) Color.BLACK else Color.WHITE)
        }
    }
}
