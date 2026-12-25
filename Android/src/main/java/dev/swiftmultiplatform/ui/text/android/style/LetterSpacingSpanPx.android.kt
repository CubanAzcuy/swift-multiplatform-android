/*
 * Copyright 2023 The Android Open Source Project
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
// Modified for SwiftMultiplatform: package.
package dev.swiftmultiplatform.ui.text.android.style

import android.text.TextPaint
import android.text.style.MetricAffectingSpan

/** Letter spacing given in pixels: a part of the size the text has where the span is. */
internal class LetterSpacingSpanPx(private val letterSpacing: Float) : MetricAffectingSpan() {
    override fun updateDrawState(textPaint: TextPaint) = updatePaint(textPaint)
    override fun updateMeasureState(textPaint: TextPaint) = updatePaint(textPaint)
    private fun updatePaint(paint: TextPaint) {
        val emWidth = paint.textSize * paint.textScaleX
        if (emWidth != 0.0f) paint.letterSpacing = letterSpacing / emWidth
    }
}
