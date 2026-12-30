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
 * Idle: perfectly rotationally symmetric warm halo + hairline ring + centered radial Hasselblad Amber disc.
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

    private val amberRadial = RadialGradient(
        0f, 0f, 34f * dp,
        intArrayOf(0xFFFFB342.toInt(), 0xFFFF8C1A.toInt(), 0xFFFF6F08.toInt()),
        floatArrayOf(0f, 0.72f, 1f),
        Shader.TileMode.CLAMP
    )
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
        val glowR = halfMin
        if (glowR != cachedGlowRadius) {
            cachedGlowRadius = glowR
            idleGlow = RadialGradient(
                0f, 0f, glowR,
                0x52FF8A1F, 0x00FF8A1F,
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
            // Idle state: obsidian recess + metallic hairline ring + rotationally symmetric amber radial disc
            paint.color = 0xFF181617.toInt()
            canvas.drawCircle(0f, 0f, outerRingR, paint)

            strokePaint.color = 0x59FFFFFF
            strokePaint.strokeWidth = 1.6f * dp
            canvas.drawCircle(0f, 0f, outerRingR - 0.8f * dp, strokePaint)

            val discR = outerRingR - 4.8f * dp
            paint.shader = amberRadial
            canvas.drawCircle(0f, 0f, discR, paint)
            paint.shader = null

            strokePaint.color = 0x40FFFFFF
            strokePaint.strokeWidth = 0.8f * dp
            canvas.drawCircle(0f, 0f, discR - 0.4f * dp, strokePaint)
        }

        canvas.restore()
    }
}
