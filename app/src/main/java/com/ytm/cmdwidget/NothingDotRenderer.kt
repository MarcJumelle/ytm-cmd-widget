package com.ytm.cmdwidget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import kotlin.math.ceil

object NothingDotRenderer {
    private val cache = LruCache<String, Bitmap>(8)

    @Synchronized
    fun getOrRenderDotText(
        text: String,
        textSizePx: Float = 44f,
        colorInt: Int = Color.parseColor("#F5F5F5"),
        maxWidthPx: Int = 560
    ): Bitmap {
        val safeText = text.ifBlank { TrackConstants.DEFAULT_TITLE }
        val key = "$safeText|$textSizePx|$colorInt|$maxWidthPx"
        cache.get(key)?.let { existing ->
            if (!existing.isRecycled) return existing
        }

        val srcPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val ellipsized = TextUtils.ellipsize(
            safeText,
            srcPaint,
            maxWidthPx.toFloat(),
            TextUtils.TruncateAt.END
        ).toString()

        val fm = srcPaint.fontMetrics
        val rawW = ceil(srcPaint.measureText(ellipsized).toDouble()).toInt().coerceIn(24, maxWidthPx)
        val rawH = ceil((fm.bottom - fm.top).toDouble()).toInt().coerceAtLeast(32)
        val baselineY = -fm.top

        val srcBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        val outBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        try {
            Canvas(srcBmp).drawText(ellipsized, 0f, baselineY, srcPaint)

            val pixels = IntArray(rawW * rawH)
            srcBmp.getPixels(pixels, 0, rawW, 0, 0, rawW, rawH)

            val outCanvas = Canvas(outBmp)
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colorInt
                style = Paint.Style.FILL
            }

            // Grille régulière lisible même après réduction dans RemoteViews
            val step = (textSizePx / 8.5f).toInt().coerceIn(5, 6)
            val radius = step * 0.36f

            for (y in 0 until rawH step step) {
                val yEnd = (y + step).coerceAtMost(rawH)
                for (x in 0 until rawW step step) {
                    val xEnd = (x + step).coerceAtMost(rawW)
                    var alphaSum = 0
                    var count = 0
                    for (sy in y until yEnd) {
                        val rowOffset = sy * rawW
                        for (sx in x until xEnd) {
                            alphaSum += (pixels[rowOffset + sx] ushr 24) and 0xFF
                            count++
                        }
                    }
                    if (count > 0 && (alphaSum / count) > 65) {
                        outCanvas.drawCircle(
                            x + (xEnd - x) / 2f,
                            y + (yEnd - y) / 2f,
                            radius,
                            dotPaint
                        )
                    }
                }
            }
        } finally {
            srcBmp.recycle()
        }

        cache.put(key, outBmp)
        return outBmp
    }
}
