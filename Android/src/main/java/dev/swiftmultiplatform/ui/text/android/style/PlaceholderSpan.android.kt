/*
 * Copyright 2020 The Android Open Source Project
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
// Modified for SwiftMultiplatform: Swift sends sizes in pixels or em.
package dev.swiftmultiplatform.ui.text.android.style

import android.graphics.Canvas
import android.graphics.Paint
import android.text.style.ReplacementSpan
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Reserves empty space for inline content: it tells Android its size and how it lines up with the text. */
internal class PlaceholderSpan(
    private val width: Float, private val widthEm: Boolean, private val height: Float, private val heightEm: Boolean, val verticalAlign: Int,
) : ReplacementSpan() {
    companion object {
        const val ALIGN_ABOVE_BASELINE = 0
        const val ALIGN_TOP = 1
        const val ALIGN_BOTTOM = 2
        const val ALIGN_CENTER = 3
        const val ALIGN_TEXT_TOP = 4
        const val ALIGN_TEXT_BOTTOM = 5
        const val ALIGN_TEXT_CENTER = 6
    }
    var fontMetrics = Paint.FontMetricsInt(); private set
    var widthPx = 0; private set
    var heightPx = 0; private set

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val fontSize = paint.textSize
        fontMetrics = paint.fontMetricsInt
        require(fontMetrics.descent > fontMetrics.ascent) { "Invalid fontMetrics: line height can not be negative." }
        widthPx = ceil(if (widthEm) width * fontSize else width).toInt()
        heightPx = ceil(if (heightEm) height * fontSize else height).toInt()
        fm?.apply {
            ascent = fontMetrics.ascent
            descent = fontMetrics.descent
            leading = fontMetrics.leading
            when (verticalAlign) {
                ALIGN_TOP, ALIGN_TEXT_TOP -> if (ascent + heightPx > descent) descent = ascent + heightPx
                ALIGN_BOTTOM, ALIGN_TEXT_BOTTOM -> if (ascent > descent - heightPx) ascent = descent - heightPx
                ALIGN_CENTER, ALIGN_TEXT_CENTER -> if (descent - ascent < heightPx) {
                    ascent -= (heightPx - (descent - ascent)) / 2
                    descent = ascent + heightPx
                }
                ALIGN_ABOVE_BASELINE -> if (ascent > -heightPx) ascent = -heightPx
            }
            top = min(fontMetrics.top, ascent)
            bottom = max(fontMetrics.bottom, descent)
        }
        return widthPx
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {}
}
