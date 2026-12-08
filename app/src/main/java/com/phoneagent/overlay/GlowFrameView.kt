package com.phoneagent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * The "agent is in control" frame: a crisp line around the screen edge with a soft glow
 * inside it that breathes. Purely visual; touch blocking is done by the window it sits in.
 */
class GlowFrameView(context: Context, private val color: Int, private val cornerRadiusPx: Float) : View(context) {

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = this@GlowFrameView.color
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 18f * density
        color = this@GlowFrameView.color
        maskFilter = BlurMaskFilter(16f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val rect = RectF()
    private var strength = 1f

    private val breathe = ValueAnimator.ofFloat(0.55f, 1f).apply {
        duration = 1200
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener { strength = it.animatedValue as Float; invalidate() }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // BlurMaskFilter needs a software layer
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); breathe.start() }
    override fun onDetachedFromWindow() { breathe.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val inset = line.strokeWidth / 2
        rect.set(inset, inset, width - inset, height - inset)
        glow.alpha = (150 * strength).toInt()
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, glow)
        line.alpha = (200 + 55 * strength).toInt()
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, line)
    }
}
