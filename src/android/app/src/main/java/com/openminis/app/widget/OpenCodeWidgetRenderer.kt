package com.openminis.app.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.openminis.app.data.OpenCodeUsage
import kotlin.math.min

/**
 * [T-widget-opencode-quota] Draws the 1×1 widget bitmap: black rounded tile,
 * three vertical stripes (rolling / week / month) each filled from the bottom
 * as its quota depletes, and the two centred numbers — hours to access and
 * the remaining quota percent. Strictly monochrome (white on black).
 */
object OpenCodeWidgetRenderer {

    fun render(
        usage: OpenCodeUsage?,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        nowMs: Long,
    ): Bitmap {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val short = min(w, h).toFloat()

        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        val radius = short * 0.18f
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, bg)

        val summary = usage?.let { OpenCodeQuotaDisplay.summarize(it, nowMs) }

        // Three vertical stripes: outline + bottom-up fill = quota used.
        val pad = short * 0.10f
        val gap = short * 0.035f
        val left = pad
        val right = w - pad
        val top = pad
        val bottom = h - pad
        val columnWidth = ((right - left) - gap * 2f) / 3f
        val outlineWidth = (density * 1.1f).coerceAtLeast(1f)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x99FFFFFF.toInt()
            strokeWidth = outlineWidth
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x40FFFFFF
        }
        for (i in 0..2) {
            val x = left + i * (columnWidth + gap)
            val used = summary?.usedPercents?.getOrNull(i) ?: 0
            if (used > 0) {
                val fillHeight = (bottom - top) * used.coerceIn(0, 100) / 100f
                canvas.drawRect(
                    x + outlineWidth,
                    bottom - fillHeight,
                    x + columnWidth - outlineWidth,
                    bottom - outlineWidth,
                    fill,
                )
            }
            canvas.drawRect(x, top, x + columnWidth, bottom, outline)
        }

        // Two centred numbers: hours to access (top), remaining percent (bottom).
        val cx = w / 2f
        val maxTextWidth = w * 0.86f
        if (summary == null) {
            drawCentre(canvas, "—", cx, h * 0.60f, maxTextWidth, short * 0.34f, true)
        } else {
            val hoursText = summary.hoursToAccess?.let { "${it}ч" } ?: "—"
            drawCentre(canvas, hoursText, cx, h * 0.47f, maxTextWidth, short * 0.30f, true)
            drawCentre(canvas, "${summary.remainingPercent}%", cx, h * 0.73f, maxTextWidth, short * 0.22f, false)
        }
        return bitmap
    }

    private fun drawCentre(
        canvas: Canvas,
        text: String,
        cx: Float,
        baseline: Float,
        maxWidth: Float,
        fontSize: Float,
        bold: Boolean,
    ) {
        var size = fontSize
        val measure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
        }
        while (measure.measureText(text) > maxWidth && size > 4f) {
            size -= 0.5f
            measure.textSize = size
        }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.14f).coerceAtLeast(1f)
            color = 0xFF000000.toInt()
        }
        val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
            color = 0xFFFFFFFF.toInt()
            isFakeBoldText = bold
        }
        canvas.drawText(text, cx, baseline, halo)
        canvas.drawText(text, cx, baseline, fg)
    }
}
