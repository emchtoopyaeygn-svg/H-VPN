package com.maymi.hvpn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

class PowerOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private var state = State.DISCONNECTED
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        animator.start()
    }

    fun setState(next: State) {
        state = next
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (150 * density).toInt()
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val core = 49f * density
        val accent = when (state) {
            State.DISCONNECTED -> 0xFF94A3B8.toInt()
            State.CONNECTING -> 0xFF22D3EE.toInt()
            State.CONNECTED -> 0xFF10B981.toInt()
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * density
        for (index in 0..2) {
            val progress = (phase + index / 3f) % 1f
            val radius = core + (9f + progress * 17f) * density
            paint.alpha = ((1f - progress) * 90).toInt()
            paint.color = accent
            canvas.drawCircle(cx, cy, radius, paint)
        }

        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx - core * 0.28f,
            cy - core * 0.34f,
            core * 1.7f,
            intArrayOf(0xFF344155.toInt(), 0xFF111827.toInt(), 0xFF090D16.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, core, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * density
        paint.color = accent
        paint.alpha = 190
        canvas.drawCircle(cx, cy, core - 1f * density, paint)

        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.color = 0xFFF1F5F9.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 12f * density
        paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        canvas.drawText(
            when (state) {
                State.DISCONNECTED -> "POWER"
                State.CONNECTING -> "CONNECTING"
                State.CONNECTED -> "CONNECTED"
            },
            cx,
            cy + 4f * density,
            paint
        )
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
