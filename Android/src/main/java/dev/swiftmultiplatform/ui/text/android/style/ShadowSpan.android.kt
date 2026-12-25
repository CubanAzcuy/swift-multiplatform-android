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
// Modified for SwiftMultiplatform: package; the blur radius is corrected here.
package dev.swiftmultiplatform.ui.text.android.style

import android.text.TextPaint
import android.text.style.CharacterStyle

internal class ShadowSpan(private val color: Int, private val offsetX: Float, private val offsetY: Float, private val radius: Float) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) { tp.setShadowLayer(correctBlurRadius(radius), offsetX, offsetY, color) }
}

/** A radius of 0 would turn the shadow off. */
internal fun correctBlurRadius(blurRadius: Float) = if (blurRadius == 0f) Float.MIN_VALUE else blurRadius
