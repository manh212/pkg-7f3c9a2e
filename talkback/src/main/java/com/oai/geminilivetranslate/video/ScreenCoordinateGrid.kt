package com.oai.geminilivetranslate.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class MissedTapMarker(
    val xNorm: Int,
    val yNorm: Int,
    val createdAt: Long,
)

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

    fun nearbyWithin(px: Int, py: Int, w: Int, h: Int, maxFraction: Double = 0.14): Pair<Int, Int>? {
        val dx = maxOf(left - px, px - right + 1, 0)
        val dy = maxOf(top - py, py - bottom + 1, 0)
        if (dx == 0 && dy == 0) return null
        val normDx = dx.toDouble() / w.coerceAtLeast(1)
        val normDy = dy.toDouble() / h.coerceAtLeast(1)
        if (hypot(normDx, normDy) > maxFraction) return null
        return center(w, h)
    }

    fun distanceToPoint(px: Int, py: Int): Double {
        val dx = maxOf(left - px, px - right + 1, 0).toDouble()
        val dy = maxOf(top - py, py - bottom + 1, 0).toDouble()
        return hypot(dx, dy)
    }
}

object ScreenCoordinateGrid {
    private val MARKS = intArrayOf(100, 200, 300, 400, 500, 600, 700, 800, 900)

    internal fun drawOnto(
        bitmap: Bitmap,
        focus: ButtonBox?,
        display: Pair<Int, Int>,
        missedTap: MissedTapMarker? = null,
    ) {
        if (!bitmap.isMutable) return
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w < 64f || h < 64f) return

        val canvas = Canvas(bitmap)
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 255, 255, 255)
            strokeWidth = maxOf(1f, minOf(w, h) / 640f)
            style = Paint.Style.STROKE
        }
        val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(105, 0, 0, 0)
            strokeWidth = linePaint.strokeWidth + 1.4f
            style = Paint.Style.STROKE
        }
        val labelSize = (minOf(w, h) / 32f).coerceIn(15f, 28f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(245, 255, 255, 140)
            this.textSize = labelSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 0, 0, 0)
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

        val tick = minOf(w, h) * 0.028f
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

            // Top and bottom X labels so mid-screen and lower-screen targets are easy to read.
            val x = (w * ratio - labelW / 2f).coerceIn(2f, w - labelW - 2f)
            val topY = 2f
            canvas.drawRect(x - pad, topY, x + labelW + pad, topY + labelH + 2f, bgPaint)
            canvas.drawText(label, x, topY - fm.ascent + 1f, textPaint)

            val bottomY = (h - labelH - 4f).coerceAtLeast(topY + labelH + 4f)
            canvas.drawRect(x - pad, bottomY, x + labelW + pad, bottomY + labelH + 2f, bgPaint)
            canvas.drawText(label, x, bottomY - fm.ascent + 1f, textPaint)

            // Left and right Y labels so right-side icons and game controls are easy to align.
            val yCenter = (h * ratio).coerceIn(labelH + 6f, h - labelH - 6f)
            val leftX = 4f
            canvas.drawRect(
                leftX - pad,
                yCenter - labelH / 2f,
                leftX + labelW + pad,
                yCenter + labelH / 2f + 2f,
                bgPaint,
            )
            canvas.drawText(label, leftX, yCenter - (fm.ascent + fm.descent) / 2f, textPaint)

            val rightX = (w - labelW - 4f).coerceAtLeast(leftX + labelW + 8f)
            canvas.drawRect(
                rightX - pad,
                yCenter - labelH / 2f,
                rightX + labelW + pad,
                yCenter + labelH / 2f + 2f,
                bgPaint,
            )
            canvas.drawText(label, rightX, yCenter - (fm.ascent + fm.descent) / 2f, textPaint)
        }

        if (focus != null) {
            val center = focus.center(display.first, display.second)
            if (center != null) {
                val (cx, cy) = center
                val left = w * focus.left / display.first
                val right = w * focus.right / display.first
                val top = h * focus.top / display.second
                val bottom = h * focus.bottom / display.second
                linePaint.color = Color.CYAN
                linePaint.strokeWidth = 2f
                canvas.drawRect(left, top, right, bottom, linePaint)
                val label = "$cx,$cy"
                val width = textPaint.measureText(label)
                if (width + 2 * pad < w) {
                    val x = ((left + right - width) / 2f).coerceIn(pad, w - width - pad)
                    val y = if (top > labelH + pad) top - labelH - pad else minOf(bottom + 1f, h - labelH - pad)
                    bgPaint.color = Color.BLACK
                    textPaint.color = Color.CYAN
                    canvas.drawRect(x - pad, y, x + width + pad, y + labelH + pad, bgPaint)
                    canvas.drawText(label, x, y - fm.ascent + 1f, textPaint)
                }
            }
        }

        if (missedTap != null) {
            val mx = (w * missedTap.xNorm.coerceIn(0, 1000) / 1000f).coerceIn(4f, w - 4f)
            val my = (h * missedTap.yNorm.coerceIn(0, 1000) / 1000f).coerceIn(4f, h - 4f)
            val radius = (minOf(w, h) * 0.032f).coerceIn(12f, 24f)
            val missOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(230, 0, 0, 0)
                strokeWidth = 5.5f
                style = Paint.Style.STROKE
            }
            val missPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(245, 255, 64, 64)
                strokeWidth = 3f
                style = Paint.Style.STROKE
            }
            canvas.drawCircle(mx, my, radius, missOutline)
            canvas.drawCircle(mx, my, radius, missPaint)
            canvas.drawLine(mx - radius * 1.4f, my, mx + radius * 1.4f, my, missOutline)
            canvas.drawLine(mx - radius * 1.4f, my, mx + radius * 1.4f, my, missPaint)
            canvas.drawLine(mx, my - radius * 1.4f, mx, my + radius * 1.4f, missOutline)
            canvas.drawLine(mx, my - radius * 1.4f, mx, my + radius * 1.4f, missPaint)

            val missLabel = "MISS ${missedTap.xNorm},${missedTap.yNorm}"
            val labelW = textPaint.measureText(missLabel)
            if (labelW + 2 * pad < w) {
                val lx = (mx - labelW / 2f).coerceIn(pad, w - labelW - pad)
                val ly = if (my - radius - labelH - pad > labelH + 6f) {
                    my - radius - labelH - pad
                } else {
                    (my + radius + pad).coerceAtMost(h - labelH - pad)
                }
                bgPaint.color = Color.argb(220, 140, 0, 0)
                textPaint.color = Color.WHITE
                canvas.drawRect(lx - pad, ly, lx + labelW + pad, ly + labelH + pad, bgPaint)
                canvas.drawText(missLabel, lx, ly - fm.ascent + 1f, textPaint)
            }
        }
    }
}
