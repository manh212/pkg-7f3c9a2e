package com.oai.geminilivetranslate.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.roundToInt

internal data class ButtonBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun center(w: Int, h: Int): Pair<Int, Int>? {
        if (left < 0 || top < 0 || right > w || bottom > h || right <= left || bottom <= top) return null
        if (right - left > w * 0.95 && bottom - top > h * 0.20) return null
        return ((left + right) * 500.0 / w).roundToInt() to ((top + bottom) * 500.0 / h).roundToInt()
    }

    fun nearbyCenter(px: Int, py: Int, w: Int, h: Int): Pair<Int, Int>? {
        val dx = maxOf(left - px, px - right + 1, 0)
        val dy = maxOf(top - py, py - bottom + 1, 0)
        if (dx == 0 && dy == 0) return null
        if (dx > 0 && dy > 0 || dx > w * 0.04 || dy > h * 0.04) return null
        return center(w, h)
    }
}

object ScreenCoordinateGrid {
    private val MARKS = intArrayOf(100, 200, 300, 400, 500, 600, 700, 800, 900)

    internal fun drawOnto(bitmap: Bitmap, focus: ButtonBox?, display: Pair<Int, Int>) {
        if (!bitmap.isMutable) return
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w < 64f || h < 64f) return

        val canvas = Canvas(bitmap)
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(85, 255, 255, 255)
            strokeWidth = maxOf(1f, minOf(w, h) / 720f)
            style = Paint.Style.STROKE
        }
        val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 0, 0, 0)
            strokeWidth = linePaint.strokeWidth + 1.2f
            style = Paint.Style.STROKE
        }
        val labelSize = (minOf(w, h) / 36f).coerceIn(14f, 26f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 160)
            this.textSize = labelSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(145, 0, 0, 0)
            style = Paint.Style.FILL
        }

        for (mark in MARKS) {
            val ratio = mark / 1000f
            val x = w * ratio
            val y = h * ratio

            canvas.drawLine(x, 0f, x, h, shadowLinePaint)
            canvas.drawLine(x, 0f, x, h, linePaint)
            canvas.drawLine(0f, y, w, y, shadowLinePaint)
            canvas.drawLine(0f, y, w, y, linePaint)
        }

        val tick = minOf(w, h) * 0.025f
        val tickPaints = listOf(shadowLinePaint, linePaint)
        for (mark in 50..950 step 100) {
            val x = w * mark / 1000f
            val y = h * mark / 1000f
            for (paint in tickPaints) {
                canvas.drawLine(x, 0f, x, tick, paint)
                canvas.drawLine(x, h - tick, x, h, paint)
                canvas.drawLine(0f, y, tick, y, paint)
                canvas.drawLine(w - tick, y, w, y, paint)
            }
        }

        val pad = 4f
        val fm = textPaint.fontMetrics
        val labelH = fm.descent - fm.ascent
        for (mark in MARKS) {
            val label = mark.toString()
            val labelW = textPaint.measureText(label)
            val ratio = mark / 1000f

            val x = (w * ratio - labelW / 2f).coerceIn(2f, w - labelW - 2f)
            val topY = 2f
            canvas.drawRect(x - pad, topY, x + labelW + pad, topY + labelH + 2f, bgPaint)
            canvas.drawText(label, x, topY - fm.ascent + 1f, textPaint)

            val yCenter = (h * ratio).coerceIn(labelH + 6f, h - labelH)
            val leftX = 4f
            canvas.drawRect(
                leftX - pad,
                yCenter - labelH / 2f,
                leftX + labelW + pad,
                yCenter + labelH / 2f + 2f,
                bgPaint,
            )
            canvas.drawText(label, leftX, yCenter - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        if (focus == null) return
        val (cx, cy) = focus.center(display.first, display.second) ?: return
        val left = w * focus.left / display.first
        val right = w * focus.right / display.first
        val top = h * focus.top / display.second
        val bottom = h * focus.bottom / display.second
        linePaint.color = Color.CYAN
        linePaint.strokeWidth = 2f
        canvas.drawRect(left, top, right, bottom, linePaint)
        val label = "$cx,$cy"
        val width = textPaint.measureText(label)
        if (width + 2 * pad >= w) return
        val x = ((left + right - width) / 2f).coerceIn(pad, w - width - pad)
        val y = if (top > labelH + pad) top - labelH - pad else minOf(bottom + 1f, h - labelH - pad)
        bgPaint.color = Color.BLACK
        textPaint.color = Color.CYAN
        canvas.drawRect(x - pad, y, x + width + pad, y + labelH + pad, bgPaint)
        canvas.drawText(label, x, y - fm.ascent + 1f, textPaint)
    }
}
