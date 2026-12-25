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
// Modified for SwiftMultiplatform: the tables of FontScaleConverterFactory and the lookup of FontScaleConverterTable, sp to dp only.

package dev.swiftmultiplatform.ui.unit

/** Android's font scaling before Android 14, which grows small text more than large (from Android 14 the system does this itself). */
internal object FontScaling {
    private const val MinScaleForNonLinear = 1.03f
    private val sizes = floatArrayOf(8f, 10f, 12f, 14f, 18f, 20f, 24f, 30f, 100f)
    private val scales = floatArrayOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)
    private val tables = arrayOf(
        sizes,
        floatArrayOf(9.2f, 11.5f, 13.8f, 16.4f, 19.8f, 21.8f, 25.2f, 30f, 100f),
        floatArrayOf(10.4f, 13f, 15.6f, 18.8f, 21.6f, 23.6f, 26.4f, 30f, 100f),
        floatArrayOf(12f, 15f, 18f, 22f, 24f, 26f, 28f, 30f, 100f),
        floatArrayOf(14.4f, 18f, 21.6f, 24.4f, 27.6f, 30.8f, 32.8f, 34.8f, 100f),
        floatArrayOf(16f, 20f, 24f, 26f, 30f, 34f, 36f, 38f, 100f),
    )

    /** `sp` in dp at the user's font scale. */
    fun spToDp(sp: Float, fontScale: Float): Float {
        // Past the last table it is linear again.
        if (fontScale < MinScaleForNonLinear || fontScale > scales.last()) return sp * fontScale
        val higher = scales.indexOfFirst { it >= fontScale }
        val part = (fontScale - scales[higher - 1]) / (scales[higher] - scales[higher - 1])
        fun at(i: Int) = tables[higher - 1][i] + (tables[higher][i] - tables[higher - 1][i]) * part
        val value = kotlin.math.abs(sp)
        val upper = sizes.indexOfFirst { it >= value }
        val dp = when (upper) {
            -1 -> value * at(sizes.lastIndex) / sizes.last()
            0 -> value * at(0) / sizes[0]
            else -> at(upper - 1) + (at(upper) - at(upper - 1)) * (value - sizes[upper - 1]) / (sizes[upper] - sizes[upper - 1])
        }
        return if (sp < 0f) -dp else dp
    }
}
