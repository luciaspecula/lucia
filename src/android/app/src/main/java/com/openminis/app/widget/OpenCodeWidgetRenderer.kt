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
 * as its quota depletes, and one big number across the whole face — hours to
 * access. Strictly monochrome (white on black). No percent (dropped).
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

        // One number across the whole face: hours to access.
        val text = summary?.hoursToAccess?.let { "${it}ч" } ?: "—"
        drawAcross(canvas, text, w / 2f, h / 2f, w * 0.90f, short * 0.68f)
        return bitmap
    }

    /** Fits [text] into [maxWidth] (starting at [maxFontSize]) and centres it on ([cx], [cy]). */
    private fun drawAcross(canvas: Canvas, text: String, cx: Float, cy: Float, maxWidth: Float, maxFontSize: Float) {
        var size = maxFontSize
        val measure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
        }
        while (measure.measureText(text) > maxWidth && size > 4f) {
            size -= 0.5f
            measure.textSize = size
        }
        val baseline = cy + size * 0.35f
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.10f).coerceAtLeast(1f)
            color = 0xFF000000.toInt()
        }
        val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
            color = 0xFFFFFFFF.toInt()
            isFakeBoldText = true
        }
        canvas.drawText(text, cx, baseline, halo)
        canvas.drawText(text, cx, baseline, fg)
    }
}
