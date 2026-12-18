package com.ytm.cmdwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.ceil

object DotMatrixRenderer {

    // Grille 5x7 nette (1 = point allumé, 0 = éteint)
    private val FONT_5X7: Map<Char, Array<String>> = mapOf(
        'A' to arrayOf("01110", "10001", "10001", "11111", "10001", "10001", "10001"),
        'B' to arrayOf("11110", "10001", "10001", "11110", "10001", "10001", "11110"),
        'C' to arrayOf("01110", "10001", "10000", "10000", "10000", "10001", "01110"),
        'D' to arrayOf("11100", "10010", "10001", "10001", "10001", "10010", "11100"),
        'E' to arrayOf("11111", "10000", "10000", "11110", "10000", "10000", "11111"),
        'F' to arrayOf("11111", "10000", "10000", "11110", "10000", "10000", "10000"),
        'G' to arrayOf("01110", "10001", "10000", "10111", "10001", "10001", "01110"),
        'H' to arrayOf("10001", "10001", "10001", "11111", "10001", "10001", "10001"),
        'I' to arrayOf("01110", "00100", "00100", "00100", "00100", "00100", "01110"),
        'J' to arrayOf("00111", "00010", "00010", "00010", "10010", "10010", "01100"),
        'K' to arrayOf("10001", "10010", "10100", "11000", "10100", "10010", "10001"),
        'L' to arrayOf("10000", "10000", "10000", "10000", "10000", "10000", "11111"),
        'M' to arrayOf("10001", "11011", "10101", "10101", "10001", "10001", "10001"),
        'N' to arrayOf("10001", "11001", "10101", "10011", "10001", "10001", "10001"),
        'O' to arrayOf("01110", "10001", "10001", "10001", "10001", "10001", "01110"),
        'P' to arrayOf("11110", "10001", "10001", "11110", "10000", "10000", "10000"),
        'Q' to arrayOf("01110", "10001", "10001", "10001", "10101", "10010", "01101"),
        'R' to arrayOf("11110", "10001", "10001", "11110", "10100", "10010", "10001"),
        'S' to arrayOf("01111", "10000", "10000", "01110", "00001", "00001", "11110"),
        'T' to arrayOf("11111", "00100", "00100", "00100", "00100", "00100", "00100"),
        'U' to arrayOf("10001", "10001", "10001", "10001", "10001", "10001", "01110"),
        'V' to arrayOf("10001", "10001", "10001", "10001", "10001", "01010", "00100"),
        'W' to arrayOf("10001", "10001", "10001", "10101", "10101", "11011", "10001"),
        'X' to arrayOf("10001", "10001", "01010", "00100", "01010", "10001", "10001"),
        'Y' to arrayOf("10001", "10001", "01010", "00100", "00100", "00100", "00100"),
        'Z' to arrayOf("11111", "00001", "00010", "00100", "01000", "10000", "11111"),
        '0' to arrayOf("01110", "10011", "10101", "10101", "11001", "10001", "01110"),
        '1' to arrayOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
        '2' to arrayOf("01110", "10001", "00001", "00110", "01000", "10000", "11111"),
        '3' to arrayOf("11110", "00001", "00001", "01110", "00001", "00001", "11110"),
        '4' to arrayOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
        '5' to arrayOf("11111", "10000", "10000", "11110", "00001", "00001", "11110"),
        '6' to arrayOf("01110", "10000", "10000", "11110", "10001", "10001", "01110"),
        '7' to arrayOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
        '8' to arrayOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
        '9' to arrayOf("01110", "10001", "10001", "01111", "00001", "00001", "01110"),
        '-' to arrayOf("00000", "00000", "00000", "11111", "00000", "00000", "00000"),
        '.' to arrayOf("00000", "00000", "00000", "00000", "00000", "01100", "01100"),
        '\'' to arrayOf("00100", "00100", "01000", "00000", "00000", "00000", "00000"),
        ' ' to arrayOf("00000", "00000", "00000", "00000", "00000", "00000", "00000")
    )

    /**
     * Rend un texte dot-matrix ultra net, aligné sur des pixels entiers.
     */
    fun renderTitleBitmap(
        context: Context,
        rawText: String,
        maxWidthDp: Float,
        textColor: Int,
        offDotColor: Int = 0x00000000
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val text = rawText.uppercase().trim().ifEmpty { " " }

        // Dimensions entières en pixels pour éviter tout flou de sous-pixel
        val maxWidthPx = (maxWidthDp * density).toInt().coerceAtLeast(1)
        val dotPx = ceil(density * 1.15f).toInt().coerceAtLeast(2)
        val gapPx = ceil(density * 0.55f).toInt().coerceAtLeast(1)
        val cellPx = dotPx + gapPx
        val charCols = 5
        val charRows = 7
        val charSpacingPx = dotPx + gapPx * 2

        val singleCharWidthPx = charCols * cellPx - gapPx
        val totalTextWidthPx = text.length * (singleCharWidthPx + charSpacingPx) - charSpacingPx
        val heightPx = charRows * cellPx - gapPx

        // Tronque proprement avec ".." si le titre dépasse la largeur dispo
        val visibleText = if (totalTextWidthPx <= maxWidthPx) {
            text
        } else {
            val fitCount = ((maxWidthPx + charSpacingPx) / (singleCharWidthPx + charSpacingPx))
                .coerceAtLeast(2)
            text.take(fitCount - 1) + "."
        }

        val finalWidthPx = (visibleText.length * (singleCharWidthPx + charSpacingPx) - charSpacingPx)
            .coerceIn(1, maxWidthPx)

        val bitmap = Bitmap.createBitmap(finalWidthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val onPaint = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            color = textColor
            style = Paint.Style.FILL
        }
        val offPaint = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            color = offDotColor
            style = Paint.Style.FILL
        }

        var cursorX = 0
        for (ch in visibleText) {
            val glyph = FONT_5X7[ch] ?: FONT_5X7[' ']!!
            for (row in 0 until charRows) {
                val y = row * cellPx
                val line = glyph[row]
                for (col in 0 until charCols) {
                    val x = cursorX + col * cellPx
                    val isOn = line[col] == '1'
                    if (isOn) {
                        canvas.drawRect(
                            x.toFloat(),
                            y.toFloat(),
                            (x + dotPx).toFloat(),
                            (y + dotPx).toFloat(),
                            onPaint
                        )
                    } else if (offDotColor ushr 24 != 0) {
                        canvas.drawRect(
                            x.toFloat(),
                            y.toFloat(),
                            (x + dotPx).toFloat(),
                            (y + dotPx).toFloat(),
                            offPaint
                        )
                    }
                }
            }
            cursorX += singleCharWidthPx + charSpacingPx
        }

        return bitmap
    }
}
