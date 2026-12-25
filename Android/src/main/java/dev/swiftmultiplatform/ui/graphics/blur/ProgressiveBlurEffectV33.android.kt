/*
 * Copyright 2026 The Android Open Source Project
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

// Modified for SwiftMultiplatform: the specs are resolved in Swift (ProgressiveBlur.swift), so the effects take numbers; lengths are pixels.
package dev.swiftmultiplatform.ui.graphics.blur

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.max
import kotlin.math.min

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object LinearBlurPasses {
    val horizontal = RuntimeShader(BlurShaders.progressiveLinearBlurSkSl(isVerticalBlur = false))
    val vertical = RuntimeShader(BlurShaders.progressiveLinearBlurSkSl(isVerticalBlur = true))
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object MaskedBlurPasses {
    val horizontal = RuntimeShader(BlurShaders.maskedBlurSkSl(isVertical = false))
    val vertical = RuntimeShader(BlurShaders.maskedBlurSkSl(isVertical = true))
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object LinearMaskProgram {
    val shader = RuntimeShader(BlurShaders.multiLinearMaskSkSl())
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object RadialMaskProgram {
    val shader = RuntimeShader(BlurShaders.multiRadialMaskSkSl())
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun fastLinearEffect(
    maxRadiusPx: Float, startIntensity: Float, endIntensity: Float,
    startX: Float, startY: Float, endX: Float, endY: Float,
    width: Float, height: Float, isDecal: Boolean,
): RenderEffect {
    for (s in listOf(LinearBlurPasses.horizontal, LinearBlurPasses.vertical)) {
        s.setBaseBlurUniforms(maxRadiusPx, width, height, isDecal)
        s.setFloatUniform(BlurShaders.UniformStartIntensity, startIntensity)
        s.setFloatUniform(BlurShaders.UniformEndIntensity, endIntensity)
        s.setFloatUniform(BlurShaders.UniformStartPoint, startX, startY)
        s.setFloatUniform(BlurShaders.UniformEndPoint, endX, endY)
    }
    return chain(LinearBlurPasses.horizontal, LinearBlurPasses.vertical)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun linearMaskEffect(
    startX: Float, startY: Float, endX: Float, endY: Float,
    maxRadiusPx: Float, width: Float, height: Float, isDecal: Boolean,
    intensities: FloatArray, positions: FloatArray,
): RenderEffect {
    val m = LinearMaskProgram.shader
    m.setFloatUniform(BlurShaders.UniformStartPoint, startX, startY)
    m.setFloatUniform(BlurShaders.UniformEndPoint, endX, endY)
    m.setFloatUniform(BlurShaders.UniformIntensities, intensities)
    m.setFloatUniform(BlurShaders.UniformPositions, positions)
    return maskedEffect(maxRadiusPx, width, height, m, isDecal)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun radialMaskEffect(
    centerX: Float, centerY: Float, gradientRadius: Float,
    maxRadiusPx: Float, width: Float, height: Float, isDecal: Boolean,
    intensities: FloatArray, positions: FloatArray,
): RenderEffect {
    val m = RadialMaskProgram.shader
    m.setFloatUniform(BlurShaders.UniformCenter, centerX, centerY)
    m.setFloatUniform(BlurShaders.UniformRadius, gradientRadius)
    m.setFloatUniform(BlurShaders.UniformIntensities, intensities)
    m.setFloatUniform(BlurShaders.UniformPositions, positions)
    return maskedEffect(maxRadiusPx, width, height, m, isDecal)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun maskedEffect(blurRadius: Float, width: Float, height: Float, maskShader: Shader, isDecal: Boolean): RenderEffect {
    for (s in listOf(MaskedBlurPasses.horizontal, MaskedBlurPasses.vertical)) {
        s.setBaseBlurUniforms(blurRadius, width, height, isDecal)
        s.setInputShader(BlurShaders.UniformMask, maskShader)
    }
    return chain(MaskedBlurPasses.horizontal, MaskedBlurPasses.vertical)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun RuntimeShader.setBaseBlurUniforms(blurRadius: Float, width: Float, height: Float, isDecal: Boolean) {
    setFloatUniform(BlurShaders.UniformBlurRadius, min(blurRadius, BlurShaders.MaxBlurRadiusPx))
    setFloatUniform(BlurShaders.UniformCrop, 0f, 0f, width, height)
    setFloatUniform(BlurShaders.UniformUnbounded, if (isDecal) 1f else 0f)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun chain(horizontal: RuntimeShader, vertical: RuntimeShader): RenderEffect {
    val hEffect = RenderEffect.createRuntimeShaderEffect(horizontal, BlurShaders.UniformContent)
    val vEffect = RenderEffect.createRuntimeShaderEffect(vertical, BlurShaders.UniformContent)
    return RenderEffect.createChainEffect(vEffect, hEffect)
}
