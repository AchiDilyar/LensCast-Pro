package com.opencode.multilensipcam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Flagship camera streaming shutter control.
 * Idle: perfectly rotationally symmetric crimson halo + hairline ring + centered radial red gradient disc.
 * Live (isSelected = true): crisp white hairline ring + obsidian core + rounded Live Crimson stop square.
 */
class StreamShutterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var redRadial: RadialGradient? = null
    private var idleGlow: RadialGradient? = null
    private var liveGlow: RadialGradient? = null
    private var cachedGlowRadius = -1f

    private var pressScale = 1f
    private var scaleAnimator: ValueAnimator? = null

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val targetScale = if (isPressed) 0.92f else 1f
        if (targetScale != pressScale) {
            scaleAnimator?.cancel()
            scaleAnimator = ValueAnimator.ofFloat(pressScale, targetScale).apply {
                duration = 110L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    pressScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        scaleAnimator?.cancel()
        scaleAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val halfMin = minOf(width, height) / 2f
        if (halfMin <= 0f) return

        val outerRingR = minOf(halfMin * 0.80f, 36f * dp)
        val discR = (outerRingR - 4.8f * dp).coerceAtLeast(1f)
        val glowR = halfMin
        if (glowR != cachedGlowRadius) {
            cachedGlowRadius = glowR
            redRadial = RadialGradient(
                0f, 0f, discR,
                intArrayOf(0xFFFF6459.toInt(), 0xFFFF3B30.toInt(), 0xFFD41E18.toInt()),
                floatArrayOf(0f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
            idleGlow = RadialGradient(
                0f, 0f, glowR,
                0x4AFF3B30, 0x00FF3B30,
                Shader.TileMode.CLAMP
            )
            liveGlow = RadialGradient(
                0f, 0f, glowR,
                0x3BFF3B30, 0x00FF3B30,
                Shader.TileMode.CLAMP
            )
        }

        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(pressScale, pressScale)

        // Outer ambient halo
        paint.shader = if (isSelected) liveGlow else idleGlow
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(0f, 0f, glowR, paint)
        paint.shader = null

        if (isSelected) {
            // Live state: dark obsidian recess + crisp white hairline ring + crimson stop square
            paint.color = 0xFF141417.toInt()
            canvas.drawCircle(0f, 0f, outerRingR, paint)

            strokePaint.color = 0xFFF5F5F7.toInt()
            strokePaint.strokeWidth = 2.2f * dp
            canvas.drawCircle(0f, 0f, outerRingR - 1.1f * dp, strokePaint)

            paint.color = 0xFFFF3B30.toInt()
            val stopHalf = outerRingR * 0.38f
            val corner = 6f * dp
            canvas.drawRoundRect(-stopHalf, -stopHalf, stopHalf, stopHalf, corner, corner, paint)
        } else {
            // Idle state: obsidian recess + metallic hairline ring + rotationally symmetric red radial disc
            paint.color = 0xFF181617.toInt()
            canvas.drawCircle(0f, 0f, outerRingR, paint)

            strokePaint.color = 0x59FFFFFF
            strokePaint.strokeWidth = 1.6f * dp
            canvas.drawCircle(0f, 0f, outerRingR - 0.8f * dp, strokePaint)

            paint.shader = redRadial
            canvas.drawCircle(0f, 0f, discR, paint)
            paint.shader = null

            strokePaint.color = 0x40FFFFFF
            strokePaint.strokeWidth = 0.8f * dp
            canvas.drawCircle(0f, 0f, discR - 0.4f * dp, strokePaint)
        }

        canvas.restore()
    }
}
