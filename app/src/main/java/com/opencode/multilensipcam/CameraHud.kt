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
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.opencode.multilensipcam.databinding.ActivityMainBinding
import java.util.Locale
import kotlin.math.abs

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

    data class TrayLayout(
        val vertical: Boolean,
        val reversed: Boolean
    )

    private val amber = 0xFFFF8A1F.toInt()
    private val textPrimary = 0xFFF5F5F7.toInt()
    // Small captions sit over the same translucent camera backdrop as the main labels.
    private val textSecondary = 0xFFDADAE0.toInt()
    private val spinInterpolator = DecelerateInterpolator()

    private var activeTrayKey: String? = null
    private var activeTrayItems: List<ChoiceItem> = emptyList()
    private var activeTrayIndex: Int = -1
    private var activeTrayOnSelect: ((Int) -> Unit)? = null
    private var verticalTray = false
    private var reversedTray = false

    fun setTrayLayout(vertical: Boolean, reversed: Boolean) {
        val layoutChanged = verticalTray != vertical || reversedTray != reversed
        verticalTray = vertical
        reversedTray = reversed
        binding.optionTrayItems.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.optionTrayItems.gravity = Gravity.CENTER
        if (vertical) {
            binding.optionTrayItems.setPadding(dp(8), dp(12), dp(8), dp(12))
        } else {
            binding.optionTrayItems.setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        if (layoutChanged && isOptionTrayOpen()) {
            renderActiveTray()
        }
    }

    fun setVerticalTray(vertical: Boolean) {
        setTrayLayout(vertical = vertical, reversed = reversedTray)
    }

    fun animateOptionTrayFromDelta(startRot: Float) {
        if (abs(startRot) < 0.5f || !isOptionTrayOpen()) return
        val container = binding.optionTrayItems
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            child.animate().cancel()
            child.rotation = startRot
            child.animate()
                .rotation(0f)
                .setDuration(220L)
                .setInterpolator(spinInterpolator)
                .start()
        }
    }

    fun resetOptionTrayRotations() {
        val container = binding.optionTrayItems
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            child.animate().cancel()
            child.rotation = 0f
        }
    }

    fun isOptionTrayOpen(): Boolean = binding.optionTray.visibility == View.VISIBLE

    fun dismiss(): Boolean {
        if (!isOptionTrayOpen() && activeTrayKey == null) return false
        binding.optionTray.visibility = View.GONE
        binding.optionTrayItems.removeAllViews()
        activeTrayKey = null
        activeTrayItems = emptyList()
        activeTrayIndex = -1
        activeTrayOnSelect = null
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

        val liveFormat = "● ${localize("LIVE", "直播中")}  %s"
        if (liveTimer.format != liveFormat) {
            liveTimer.format = liveFormat
        }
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

        activeTrayKey = key
        activeTrayItems = items
        activeTrayIndex = active
        activeTrayOnSelect = onSelect
        renderActiveTray()
        binding.optionTray.visibility = View.VISIBLE
        refreshTrayTriggerHighlights()
    }

    private fun renderActiveTray() {
        val key = activeTrayKey ?: return
        val items = activeTrayItems
        val onSelect = activeTrayOnSelect ?: return
        if (items.isEmpty()) return
        val active = activeTrayIndex

        val context = binding.root.context
        val container = binding.optionTrayItems
        container.removeAllViews()
        container.orientation = if (verticalTray) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

        val displayEntries = orderedTrayEntries(key, items, reversedTray)
        displayEntries.forEach { (originalIndex, item) ->
            val selected = originalIndex == active && item.enabled
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = dp(if (verticalTray) 72 else 64)
                if (verticalTray) {
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                } else {
                    setPadding(dp(14), dp(4), dp(14), dp(2))
                }
                alpha = if (item.enabled) 1f else 0.56f
                isEnabled = item.enabled
                isClickable = item.enabled
                isFocusable = item.enabled
                if (item.enabled) {
                    setOnClickListener {
                        dismiss()
                        if (originalIndex != active) onSelect(originalIndex)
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
                        setTextColor(if (selected) amber else textSecondary)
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
        binding.optionTray.requestLayout()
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

        internal fun trayLayoutForRotation(surfaceRotation: Int): TrayLayout = when (surfaceRotation) {
            Surface.ROTATION_90 -> TrayLayout(vertical = true, reversed = true)
            Surface.ROTATION_270 -> TrayLayout(vertical = true, reversed = false)
            Surface.ROTATION_180 -> TrayLayout(vertical = false, reversed = true)
            else -> TrayLayout(vertical = false, reversed = false)
        }

        internal fun orderedTrayEntries(
            key: String,
            items: List<ChoiceItem>,
            reversed: Boolean
        ): List<IndexedValue<ChoiceItem>> {
            val indexed = items.withIndex().toList()
            val canonical = if (key == TRAY_SIZE) {
                indexed.sortedWith(
                    compareBy<IndexedValue<ChoiceItem>>(
                        { resolutionSortKey(it.value).first },
                        { resolutionSortKey(it.value).second }
                    )
                )
            } else {
                indexed
            }
            return if (reversed) canonical.asReversed() else canonical
        }

        private fun resolutionSortKey(item: ChoiceItem): Pair<Int, Long> {
            parseDimensions(item.subtitle)?.let { (w, h) -> return h to (w.toLong() * h.toLong()) }
            parseDimensions(item.label)?.let { (w, h) -> return h to (w.toLong() * h.toLong()) }
            val normalized = item.label.trim().uppercase(Locale.US)
            val height = when {
                normalized == "8K" -> 4320
                normalized == "4K" -> 2160
                normalized == "2K" -> 1440
                normalized.endsWith("P") -> normalized.dropLast(1).toIntOrNull()
                else -> null
            } ?: Int.MAX_VALUE
            return height to height.toLong()
        }

        private fun parseDimensions(raw: String?): Pair<Int, Int>? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('x', 'X', '×')
            if (parts.size != 2) return null
            val width = parts[0].trim().toIntOrNull() ?: return null
            val height = parts[1].trim().toIntOrNull() ?: return null
            return if (width > 0 && height > 0) width to height else null
        }
    }
}
