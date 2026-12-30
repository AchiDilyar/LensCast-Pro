package com.opencode.multilensipcam

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi

/**
 * Reliable system-level haptic feedback helper across API 25–34.
 * Prefers hardware Vibrator predefined effects (API 29+) with VibrationAttributes.USAGE_TOUCH (API 33+)
 * and gracefully falls back to short one-shot pulses (API 25–28) or View haptic feedback without
 * crashing on devices lacking a vibrator.
 */
object HapticFeedbackHelper {

    /** Crisp single click for switching zoom stop preset buttons. */
    fun performZoomStopClick(context: Context, view: View? = null) {
        trigger(
            context = context,
            view = view,
            predefinedEffectApi29 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.EFFECT_CLICK
            } else {
                0
            },
            oneShotMs = 14L,
            oneShotAmplitude = 180,
            fallbackViewConstant = HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    /** Subtle crisp tick when rolling the zoom dial across 0.6x / 1x / 3x / 6x detents. */
    fun performZoomDetentTick(context: Context, view: View? = null) {
        trigger(
            context = context,
            view = view,
            predefinedEffectApi29 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.EFFECT_TICK
            } else {
                0
            },
            oneShotMs = 10L,
            oneShotAmplitude = 128,
            fallbackViewConstant = HapticFeedbackConstants.CLOCK_TICK
        )
    }

    /** Distinct crisp boundary click when the zoom dial reaches maximum 10x zoom. */
    fun performZoomMaxStop(context: Context, view: View? = null) {
        trigger(
            context = context,
            view = view,
            predefinedEffectApi29 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.EFFECT_CLICK
            } else {
                0
            },
            oneShotMs = 16L,
            oneShotAmplitude = 210,
            fallbackViewConstant = HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    private fun trigger(
        context: Context,
        view: View?,
        predefinedEffectApi29: Int,
        oneShotMs: Long,
        oneShotAmplitude: Int,
        fallbackViewConstant: Int
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !isSystemHapticEnabled(context)) {
            return
        }
        val vibrated = vibrateSystem(
            context = context,
            predefinedEffectApi29 = predefinedEffectApi29,
            oneShotMs = oneShotMs,
            oneShotAmplitude = oneShotAmplitude
        )
        if (!vibrated) {
            try {
                view?.performHapticFeedback(fallbackViewConstant)
            } catch (_: Throwable) {
                // Best-effort haptic; never crash UI interaction.
            }
        }
    }

    private fun vibrateSystem(
        context: Context,
        predefinedEffectApi29: Int,
        oneShotMs: Long,
        oneShotAmplitude: Int
    ): Boolean {
        return try {
            val vibrator = resolveVibrator(context) ?: return false
            if (!vibrator.hasVibrator()) return false

            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    val effect = buildApi29Effect(vibrator, predefinedEffectApi29, oneShotMs, oneShotAmplitude)
                    val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
                    vibrator.vibrate(effect, attrs)
                }

                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    val effect = buildApi29Effect(vibrator, predefinedEffectApi29, oneShotMs, oneShotAmplitude)
                    vibrator.vibrate(effect)
                }

                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                    val amp = if (vibrator.hasAmplitudeControl()) {
                        oneShotAmplitude.coerceIn(1, 255)
                    } else {
                        VibrationEffect.DEFAULT_AMPLITUDE
                    }
                    vibrator.vibrate(VibrationEffect.createOneShot(oneShotMs, amp))
                }

                else -> {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(oneShotMs)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildApi29Effect(
        vibrator: Vibrator,
        predefinedEffect: Int,
        fallbackMs: Long,
        fallbackAmplitude: Int
    ): VibrationEffect {
        val usePredefined = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            vibrator.areAllEffectsSupported(predefinedEffect) != Vibrator.VIBRATION_EFFECT_SUPPORT_NO
        } else {
            true
        }
        return if (usePredefined) {
            VibrationEffect.createPredefined(predefinedEffect)
        } else {
            val amp = if (vibrator.hasAmplitudeControl()) {
                fallbackAmplitude.coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            VibrationEffect.createOneShot(fallbackMs, amp)
        }
    }

    private fun resolveVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun isSystemHapticEnabled(context: Context): Boolean {
        return try {
            @Suppress("DEPRECATION")
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            ) != 0
        } catch (_: Throwable) {
            true
        }
    }
}
