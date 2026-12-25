/*
 * Copyright 2022 The Android Open Source Project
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
// Modified for SwiftMultiplatform: the draw style arrives from Swift as numbers, its path effect already built.
package dev.swiftmultiplatform.ui.text.platform.style

import android.graphics.Paint
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance

/** Part of a text filled ([width] below 0) or outlined. [cap] and [join] as Swift numbers them: 0, 1 round, 2 square or bevel. */
internal class DrawStyleSpan(private val width: Float, private val cap: Int, private val join: Int, private val miter: Float,
                             private val effect: android.graphics.PathEffect? = null) :
    CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(textPaint: TextPaint?) {
        textPaint?.run {
            if (width < 0) { style = Paint.Style.FILL; pathEffect = null; return }
            style = Paint.Style.STROKE
            strokeWidth = width
            pathEffect = effect
            strokeMiter = miter
            strokeJoin = when (join) { 1 -> Paint.Join.ROUND; 2 -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
            strokeCap = when (cap) { 1 -> Paint.Cap.ROUND; 2 -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
        }
    }
}
