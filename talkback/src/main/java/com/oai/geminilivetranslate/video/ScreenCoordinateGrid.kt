package com.oai.geminilivetranslate.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

object ScreenCoordinateGrid {
    private val MARKS = intArrayOf(100, 200, 300, 400, 500, 600, 700, 800, 900)

    fun drawOnto(bitmap: Bitmap) {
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
    }
}
