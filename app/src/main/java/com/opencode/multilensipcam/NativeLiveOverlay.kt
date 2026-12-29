package com.opencode.multilensipcam

import android.view.View
import com.opencode.multilensipcam.databinding.ActivityMainBinding

object NativeLiveOverlay {
    fun apply(
        binding: ActivityMainBinding,
        showLiveOverlay: Boolean,
        liveStatusLine1Text: String,
        liveStatusLine2Text: String,
        liveStatusLine1Color: Int,
        liveStatusLine2Color: Int
    ) {
        binding.previewScrimView.visibility = if (showLiveOverlay) View.GONE else View.VISIBLE
        binding.bottomInfoCard.visibility = if (showLiveOverlay) View.VISIBLE else View.GONE
        binding.statusText.visibility = View.GONE
        binding.sessionInfoText.visibility = View.GONE
        binding.urlText.visibility = if (showLiveOverlay) View.VISIBLE else View.GONE
        binding.liveStatusCard.visibility = if (showLiveOverlay) View.VISIBLE else View.GONE
        if (!showLiveOverlay) {
            return
        }

        binding.liveStatusLine1Text.text = liveStatusLine1Text
        binding.liveStatusLine2Text.text = liveStatusLine2Text
        binding.liveStatusLine1Text.setTextColor(liveStatusLine1Color)
        binding.liveStatusLine2Text.setTextColor(liveStatusLine2Color)
    }
}
