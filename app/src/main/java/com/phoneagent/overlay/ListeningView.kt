package com.phoneagent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.phoneagent.R

/**
 * "Call is listening" animation: a mic orb that swells with your voice and rings that ripple
 * outward. Call [setLevel] with the input loudness (0..1) and [start]/[stop] the animation.
 */
class ListeningView(context: Context, private val color: Int) : View(context) {

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = this@ListeningView.color }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@ListeningView.color }
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@ListeningView.color }
    private val mic = ContextCompat.getDrawable(context, R.drawable.ic_mic)!!.mutate().apply { setTint(Color.WHITE) }

    private var phase = 0f          // 0..1, drives the rings
    private var target = 0f         // latest loudness
    private var level = 0f          // smoothed loudness
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            level += (target - level) * 0.25f
            invalidate()
        }
    }

    fun setLevel(value: Float) { target = value.coerceIn(0f, 1f) }
    fun start() { if (!animator.isStarted) animator.start() }
    fun stop() { animator.cancel(); target = 0f; level = 0f; invalidate() }

    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = minOf(width, height) / 2f
        val orbR = maxR * 0.34f
        val density = resources.displayMetrics.density

        // Rings ripple out from the orb; louder input makes them bolder.
        ringPaint.strokeWidth = (1.5f + 2.5f * level) * density
        for (i in 0 until 3) {
            val p = (phase + i / 3f) % 1f
            val r = orbR + (maxR - orbR) * p
            ringPaint.alpha = ((1f - p) * (110 + 120 * level)).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r, ringPaint)
        }
        // Soft glow that follows the voice.
        glowPaint.alpha = (40 + 70 * level).toInt()
        canvas.drawCircle(cx, cy, orbR * (1.15f + 0.45f * level), glowPaint)
        // Orb with the mic.
        val r = orbR * (1f + 0.12f * level)
        canvas.drawCircle(cx, cy, r, orbPaint)
        val m = (r * 0.62f).toInt()
        mic.setBounds((cx - m).toInt(), (cy - m).toInt(), (cx + m).toInt(), (cy + m).toInt())
        mic.draw(canvas)
    }
}
