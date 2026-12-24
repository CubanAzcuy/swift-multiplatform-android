// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

// Modified for SwiftMultiplatform: GlassRenderEffectFactory.android and the uniforms of RuntimeShaderGlassDelegate, for one piece of glass. The settings and
// the shaders' text come from Swift.
package dev.swiftmultiplatform.haze

import android.annotation.TargetApi
import android.graphics.*
import android.graphics.RenderEffect.*

internal object GlassShaders { @JvmStatic external fun source(which: Int): String }

private val GLASS_UNIFORMS = arrayOf(
    "sampleStep", "refractionStrength", "refractionFoldStrength", "ambientResponse", "edgeSoftness", "refractionHeight", "edgeRefractionWidth", "chromaticAberrationStrength",
    "surfaceProfile", "chromaticAberrationMode", "contrast", "whitePoint", "chromaMultiplier", "refractionScale", "contentNormalBlend", "fresnelExponent",
)
private val RIM_UNIFORMS = arrayOf(
    "sampleStep", "specularIntensity", "specularExponent", "edgeSoftness", "rimHighlightIntensity", "rimHighlightWidth", "rimHighlightSides",
    "edgeOutlineWidth", "edgeOutlineTopAndBottomStrength", "outlinePixelWidth", "coversNodeBoundEdges",
)

@TargetApi(33)
internal object HazeGlass {
    // One program each: making an effect and recording a draw both keep a copy of the values.
    private val fused by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(GlassShaders.source(0)) }
    private val rim by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(GlassShaders.source(1)) }
    private val paint = Paint()

    /** [c] from [i] on: see addHazeGlass in HazeGlass.android.swift. The glass lies at [x], [y] in a capture of [width] by [height]. */
    fun effect(c: IntArray, i: Int, width: Int, height: Int, x: Float, y: Float, w: Float, h: Float): RenderEffect {
        fun f(k: Int) = Float.fromBits(c[i + k])
        val s = fused; val radius = f(0)
        s.setFloatUniform("sampleSize", width.toFloat(), height.toFloat()); s.setFloatUniform("materialOrigin", x, y); s.setFloatUniform("materialSize", w, h)
        s.setColorUniform("tintColor", c[i + 2])
        for (k in GLASS_UNIFORMS.indices) s.setFloatUniform(GLASS_UNIFORMS[k], f(3 + k))
        val r = 3 + GLASS_UNIFORMS.size; s.setFloatUniform("cornerRadii", f(r), f(r + 1), f(r + 2), f(r + 3))
        val glass = createRuntimeShaderEffect(s, "content")
        val input = depthInput(if (radius > 0) createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null, f(1)) ?: return glass
        return createChainEffect(glass, input)
    }
    /** createGlassDepthInputRenderEffect: the blur mixed over the sharp picture. */
    private fun depthInput(blur: RenderEffect?, depth: Float): RenderEffect? {
        if (blur == null || depth <= 0.0001f) return null
        if (depth >= 0.9999f) return blur
        fun alpha(a: Float) = ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, a) })
        return createBlendModeEffect(createColorFilterEffect(alpha(1 - depth)), createColorFilterEffect(alpha(depth), blur), BlendMode.PLUS)
    }

    /** Light and lines along the edge, over the content: see addHazeRim. */
    fun drawRim(cv: Canvas, c: IntArray, i: Int) {
        fun f(k: Int) = Float.fromBits(c[i + k])
        val s = rim; val w = f(5); val h = f(6)
        s.setFloatUniform("sampleSize", w, h); s.setFloatUniform("materialOrigin", 0f, 0f); s.setFloatUniform("materialSize", w, h)
        s.setColorUniform("edgeShadow", c[i + 3]); s.setColorUniform("edgeOutline", c[i + 4]); s.setFloatUniform("lightPosition", f(7), f(8)); s.setFloatUniform("cornerRadii", f(9), f(10), f(11), f(12))
        for (k in RIM_UNIFORMS.indices) s.setFloatUniform(RIM_UNIFORMS[k], f(13 + k))
        paint.shader = s; paint.alpha = Math.round(f(2) * 255)
        val out = f(20) + 1
        cv.save(); cv.translate(f(0), f(1)); cv.drawRect(-out, -out, w + out, h + out, paint); cv.restore()
    }
}
