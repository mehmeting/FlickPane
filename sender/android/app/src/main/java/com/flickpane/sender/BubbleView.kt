package com.flickpane.sender

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * The floating bubble. Draws itself in every state so blurry scaled bitmaps never appear in an
 * overlay: idle mark, rotating progress arc, success check, or error cross.
 *
 * The view is 72 dp square; the painted bubble sits inside an 8 dp transparent rim that carries a
 * simple offset shadow.
 */
class BubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { IDLE, BUSY, SUCCESS, ERROR, DISMISS }

    var mode: Mode = Mode.IDLE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xFF, 0x6B, 0x3D)
        style = Paint.Style.FILL
    }

    private val dismissFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xB3, 0x26, 0x1E)
        style = Paint.Style.FILL
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x13, 0x22, 0x2B)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeJoin = Paint.Join.ROUND
    }

    private val paperStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xFF, 0xF7, 0xF2)
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xFF, 0xF7, 0xF2)
        style = Paint.Style.FILL
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(58, 0x13, 0x22, 0x2B)
        style = Paint.Style.FILL
    }

    private val arcBounds = RectF()
    private val checkPath = Path()
    private var arcRotation = 0f

    init {
        isClickable = true
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val widthF = width.toFloat()
        val heightF = height.toFloat()
        if (widthF <= 0f || heightF <= 0f) return

        val rim = dp(8f)
        val centerX = widthF / 2f
        val centerY = heightF / 2f
        val radius = min(widthF, heightF) / 2f - rim

        canvas.drawCircle(centerX + dp(1.5f), centerY + dp(3f), radius, shadowPaint)
        canvas.drawCircle(centerX, centerY, radius, if (mode == Mode.DISMISS) dismissFillPaint else fillPaint)
        canvas.drawCircle(centerX, centerY, radius, outlinePaint)

        when (mode) {
            Mode.IDLE -> drawIdleGlyph(canvas, centerX, centerY, radius)
            Mode.BUSY -> drawBusyGlyph(canvas, centerX, centerY, radius)
            Mode.SUCCESS -> drawSuccessGlyph(canvas, centerX, centerY, radius)
            Mode.ERROR, Mode.DISMISS -> drawErrorGlyph(canvas, centerX, centerY, radius)
        }
    }

    private fun drawIdleGlyph(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        canvas.drawCircle(centerX, centerY, radius * 0.42f, paperStrokePaint)
        canvas.drawCircle(
            centerX + radius * 0.27f,
            centerY - radius * 0.27f,
            radius * 0.105f,
            paperFillPaint
        )
    }

    private fun drawBusyGlyph(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        val arcRadius = radius * 0.50f
        arcBounds.set(centerX - arcRadius, centerY - arcRadius, centerX + arcRadius, centerY + arcRadius)
        canvas.drawArc(arcBounds, arcRotation, 105f, false, paperStrokePaint)
        arcRotation = (arcRotation + 9f) % 360f
        postInvalidateOnAnimation()
    }

    private fun drawSuccessGlyph(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        checkPath.reset()
        checkPath.moveTo(centerX - radius * 0.34f, centerY + radius * 0.02f)
        checkPath.lineTo(centerX - radius * 0.08f, centerY + radius * 0.28f)
        checkPath.lineTo(centerX + radius * 0.38f, centerY - radius * 0.26f)
        canvas.drawPath(checkPath, paperStrokePaint)
    }

    private fun drawErrorGlyph(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        val offset = radius * 0.27f
        canvas.drawLine(centerX - offset, centerY - offset, centerX + offset, centerY + offset, paperStrokePaint)
        canvas.drawLine(centerX + offset, centerY - offset, centerX - offset, centerY + offset, paperStrokePaint)
    }
}
