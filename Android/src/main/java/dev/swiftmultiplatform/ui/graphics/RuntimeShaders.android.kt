/*
 * Copyright 2026 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

// Modified for SwiftMultiplatform: Swift's RuntimeShader as android.graphics.RuntimeShader, made and told its uniforms from the words
// of the frame (Recorder.putShader), and found by number for a text span's brush.
package dev.swiftmultiplatform.ui.graphics

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import android.util.SparseArray
import androidx.annotation.RequiresApi

internal object RuntimeShaders {
    /** Draws nothing: where a shader cannot be made, the shape keeps no colour of its own. */
    val nothing: Shader by lazy { LinearGradient(0f, 0f, 1f, 0f, 0, 0, Shader.TileMode.CLAMP) }
    private val made = SparseArray<Shader>()

    operator fun get(id: Int): Shader? = made[id]
    fun free(id: Int) = made.remove(id)

    /**
     * Words from [at]: number, apply, the local matrix (a b c d tx ty), the source, the uniforms. [input] gives the shader of the
     * brush whose words start at an index, for `setInputShader`.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun read(c: IntArray, at: Int, input: (Int) -> Shader): Shader {
        fun g(k: Int) = Float.fromBits(c[k])
        var i = at + 8
        fun string(): String { val n = c[i]; val s = String(CharArray(n) { c[i + 1 + it].toChar() }); i += 1 + n; return s }
        val id = c[at]
        var shader = made[id]
        if (shader == null) {
            val source = string()
            shader = try { RuntimeShader(source) } catch (e: IllegalArgumentException) {
                Log.e("SwiftMultiplatform", "RuntimeShader does not compile: ${e.message}"); nothing
            }
            made.put(id, shader)
        } else i += 1 + c[i]
        val runtime = shader as? RuntimeShader ?: return nothing
        val count = c[i++]
        repeat(count) {
            val kind = c[i++]; val name = string()
            // A colour is one word; the rest say how many they have. Read past them first: Android may refuse the uniform.
            val n = if (kind == 2) 1 else c[i++]
            val from = i; i += n
            try {
                when (kind) {
                    0 -> runtime.setFloatUniform(name, FloatArray(n) { g(from + it) })
                    1 -> runtime.setIntUniform(name, IntArray(n) { c[from + it] })
                    2 -> runtime.setColorUniform(name, c[from])
                    else -> if (n > 0) runtime.setInputShader(name, input(from))
                }
            } catch (e: IllegalArgumentException) {
                // Android throws for a name the source has not, or one of another type.
                Log.e("SwiftMultiplatform", "RuntimeShader uniform '$name': ${e.message}")
            }
        }
        runtime.setLocalMatrix(Matrix().apply { setValues(floatArrayOf(g(at + 2), g(at + 4), g(at + 6), g(at + 3), g(at + 5), g(at + 7), 0f, 0f, 1f)) })
        return runtime
    }
}
