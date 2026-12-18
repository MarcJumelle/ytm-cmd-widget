package com.ytm.cmdwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.text.Normalizer
import kotlin.math.ceil

object DotMatrixRenderer {

    private const val CHAR_COLS = 5
    private const val CHAR_ROWS = 7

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
        '_' to arrayOf("00000", "00000", "00000", "00000", "00000", "00000", "11111"),
        '.' to arrayOf("00000", "00000", "00000", "00000", "00000", "01100", "01100"),
        ',' to arrayOf("00000", "00000", "00000", "00000", "00100", "00100", "01000"),
        ':' to arrayOf("00000", "00100", "00100", "00000", "00100", "00100", "00000"),
        ';' to arrayOf("00000", "00100", "00100", "00000", "00100", "00100", "01000"),
        '!' to arrayOf("00100", "00100", "00100", "00100", "00100", "00000", "00100"),
        '?' to arrayOf("01110", "10001", "00001", "00010", "00100", "00000", "00100"),
        '\'' to arrayOf("00100", "00100", "01000", "00000", "00000", "00000", "00000"),
        '"' to arrayOf("01010", "01010", "00000", "00000", "00000", "00000", "00000"),
        '&' to arrayOf("01100", "10010", "10100", "01000", "10101", "10010", "01101"),
        '(' to arrayOf("00010", "00100", "01000", "01000", "01000", "00100", "00010"),
        ')' to arrayOf("01000", "00100", "00010", "00010", "00010", "00100", "01000"),
        '/' to arrayOf("00001", "00010", "00010", "00100", "01000", "01000", "10000"),
        '+' to arrayOf("00000", "00100", "00100", "11111", "00100", "00100", "00000"),
        '#' to arrayOf("01010", "11111", "01010", "01010", "11111", "01010", "00000"),
        '*' to arrayOf("00000", "00100", "10101", "01110", "10101", "00100", "00000"),
        ' ' to arrayOf("00000", "00000", "00000", "00000", "00000", "00000", "00000")
    )

    private val UNKNOWN_GLYPH = arrayOf(
        "11111", "10001", "10001", "10101", "10001", "10001", "11111"
    )

    private enum class TopAccent(val rows: Array<String>) {
        NONE(arrayOf("00000", "00000")),
        ACUTE(arrayOf("00010", "00100")),
        GRAVE(arrayOf("01000", "00100")),
        CIRCUMFLEX(arrayOf("00100", "01010")),
        DIAERESIS(arrayOf("00000", "01010")),
        TILDE(arrayOf("01001", "10110"))
    }

    private val CEDILLA_ROWS = arrayOf("00100", "01000")

    private data class DotGlyph(
        val base: Char,
        val topAccent: TopAccent = TopAccent.NONE,
        val hasCedilla: Boolean = false
    )

    private fun toGlyphs(rawText: String, preserveAccents: Boolean): List<DotGlyph> {
        val cleaned = rawText.trim().ifEmpty { " " }
        val result = mutableListOf<DotGlyph>()
        var i = 0
        while (i < cleaned.length) {
            val ch = cleaned[i]
            if (ch.isWhitespace() || ch == '\u00A0') {
                result.add(DotGlyph(' '))
                i++
                continue
            }
            when (ch) {
                'Æ', 'æ' -> {
                    result.add(DotGlyph('A'))
                    result.add(DotGlyph('E'))
                    i++
                    continue
                }
                'Œ', 'œ' -> {
                    result.add(DotGlyph('O'))
                    result.add(DotGlyph('E'))
                    i++
                    continue
                }
                'ß' -> {
                    result.add(DotGlyph('S'))
                    result.add(DotGlyph('S'))
                    i++
                    continue
                }
                '’', '‘', '`' -> {
                    result.add(DotGlyph('\''))
                    i++
                    continue
                }
                '“', '”', '«', '»' -> {
                    result.add(DotGlyph('"'))
                    i++
                    continue
                }
                '–', '—', '−' -> {
                    result.add(DotGlyph('-'))
                    i++
                    continue
                }
                '…' -> {
                    result.add(DotGlyph('.'))
                    result.add(DotGlyph('.'))
                    result.add(DotGlyph('.'))
                    i++
                    continue
                }
            }

            val nfd = Normalizer.normalize(ch.uppercase(), Normalizer.Form.NFD)
            val baseChar = nfd.firstOrNull() ?: ' '
            var topAccent = TopAccent.NONE
            var hasCedilla = false

            fun consumeMark(mark: Char) {
                if (!preserveAccents) return
                when (mark) {
                    '\u0301' -> topAccent = TopAccent.ACUTE
                    '\u0300' -> topAccent = TopAccent.GRAVE
                    '\u0302' -> topAccent = TopAccent.CIRCUMFLEX
                    '\u0308' -> topAccent = TopAccent.DIAERESIS
                    '\u0303' -> topAccent = TopAccent.TILDE
                    '\u0327' -> hasCedilla = true
                }
            }

            for (mIdx in 1 until nfd.length) {
                consumeMark(nfd[mIdx])
            }
            var nextIdx = i + 1
            while (nextIdx < cleaned.length &&
                Character.getType(cleaned[nextIdx]) == Character.NON_SPACING_MARK.toInt()
            ) {
                consumeMark(cleaned[nextIdx])
                nextIdx++
            }
            i = nextIdx

            result.add(DotGlyph(baseChar, topAccent, hasCedilla))
        }
        return result
    }

    fun renderTitleBitmap(
        context: Context,
        rawText: String,
        maxWidthDp: Float,
        textColor: Int,
        offDotColor: Int = 0x00000000,
        preserveAccents: Boolean = true
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val allGlyphs = toGlyphs(rawText, preserveAccents)

        val maxWidthPx = (maxWidthDp * density).toInt().coerceAtLeast(1)
        val dotPx = ceil(density * 1.15f).toInt().coerceAtLeast(2)
        val gapPx = ceil(density * 0.55f).toInt().coerceAtLeast(1)
        val cellPx = dotPx + gapPx
        val charSpacingPx = dotPx + gapPx * 2

        val accDotPx = (dotPx - 1).coerceAtLeast(2)
        val accGapPx = (gapPx - 1).coerceAtLeast(1)
        val accSepPx = gapPx + 1
        val accOffsetPx = (dotPx - accDotPx) / 2

        val singleCharWidthPx = CHAR_COLS * cellPx - gapPx
        val fitCount = ((maxWidthPx + charSpacingPx) / (singleCharWidthPx + charSpacingPx))
            .coerceAtLeast(1)

        val visibleGlyphs = if (allGlyphs.size <= fitCount) {
            allGlyphs
        } else if (fitCount >= 2) {
            allGlyphs.take(fitCount - 1) + DotGlyph('.')
        } else {
            allGlyphs.take(1)
        }

        val hasTopAccent = visibleGlyphs.any { it.topAccent != TopAccent.NONE }
        val hasCedilla = visibleGlyphs.any { it.hasCedilla }

        val topBandPx = if (hasTopAccent) accDotPx * 2 + accGapPx + accSepPx else 0
        val bodyHeightPx = CHAR_ROWS * cellPx - gapPx
        val bottomBandPx = if (hasCedilla) accSepPx + accDotPx * 2 + accGapPx else 0

        val totalWidthPx = (visibleGlyphs.size * (singleCharWidthPx + charSpacingPx) - charSpacingPx)
            .coerceIn(1, maxWidthPx)
        val totalHeightPx = topBandPx + bodyHeightPx + bottomBandPx

        val bitmap = Bitmap.createBitmap(totalWidthPx, totalHeightPx, Bitmap.Config.ARGB_8888)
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
        val drawOffDots = offDotColor ushr 24 != 0

        var cursorX = 0
        for (glyph in visibleGlyphs) {
            if (hasTopAccent && glyph.topAccent != TopAccent.NONE) {
                for (row in 0 until 2) {
                    val y = row * (accDotPx + accGapPx)
                    val line = glyph.topAccent.rows[row]
                    for (col in 0 until CHAR_COLS) {
                        if (line[col] == '1') {
                            val x = cursorX + col * cellPx + accOffsetPx
                            canvas.drawRect(
                                x.toFloat(),
                                y.toFloat(),
                                (x + accDotPx).toFloat(),
                                (y + accDotPx).toFloat(),
                                onPaint
                            )
                        }
                    }
                }
            }

            val bodyRows = FONT_5X7[glyph.base] ?: UNKNOWN_GLYPH
            for (row in 0 until CHAR_ROWS) {
                val y = topBandPx + row * cellPx
                val line = bodyRows[row]
                for (col in 0 until CHAR_COLS) {
                    val x = cursorX + col * cellPx
                    if (line[col] == '1') {
                        canvas.drawRect(
                            x.toFloat(),
                            y.toFloat(),
                            (x + dotPx).toFloat(),
                            (y + dotPx).toFloat(),
                            onPaint
                        )
                    } else if (drawOffDots) {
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

            if (hasCedilla && glyph.hasCedilla) {
                val baseY = topBandPx + bodyHeightPx + accSepPx
                for (row in 0 until 2) {
                    val y = baseY + row * (accDotPx + accGapPx)
                    val line = CEDILLA_ROWS[row]
                    for (col in 0 until CHAR_COLS) {
                        if (line[col] == '1') {
                            val x = cursorX + col * cellPx + accOffsetPx
                            canvas.drawRect(
                                x.toFloat(),
                                y.toFloat(),
                                (x + accDotPx).toFloat(),
                                (y + accDotPx).toFloat(),
                                onPaint
                            )
                        }
                    }
                }
            }

            cursorX += singleCharWidthPx + charSpacingPx
        }

        return bitmap
    }
}
