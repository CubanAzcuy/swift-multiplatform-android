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

// Modified for SwiftMultiplatform: a mode is its place in android.graphics.BlendMode, as Swift sends it; -1 is the usual one.
package dev.swiftmultiplatform.ui.graphics

import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

/** Blend modes, and before Android 10 their Porter-Duff counterparts (toPorterDuffMode): those without one draw as usual. */
internal object BlendModes {
    const val SRC_IN = 5
    fun set(paint: Paint, mode: Int) {
        if (Build.VERSION.SDK_INT >= 29) BlendModesApi29.set(paint, mode) else paint.xfermode = if (mode < 0) null else PorterDuffXfermode(porterDuff(mode))
    }
    /** actualTintColorFilter. */
    fun tint(color: Int, mode: Int): ColorFilter = if (Build.VERSION.SDK_INT >= 29) BlendModesApi29.tint(color, mode) else PorterDuffColorFilter(color, porterDuff(mode))
    fun compose(dst: Shader, src: Shader, mode: Int): Shader = if (Build.VERSION.SDK_INT >= 29) BlendModesApi29.compose(dst, src, mode) else ComposeShader(dst, src, porterDuff(mode))

    private fun porterDuff(mode: Int) = when (mode) {
        0 -> PorterDuff.Mode.CLEAR
        1 -> PorterDuff.Mode.SRC
        2 -> PorterDuff.Mode.DST
        4 -> PorterDuff.Mode.DST_OVER
        5 -> PorterDuff.Mode.SRC_IN
        6 -> PorterDuff.Mode.DST_IN
        7 -> PorterDuff.Mode.SRC_OUT
        8 -> PorterDuff.Mode.DST_OUT
        9 -> PorterDuff.Mode.SRC_ATOP
        10 -> PorterDuff.Mode.DST_ATOP
        11 -> PorterDuff.Mode.XOR
        12 -> PorterDuff.Mode.ADD
        13 -> PorterDuff.Mode.MULTIPLY      // b/73224934 Android PorterDuff Multiply maps to Skia Modulate
        14 -> PorterDuff.Mode.SCREEN
        15 -> PorterDuff.Mode.OVERLAY
        16 -> PorterDuff.Mode.DARKEN
        17 -> PorterDuff.Mode.LIGHTEN
        else -> PorterDuff.Mode.SRC_OVER
    }
}

@RequiresApi(29)
internal object BlendModesApi29 {
    private val modes = BlendMode.values()
    fun of(mode: Int): BlendMode? = if (mode < 0) null else modes[mode]
    fun set(paint: Paint, mode: Int) { paint.blendMode = of(mode) }
    fun tint(color: Int, mode: Int): ColorFilter = BlendModeColorFilter(color, modes[mode])
    fun compose(dst: Shader, src: Shader, mode: Int): Shader = ComposeShader(dst, src, modes[mode])
}
