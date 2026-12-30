package com.opencode.multilensipcam

import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.opencode.multilensipcam.databinding.ActivityMainBinding

class CameraHud(
    private val binding: ActivityMainBinding,
    private val dp: (Int) -> Int,
    private val localize: (String, String) -> String
) {
    data class ChoiceItem(
        val label: String,
        val subtitle: String? = null,
        val enabled: Boolean = true
    )

    private val amber = 0xFFFF8A1F.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()
    private val textSecondary = 0xFF9898A0.toInt()
    private val textMuted = 0xFF63636B.toInt()

    private var activeTrayKey: String? = null
    private var verticalTray = false

    fun setVerticalTray(vertical: Boolean) {
        if (verticalTray != vertical) {
            verticalTray = vertical
            dismiss()
        }
        binding.optionTrayItems.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.optionTrayItems.gravity = Gravity.CENTER
        if (vertical) {
            binding.optionTrayItems.setPadding(dp(8), dp(12), dp(8), dp(12))
        } else {
            binding.optionTrayItems.setPadding(dp(10), dp(10), dp(10), dp(10))
        }
    }

    fun isOptionTrayOpen(): Boolean = binding.optionTray.visibility == View.VISIBLE

    fun dismiss(): Boolean {
        if (!isOptionTrayOpen() && activeTrayKey == null) return false
        binding.optionTray.visibility = View.GONE
        binding.optionTrayItems.removeAllViews()
        activeTrayKey = null
        refreshTrayTriggerHighlights()
        return true
    }

    fun update(
        cameraCount: Int,
        size: Size?,
        fps: Int?,
        qualityTier: StreamQualityTier,
        flashAvailable: Boolean,
        torchEnabled: Boolean,
        audioSupported: Boolean,
        audioEnabled: Boolean,
        manualFocusSupported: Boolean,
        focusMode: FocusMode,
        live: Boolean
    ) = with(binding) {
        val action = if (live) localize("Stop Live", "结束直播") else localize("Go Live", "开始直播")
        shutter.isSelected = live
        shutter.contentDescription = action

        if (live && liveTimer.visibility != View.VISIBLE) {
            liveTimer.base = SystemClock.elapsedRealtime()
            liveTimer.visibility = View.VISIBLE
            liveTimer.start()
        } else if (!live) {
            liveTimer.stop()
            liveTimer.visibility = View.GONE
        }

        flipButton.contentDescription = localize("Switch camera", "切换前后摄")
        blackoutButton.contentDescription = localize("Blackout mode", "黑屏省电")
        settingsButton.contentDescription = localize("Settings", "设置")

        flashButton.contentDescription = if (torchEnabled) {
            localize("Turn off flashlight", "关闭补光")
        } else {
            localize("Turn on flashlight", "开启补光")
        }
        flashButton.setImageResource(if (torchEnabled) R.drawable.ic_camera_torch else R.drawable.ic_camera_torch_off)
        flashButton.setColorFilter(if (flashAvailable && torchEnabled) amber else textPrimary)
        enable(flashButton, flashAvailable)

        micButton.contentDescription = if (audioEnabled) {
            localize("Mute microphone", "静音麦克风")
        } else {
            localize("Enable microphone", "开启麦克风")
        }
        micButton.setImageResource(if (audioEnabled) R.drawable.ic_camera_mic else R.drawable.ic_camera_mic_off)
        micButton.setColorFilter(if (audioSupported && audioEnabled) amber else textPrimary)
        enable(micButton, audioSupported)

        flipButton.setColorFilter(textPrimary)
        blackoutButton.setColorFilter(textPrimary)
        settingsButton.setColorFilter(textPrimary)

        enable(flipButton, cameraCount > 1)
        enable(sizeButton, size != null)
        enable(rateButton, size != null)
        enable(qualityButton, size != null)

        val resolution = when (size?.height) {
            null -> "—"
            2160 -> "4K"
            else -> "${size.height}P"
        }
        sizeButton.text = stackedLabel(
            value = resolution,
            caption = localize("Size", "分辨率"),
            highlighted = activeTrayKey == TRAY_SIZE
        )
        rateButton.text = stackedLabel(
            value = fps?.toString() ?: "—",
            caption = localize("Rate", "帧率"),
            highlighted = activeTrayKey == TRAY_RATE
        )

        val qualityName = when (qualityTier) {
            StreamQualityTier.LOW -> localize("Low", "低")
            StreamQualityTier.MEDIUM -> localize("Med", "中")
            StreamQualityTier.HIGH -> localize("High", "高")
        }
        qualityButton.text = stackedLabel(
            value = qualityName,
            caption = localize("Quality", "画质"),
            highlighted = activeTrayKey == TRAY_QUALITY
        )

        val manualActive = manualFocusSupported && focusMode == FocusMode.MANUAL
        manualFocusButton.contentDescription = localize("Manual focus", "手动对焦")
        manualFocusButton.text = stackedLabel(
            value = if (manualActive) "MF" else "AF",
            caption = localize("Focus", "对焦"),
            highlighted = manualActive
        )
        enable(manualFocusButton, manualFocusSupported)
    }

    fun toggleTray(
        key: String,
        items: List<ChoiceItem>,
        active: Int,
        onSelect: (Int) -> Unit
    ) {
        if (items.isEmpty()) return
        if (activeTrayKey == key && isOptionTrayOpen()) {
            dismiss()
            return
        }

        val context = binding.root.context
        val container = binding.optionTrayItems
        container.removeAllViews()
        container.orientation = if (verticalTray) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

        items.forEachIndexed { index, item ->
            val selected = index == active && item.enabled
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = dp(if (verticalTray) 72 else 64)
                if (verticalTray) {
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                } else {
                    setPadding(dp(14), dp(4), dp(14), dp(2))
                }
                alpha = if (item.enabled) 1f else 0.40f
                isEnabled = item.enabled
                isClickable = item.enabled
                isFocusable = item.enabled
                if (item.enabled) {
                    setOnClickListener {
                        dismiss()
                        if (index != active) onSelect(index)
                    }
                }
            }

            cell.addView(
                TextView(context).apply {
                    text = item.label.replace("x", " × ")
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    fontFeatureSettings = "tnum"
                    typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(
                        when {
                            selected -> amber
                            item.enabled -> textPrimary
                            else -> textSecondary
                        }
                    )
                },
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )

            if (!item.subtitle.isNullOrBlank()) {
                cell.addView(
                    TextView(context).apply {
                        text = item.subtitle
                        gravity = Gravity.CENTER
                        maxLines = 1
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        setTextColor(if (selected) amber else textMuted)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(2)
                    }
                )
            }

            // Flat 2dp amber indicator bar for the selected option (no rounded pill/border)
            cell.addView(
                View(context).apply {
                    setBackgroundColor(if (selected) amber else Color.TRANSPARENT)
                },
                LinearLayout.LayoutParams(dp(20), dp(2)).apply {
                    topMargin = dp(5)
                }
            )

            val cellParams = if (verticalTray) {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2)
                    bottomMargin = dp(2)
                }
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            container.addView(cell, cellParams)
        }

        activeTrayKey = key
        binding.optionTray.visibility = View.VISIBLE
        refreshTrayTriggerHighlights()
    }

    private fun refreshTrayTriggerHighlights() {
        recolorTrigger(binding.sizeButton, activeTrayKey == TRAY_SIZE)
        recolorTrigger(binding.rateButton, activeTrayKey == TRAY_RATE)
        recolorTrigger(binding.qualityButton, activeTrayKey == TRAY_QUALITY)
    }

    private fun recolorTrigger(button: TextView, highlighted: Boolean) {
        val raw = button.text?.toString() ?: return
        val split = raw.indexOf('\n')
        if (split <= 0 || split >= raw.lastIndex) return
        button.text = stackedLabel(
            value = raw.substring(0, split),
            caption = raw.substring(split + 1),
            highlighted = highlighted
        )
    }

    private fun enable(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.34f
    }

    private fun stackedLabel(value: String, caption: String, highlighted: Boolean): CharSequence {
        val text = SpannableString("$value\n$caption")
        text.setSpan(
            ForegroundColorSpan(if (highlighted) amber else textPrimary),
            0,
            value.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            RelativeSizeSpan(0.73f),
            value.length + 1,
            text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            ForegroundColorSpan(if (highlighted) amber else textSecondary),
            value.length + 1,
            text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return text
    }

    companion object {
        const val TRAY_SIZE = "size"
        const val TRAY_RATE = "rate"
        const val TRAY_QUALITY = "quality"
    }
}
