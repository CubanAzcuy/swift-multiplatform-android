/*
 * Copyright 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Modified for SwiftMultiplatform: the modes are Swift's numbers; one padding pair instead of the two diffs.
package dev.swiftmultiplatform.ui.text.android.style

import android.graphics.Paint.FontMetricsInt
import kotlin.math.abs
import kotlin.math.ceil

/** Sets the height of the lines. [topRatio]: how much of the difference goes above the text, or -1 for in proportion. */
internal class LineHeightStyleSpan(
    private val lineHeight: Float, private val startIndex: Int, private val endIndex: Int,
    private val trimFirstLineTop: Boolean, val trimLastLineBottom: Boolean, private val topRatio: Float,
    /** 0 fixed, 1 minimum, 2 tight, 3 per line. */
    val mode: Int = 0,
) : android.text.style.LineHeightSpan {
    private var firstAscent = Int.MIN_VALUE
    private var ascent = Int.MIN_VALUE
    private var descent = Int.MIN_VALUE
    private var lastDescent = Int.MIN_VALUE
    /** Room to add around the text when the line height is less than the font's, so that nothing is cut off (TextLayout's getLineHeightPaddings). */
    var topPadding = 0; private set
    var bottomPadding = 0; private set

    /** The same span for another stretch of text. */
    fun copy(startIndex: Int, endIndex: Int, trimFirstLineTop: Boolean) =
        LineHeightStyleSpan(lineHeight, startIndex, endIndex, trimFirstLineTop, trimLastLineBottom, topRatio, mode)

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanStartVertical: Int, lineHeight: Int, fontMetricsInt: FontMetricsInt) {
        if (mode == 3) return chooseHeightPerLine(start, end, fontMetricsInt)
        if (fontMetricsInt.lineHeight() <= 0) return
        val isFirstLine = start == startIndex; val isLastLine = end == endIndex
        if (isFirstLine && isLastLine && trimFirstLineTop && trimLastLineBottom && mode != 2) return
        if (firstAscent == Int.MIN_VALUE) calculateTargetMetrics(fontMetricsInt)
        fontMetricsInt.ascent = if (isFirstLine) firstAscent else ascent
        fontMetricsInt.descent = if (isLastLine) lastDescent else descent
    }

    private fun calculateTargetMetrics(fm: FontMetricsInt) {
        val ceiled = ceil(lineHeight).toInt(); val diff = ceiled - fm.lineHeight()
        if (mode == 1 && diff <= 0) {
            ascent = fm.ascent; descent = fm.descent; firstAscent = ascent; lastDescent = descent
            return
        }
        val ascentRatio = if (topRatio == -1f) abs(fm.ascent.toFloat()) / fm.lineHeight() else topRatio
        // What goes below the baseline.
        val descentDiff = if (diff <= 0) ceil(diff * ascentRatio).toInt() else ceil(diff * (1f - ascentRatio)).toInt()
        descent = fm.descent + descentDiff
        ascent = descent - ceiled
        if (mode == 0 || diff >= 0) {
            firstAscent = if (trimFirstLineTop) fm.ascent else ascent
            lastDescent = if (trimLastLineBottom) fm.descent else descent
            topPadding = maxOf(0, firstAscent - fm.ascent); bottomPadding = if (fm.descent > lastDescent) maxOf(topPadding, fm.descent - lastDescent) else 0        // the larger one, as getLineHeightPaddings
        } else if (mode == 2) {
            // Tight: trimming takes the smaller line at that end, and nothing is padded.
            firstAscent = if (trimFirstLineTop) maxOf(fm.ascent, ascent) else minOf(fm.ascent, ascent)
            lastDescent = if (trimLastLineBottom) minOf(fm.descent, descent) else maxOf(fm.descent, descent)
        }
    }

    /** Each line by its own font; a line already taller stays. */
    private fun chooseHeightPerLine(start: Int, end: Int, fm: FontMetricsInt) {
        val naturalAscent = fm.ascent; val naturalDescent = fm.descent
        val current = naturalDescent - naturalAscent
        if (current <= 0) return
        val isFirstLine = start == startIndex; val isLastLine = end == endIndex
        if (isFirstLine && isLastLine && trimFirstLineTop && trimLastLineBottom) return
        val diff = ceil(lineHeight).toInt() - current
        if (diff <= 0) return
        val ascentRatio = if (topRatio == -1f) abs(naturalAscent.toFloat()) / current else topRatio
        val targetDescent = naturalDescent + ceil(diff * (1f - ascentRatio)).toInt()
        val targetAscent = targetDescent - ceil(lineHeight).toInt()
        fm.ascent = if (isFirstLine && trimFirstLineTop) naturalAscent else minOf(naturalAscent, targetAscent)
        fm.descent = if (isLastLine && trimLastLineBottom) naturalDescent else maxOf(naturalDescent, targetDescent)
    }
}

internal fun FontMetricsInt.lineHeight(): Int = descent - ascent
