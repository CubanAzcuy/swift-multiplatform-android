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
// Modified for SwiftMultiplatform: the gradient arrives from Swift as numbers, and the paragraph's size is given after the layout.
package dev.swiftmultiplatform.ui.text.platform.style

import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance

/**
 * A gradient over part of a text. [kind] 0 linear, 1 radial, 2 sweep; [tile] is x | y shl 8; [places] is from x, from y, to x, to y in
 * pixels, where an infinite one stands for the paragraph's far edge (minus infinity: its middle), and a radial's to x is its radius.
 */
internal class ShaderBrushSpan(private val kind: Int, private val tile: Int, private val alpha: Float, private val places: FloatArray,
                               private val colors: IntArray, private val stops: FloatArray,
                               private val image: android.graphics.Bitmap? = null,
                               private val wide: LongArray? = null) : CharacterStyle(), UpdateAppearance {
    private var shader: Shader? = null

    fun setSize(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        fun x(v: Float) = if (v.isInfinite()) width else v
        fun y(v: Float) = if (v.isInfinite()) height else v
        // An image brush tiles the picture itself, from where it starts.
        if (kind == 3) {
            val bitmap = image ?: return
            fun tiles(t: Int) = when (t) { 1 -> Shader.TileMode.REPEAT; 2 -> Shader.TileMode.MIRROR; 3 -> if (android.os.Build.VERSION.SDK_INT >= 31) Shader.TileMode.DECAL else Shader.TileMode.CLAMP; else -> Shader.TileMode.CLAMP }
            shader = android.graphics.BitmapShader(bitmap, tiles(tile and 0xff), tiles(tile shr 8)).apply {
                setLocalMatrix(android.graphics.Matrix().apply { setScale(places[2], places[2]); postTranslate(places[0], places[1]) })
            }
            return
        }
        var fx = places[0]; var fy = places[1]
        if (fx == Float.NEGATIVE_INFINITY) { fx = width / 2; fy = height / 2 } else { fx = x(fx); fy = y(fy) }
        val mode = dev.swiftmultiplatform.haze.Haze.tileMode(tile and 0xff)     // DECAL is Android 12's
        val long = wide.takeIf { android.os.Build.VERSION.SDK_INT >= 29 }
        fun radius() = maxOf(if (places[2].isInfinite()) minOf(width, height) / 2 else places[2], 0.01f)
        shader = when (kind) {
            0 -> if (long != null) LinearGradient(fx, fy, x(places[2]), y(places[3]), long, stops, mode) else LinearGradient(fx, fy, x(places[2]), y(places[3]), colors, stops, mode)
            1 -> if (long != null) RadialGradient(fx, fy, radius(), long, stops, mode) else RadialGradient(fx, fy, radius(), colors, stops, mode)
            else -> if (long != null) SweepGradient(fx, fy, long, stops) else SweepGradient(fx, fy, colors, stops)
        }
    }

    override fun updateDrawState(textPaint: TextPaint) {
        if (!alpha.isNaN()) textPaint.alpha = Math.round(alpha.coerceIn(0f, 1f) * 255)
        textPaint.shader = shader
    }
}

/** A RuntimeShader brush over part of a text, by the number the recording sends it under (RuntimeShaders). */
internal class RuntimeShaderSpan(private val id: Int, private val alpha: Float) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(textPaint: TextPaint) {
        if (!alpha.isNaN()) textPaint.alpha = Math.round(alpha.coerceIn(0f, 1f) * 255)
        textPaint.shader = dev.swiftmultiplatform.ui.graphics.RuntimeShaders[id] ?: dev.swiftmultiplatform.ui.graphics.RuntimeShaders.nothing
    }
}
