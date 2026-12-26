// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

// Modified for SwiftMultiplatform: BlurRenderEffect, RenderEffect.android and ProgressiveBlurRenderEffect in one file. The settings come from Swift
// as numbers. Effects with a shader of their own (`ShaderBrush`) and the layered gradient for Android 12 are left out.
package dev.swiftmultiplatform.haze

import android.annotation.TargetApi
import android.content.Context
import dev.swiftmultiplatform.ui.graphics.AndroidImageBitmaps
import dev.swiftmultiplatform.ui.graphics.RuntimeShaders
import android.graphics.*
import android.graphics.RenderEffect.*
import android.os.Build
import dev.swiftmultiplatform.R
import dev.swiftmultiplatform.ui.graphics.blur.*

/** One blur: its values, and the node with the capture that the effect works on. */
internal class Haze(val id: Int) {
    val node = RenderNode("haze$id")
    var words = IntArray(0)
    var dirty = true
    /** Sources that hold this effect: drawing them here would never end. */
    var left = HashSet<Int>()
    private var made: IntArray? = null
    // One program each, as the glass keeps them: an effect keeps a copy of the values, and compiling anew for each radius or size shows.
    private var noiseTint: RuntimeShader? = null
    private val passes = arrayOfNulls<RuntimeShader>(2)
    private fun f(i: Int) = Float.fromBits(words[i])

    // The places of the values: see HazeBlur.android.swift.
    val bounded get() = words[1] and 1 != 0
    val own get() = words[1] and 2 != 0
    private val glass get() = words[1] and 4 != 0
    val x get() = f(2); val y get() = f(3); val w get() = f(4); val h get() = f(5)
    val l get() = f(6); val t get() = f(7); val r get() = f(8); val b get() = f(9)
    val background get() = words[12]
    val sources get() = words[13]
    fun source(i: Int) = words[14 + 3 * i]
    fun sourceX(i: Int) = f(15 + 3 * i)
    fun sourceY(i: Int) = f(16 + 3 * i)
    val width get() = maxOf(Math.round((r - l) * f(11)), 1)
    val height get() = maxOf(Math.round((b - t) * f(11)), 1)

    @TargetApi(31)
    fun setEffect(context: Context) {
        node.alpha = f(10); node.clipToBounds = bounded || glass
        val sx = width / (r - l); val sy = height / (b - t)
        // Android 12 can keep showing old pixels when only a nested layer changed. A fresh effect refreshes them.
        val key = words.copyOfRange(14 + 3 * sources, words.size) + intArrayOf(width, height, l.toRawBits(), t.toRawBits(), r.toRawBits(), b.toRawBits(), w.toRawBits(), h.toRawBits())
        if (Build.VERSION.SDK_INT != 31 && made?.contentEquals(key) == true) return
        made = key
        node.setRenderEffect(if (glass) HazeGlass.effect(words, 14 + 3 * sources, width, height, -l * sx, -t * sy, w * sx, h * sy) else createRenderEffect(context, sx, sy))
    }

    @TargetApi(31)
    private fun createRenderEffect(context: Context, sx: Float, sy: Float): RenderEffect {
        var i = 14 + 3 * sources
        val radius = f(i); val noise = f(i + 1); val tile = tileMode(words[i + 2]); val count = words[i + 3]; i += 4
        val local = Matrix().apply { setScale(sx, sy); postTranslate(-l * sx, -t * sy) }
        fun brush(): Shader? { val n = words[i]; val at = i + 1; i = at + n; return if (n == 0) null else shader(words, at).apply { addLocalMatrix(local) } }
        class Tint(val kind: Int, val mode: BlendMode, val color: Int, val brush: Shader?, val filter: ColorFilter?)
        val tints = List(count) {
            val kind = words[i]; val mode = modes[words[i + 1]]; i += 2
            when (kind) {
                0 -> Tint(kind, mode, words[i++], null, null)
                1 -> Tint(kind, mode, 0, brush(), null)
                else -> Tint(kind, mode, 0, null, ColorMatrixColorFilter(FloatArray(20) { k -> f(i + k) })).also { i += 20 }
            }
        }
        val mask = brush(); val progressiveAt = i; val progressive = brush()
        val shaders = Build.VERSION.SDK_INT >= 33
        val blur = when {
            progressive != null && shaders -> {
                // Its own position: the shader below moves the coordinates itself.
                i = progressiveAt
                val plain = brush()!!.apply { setLocalMatrix(Matrix().apply { setScale(sx, sy) }) }
                progressiveBlur(radius, plain, sx, sy)
            }
            radius > 0 -> createBlurEffect(radius, radius, tile)
            else -> createOffsetEffect(0f, 0f)
        }
        val styleMask = if (shaders) progressive else null
        val single = tints.singleOrNull()
        val styled = if (shaders && noise > 0 && progressive == null && mask == null && single?.kind == 0 && single.mode == BlendMode.SRC_OVER && Color.alpha(single.color) > 1) {
            val s = noiseTint ?: RuntimeShader(COMBINED_NOISE_TINT_SKSL).also { noiseTint = it }
            s.setInputShader("noise", noiseShader(context)); s.setFloatUniform("noiseAlpha", noise); s.setColorUniform("tintColor", single.color)
            createChainEffect(createRuntimeShaderEffect(s, "content"), blur)
        } else {
            var e = blur
            if (noise > 0) e = createBlendModeEffect(e, noise(context, noise, styleMask), BlendMode.SOFT_LIGHT)
            for (t in tints) e = when {
                t.kind == 1 -> createBlendModeEffect(e, masked(createShaderEffect(t.brush!!), styleMask), t.mode)
                t.kind == 2 -> createBlendModeEffect(e, masked(createColorFilterEffect(t.filter!!, e), styleMask), t.mode)
                t.mode == BlendMode.DST || Color.alpha(t.color) <= 1 -> e
                styleMask != null -> createBlendModeEffect(e, createColorFilterEffect(BlendModeColorFilter(t.color, BlendMode.SRC_IN), createShaderEffect(styleMask)), t.mode)
                t.mode == BlendMode.DST_IN && Color.alpha(t.color) == 255 -> e
                else -> createColorFilterEffect(BlendModeColorFilter(t.color, t.mode), e)
            }
            e
        }
        // Without shaders the finished blur fades over its sharp input.
        val faded = if (progressive != null && !shaders) createBlendModeEffect(createOffsetEffect(0f, 0f), createBlendModeEffect(styled, createShaderEffect(progressive), BlendMode.DST_IN), BlendMode.SRC_OVER) else styled
        return if (mask != null) createBlendModeEffect(faded, createShaderEffect(mask), BlendMode.DST_IN) else faded
    }

    @TargetApi(31) private fun masked(e: RenderEffect, mask: Shader?) = if (mask == null) e else createBlendModeEffect(createShaderEffect(mask), e, BlendMode.SRC_IN)
    @TargetApi(31) private fun noise(context: Context, alpha: Float, mask: Shader?): RenderEffect {
        val plain = createShaderEffect(noiseShader(context))
        return masked(if (alpha < 1) createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, alpha) }), plain) else plain, mask)
    }
    @TargetApi(33) private fun progressiveBlur(radius: Float, mask: Shader, sx: Float, sy: Float): RenderEffect {
        val ox = -l * sx; val oy = -t * sy
        fun pass(vertical: Boolean) = createRuntimeShaderEffect((passes[if (vertical) 1 else 0] ?: RuntimeShader(progressiveBlurSksl(vertical)).also { passes[if (vertical) 1 else 0] = it }).apply {
            setFloatUniform("blurRadius", radius)
            setFloatUniform("crop", ox.coerceIn(0f, width.toFloat()), oy.coerceIn(0f, height.toFloat()), (ox + w * sx).coerceIn(0f, width.toFloat()), (oy + h * sy).coerceIn(0f, height.toFloat()))
            setFloatUniform("maskOrigin", ox, oy); setFloatUniform("edgeRepeat", if (f(11) < 1) 1f else 0f); setInputShader("mask", mask)
        }, "content")
        return createChainEffect(pass(true), pass(false))
    }

    companion object {
        // Asked for from Android 12 on only; BlendMode is there from 10.
        private val modes by lazy { BlendMode.values() }
        private var texture: Bitmap? = null
        // One texel per pixel of the surface the noise is drawn on; scaling the texture enlarges the grain.
        private fun noiseShader(context: Context): Shader {
            val b = texture ?: BitmapFactory.decodeResource(context.resources, R.drawable.haze_noise, BitmapFactory.Options().apply { inScaled = false }).also { texture = it }
            return BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
        fun tileMode(i: Int) = when (i) { 1 -> Shader.TileMode.REPEAT; 2 -> Shader.TileMode.MIRROR; 3 -> if (Build.VERSION.SDK_INT >= 31) Shader.TileMode.DECAL else Shader.TileMode.CLAMP; else -> Shader.TileMode.CLAMP }
        /** A gradient as Swift writes it, from its command word at [i]. */
        /** A brush's words as a shader: a gradient or picture, behind its matrix (40) or not, a RuntimeShader (42) or two brushes in one (46). */
        fun shader(c: IntArray, i: Int): Shader = when (c[i]) {
            40 -> shader(c, i + 7).also { s ->
                fun g(k: Int) = Float.fromBits(c[k])
                s.addLocalMatrix(Matrix().apply { setValues(floatArrayOf(g(i + 1), g(i + 3), g(i + 5), g(i + 2), g(i + 4), g(i + 6), 0f, 0f, 1f)) })
            }
            46 -> {     // a composite brush: blend mode, the destination's length, the destination, the source
                val dst = shader(c, i + 3); val src = shader(c, i + 3 + c[i + 2])
                dev.swiftmultiplatform.ui.graphics.BlendModes.compose(dst, src, c[i + 1])
            }
            42 -> if (Build.VERSION.SDK_INT >= 33) RuntimeShaders.read(c, i + 2) { shader(c, it) } else RuntimeShaders.nothing
            else -> gradient(c, i)
        }
        /** [more] applied after the shader's own local matrix. */
        fun Shader.addLocalMatrix(more: Matrix) {
            val own = Matrix(); getLocalMatrix(own); own.postConcat(more); setLocalMatrix(own)
        }
        fun gradient(c: IntArray, i: Int): Shader {
            fun g(k: Int) = Float.fromBits(c[k])
            // A picture (a progressive blur's mask): tiles, none, its number, where it starts, the size of its pixel.
            if (c[i + 1] == 3) {
                val image = AndroidImageBitmaps[c[i + 4]] ?: return LinearGradient(0f, 0f, 1f, 0f, -1, -1, Shader.TileMode.CLAMP)
                val shader = BitmapShader(image, tileMode(c[i + 2] and 255), tileMode(c[i + 2] shr 8))
                shader.setLocalMatrix(Matrix().apply { setScale(g(i + 7), g(i + 7)); postTranslate(g(i + 5), g(i + 6)) })
                return shader
            }
            val n = c[i + 3]; val colors = IntArray(n) { c[i + 8 + it] }; val stops = FloatArray(n) { g(i + 8 + n + it) }
            val x = g(i + 4); val y = g(i + 5)
            val kind = c[i + 1] and 15
            // Bit 16 of the kind: the colours' parts follow the stops, for colours that sRGB doesn't hold.
            val long = if (c[i + 1] and 16 != 0 && Build.VERSION.SDK_INT >= 29) wideColors(n) { g(i + 8 + 2 * n + it) } else null
            if (long != null) {
                return when (kind) {
                    0 -> LinearGradient(x, y, g(i + 6), g(i + 7), long, stops, tileMode(c[i + 2]))
                    1 -> RadialGradient(x, y, maxOf(g(i + 6), 0.01f), long, stops, tileMode(c[i + 2]))
                    else -> SweepGradient(x, y, long, stops)
                }
            }
            return when (kind) {
                0 -> LinearGradient(x, y, g(i + 6), g(i + 7), colors, stops, tileMode(c[i + 2]))
                1 -> RadialGradient(x, y, maxOf(g(i + 6), 0.01f), colors, stops, tileMode(c[i + 2]))
                else -> SweepGradient(x, y, colors, stops)
            }
        }
        /** A layer's own effect (Modifier.blur, GraphicsLayerScope.renderEffect), innermost part first. */
        @TargetApi(31)
        fun layerEffect(c: IntArray): RenderEffect? {
            fun g(k: Int) = Float.fromBits(c[k])
            var e: RenderEffect? = null; var i = 0
            while (i < c.size) {
                val next: RenderEffect? = when (c[i]) {
                    0 -> { val x = g(i + 1); val y = g(i + 2); val m = tileMode(c[i + 3]); i += 4; if (x > 0 || y > 0) createBlurEffect(x, y, m) else null }
                    1 -> { i += 3; createOffsetEffect(g(i - 2), g(i - 1)) }
                    3 -> { val from = i + 2; i = from + c[i + 1]; if (Build.VERSION.SDK_INT >= 33) progressiveLayerEffect(c, from) else null }
                4 -> {      // createRuntimeShaderEffect: the content's uniform name, then the shader's words
                    var at = i + 2; i = at + c[i + 1]
                    val n = c[at]; val name = String(CharArray(n) { c[at + 1 + it].toChar() }); at += 1 + n
                    val shader = if (Build.VERSION.SDK_INT >= 33) shader(c, at) as? android.graphics.RuntimeShader else null
                    if (Build.VERSION.SDK_INT >= 33 && shader != null) try { createRuntimeShaderEffect(shader, name) } catch (e: IllegalArgumentException) {
                        android.util.Log.e("SwiftMultiplatform", "RuntimeShader effect: ${e.message}"); null
                    } else null
                }
                    else -> { val from = i + 1; i += 21; createColorFilterEffect(ColorMatrixColorFilter(FloatArray(20) { g(from + it) })) }
                }
                if (next != null) e = e?.let { createChainEffect(next, it) } ?: next
            }
            return e
        }
        /** A progressive blur of a layer (HazeBlur.android.swift writes it): kind, decal, size, largest radius, the mask. */
        @TargetApi(33)
        private fun progressiveLayerEffect(c: IntArray, at: Int): RenderEffect {
            fun g(k: Int) = Float.fromBits(c[at + k])
            val kind = c[at]; val decal = c[at + 1] != 0; val w = g(2); val h = g(3); val most = g(4)
            fun sixteen(from: Int) = FloatArray(16) { g(from + it) }
            return when (kind) {
                0 -> fastLinearEffect(most, g(9), g(10), g(5), g(6), g(7), g(8), w, h, decal)
                1 -> linearMaskEffect(g(5), g(6), g(7), g(8), most, w, h, decal, sixteen(9), sixteen(25))
                2 -> radialMaskEffect(g(5), g(6), g(7), most, w, h, decal, sixteen(8), sixteen(24))
                else -> maskedEffect(most, w, h, shader(c, at + 6), decal)
            }
        }
        private fun progressiveBlurSksl(vertical: Boolean) = """
    uniform shader content;
    uniform float blurRadius;
    uniform vec4 crop;
    uniform float2 maskOrigin;
    uniform float edgeRepeat;
    uniform shader mask;

    const half maxRadius = 150.0;

    vec2 clampToCrop(vec2 coord) {
      vec2 midpoint = (crop.xy + crop.zw) / 2.0;
      vec2 lower = min(crop.xy + vec2(0.5), midpoint);
      vec2 upper = max(crop.zw - vec2(0.5), midpoint);
      return clamp(coord, lower, upper);
    }

    vec4 sampleContent(vec2 coord, bool repeatsEdge) {
      return content.eval(repeatsEdge ? clampToCrop(coord) : coord);
    }

    vec4 blur(vec2 coord, float radius) {
      // Truncate the radius
      half r = floor(radius + 0.5);

      // Need to use float and vec here for higher precision, otherwise we see
      // visually clipping on certain devices (Samsung for example)
      // https://github.com/chrisbanes/haze/issues/520
      float sigma = max(radius / 2.0, 1.0);
      float weightSum = 1.0;
      // Unclipped expanded layers need unclamped samples to fade beyond the repeated edge.
      bool repeatsEdge = all(greaterThanEqual(coord, crop.xy - vec2(edgeRepeat))) &&
        all(lessThanEqual(coord, crop.zw + vec2(edgeRepeat)));
      vec4 result = sampleContent(coord, repeatsEdge);

      // Incremental Gaussian recurrence (GPU Gems 3, ch. 40):
      // g(x) = exp(-x^2 / (2 * sigma^2)), g(x + 1) = g(x) * a^(2x + 1) with a = exp(-0.5 / sigma^2).
      float a = exp(-0.5 / (sigma * sigma));
      float a2 = a * a;
      float g = a;
      float q = a2 * a;

      // Windows Direct3D stalls on first draw with an early break (issue #1260).
      for (half i = 1.0; i < maxRadius; i += 2.0) {
        if (i < r) {
          float weightL = g;
          g *= q;
          q *= a2;
          float weightH = g;
          g *= q;
          q *= a2;
          float weight = weightL + weightH;
          vec2 offset = ${if (vertical) "vec2(0.0, i + weightH / weight)" else "vec2(i + weightH / weight, 0.0)"};

          vec2 newCoord = coord - offset;
          if (newCoord.x >= crop[0] && newCoord.y >= crop[1]) {
            result += weight * sampleContent(newCoord, repeatsEdge);
            weightSum += weight;
          }

          newCoord = coord + offset;
          if (newCoord.x <= crop[2] && newCoord.y <= crop[3]) {
            result += weight * sampleContent(newCoord, repeatsEdge);
            weightSum += weight;
          }
        } else { break; }
      }

      // Check if radius is odd
      if (r < maxRadius && mod(r, 2.0) == 1.0) {
        float weight = g;
        vec2 offset = ${if (vertical) "vec2(0.0, r)" else "vec2(r, 0.0)"};

        vec2 newCoord = coord - offset;
        if (newCoord.x >= crop[0] && newCoord.y >= crop[1]) {
          result += weight * sampleContent(newCoord, repeatsEdge);
          weightSum += weight;
        }

        newCoord = coord + offset;
        if (newCoord.x <= crop[2] && newCoord.y <= crop[3]) {
          result += weight * sampleContent(newCoord, repeatsEdge);
          weightSum += weight;
        }
      }

      return result / weightSum;
    }

    vec4 main(vec2 coord) {
      // Offset the coord for the mask, but coerce it to be at least 0, 0
      vec2 maskCoord = max(coord - maskOrigin, vec2(0.0, 0.0));
      float intensity = mask.eval(maskCoord).a;

      return blur(coord, mix(0.0, blurRadius, intensity));
    }
  """
        private const val COMBINED_NOISE_TINT_SKSL = """
  uniform shader content;
  uniform shader noise;
  uniform float noiseAlpha;
  layout(color) uniform half4 tintColor;

  half guardedDivide(half numerator, half denominator) {
    return denominator == 0.0 ? 0.0 : numerator / denominator;
  }

  half softLightComponent(half2 source, half2 destination) {
    if (2.0 * source.x <= source.y) {
      return guardedDivide(
        destination.x * destination.x * (source.y - 2.0 * source.x),
        destination.y
      ) + (1.0 - destination.y) * source.x
        + destination.x * (-source.y + 2.0 * source.x + 1.0);
    } else if (4.0 * destination.x <= destination.y) {
      half destinationSquared = destination.x * destination.x;
      half destinationCubed = destinationSquared * destination.x;
      half destinationAlphaSquared = destination.y * destination.y;
      half destinationAlphaCubed = destinationAlphaSquared * destination.y;
      return guardedDivide(
        destinationAlphaSquared
          * (source.x - destination.x * (3.0 * source.y - 6.0 * source.x - 1.0))
          + 12.0 * destination.y * destinationSquared * (source.y - 2.0 * source.x)
          - 16.0 * destinationCubed * (source.y - 2.0 * source.x)
          - destinationAlphaCubed * source.x,
        destinationAlphaSquared
      );
    } else {
      return destination.x * (source.y - 2.0 * source.x + 1.0)
        + source.x
        - sqrt(destination.y * destination.x) * (source.y - 2.0 * source.x)
        - destination.y * source.x;
    }
  }

  half4 softLight(half4 source, half4 destination) {
    if (destination.a == 0.0) {
      return source;
    }
    return half4(
      softLightComponent(source.ra, destination.ra),
      softLightComponent(source.ga, destination.ga),
      softLightComponent(source.ba, destination.ba),
      source.a + (1.0 - source.a) * destination.a
    );
  }

  half4 main(float2 coord) {
    half4 blurred = content.eval(coord);
    half4 noiseColor = noise.eval(coord) * noiseAlpha;
    half4 withNoise = softLight(noiseColor, blurred);
    half4 tint = tintColor.rgb1 * tintColor.a;
    return tint + withNoise * (1.0 - tintColor.a);
  }
"""
    }
}

/** [n] extended sRGB colours from their parts (red, green, blue, alpha each) as ColorLongs. For Android 8 and later. */
internal fun wideColors(n: Int, part: (Int) -> Float): LongArray? {
    if (Build.VERSION.SDK_INT < 26) return null
    val space = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.EXTENDED_SRGB)
    return LongArray(n) { android.graphics.Color.pack(part(4 * it), part(4 * it + 1), part(4 * it + 2), part(4 * it + 3).coerceIn(0f, 1f), space) }
}
