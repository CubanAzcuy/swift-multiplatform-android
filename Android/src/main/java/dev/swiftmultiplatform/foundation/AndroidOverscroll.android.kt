/*
 * Copyright 2021 The Android Open Source Project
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
// Modified for SwiftMultiplatform: EdgeEffectWrapper, StretchOverscrollNode and GlowOverscrollNode, for the layers Swift describes. When to pull,
// absorb and release is decided in AndroidOverscroll.android.swift.
package dev.swiftmultiplatform.foundation

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Build
import android.util.SparseArray
import android.widget.EdgeEffect
import dev.swiftmultiplatform.foundation.EdgeEffectCompat.absorbToRelaxIfNeeded
import dev.swiftmultiplatform.foundation.EdgeEffectCompat.distanceCompat
import dev.swiftmultiplatform.foundation.EdgeEffectCompat.onAbsorbCompat
import dev.swiftmultiplatform.foundation.EdgeEffectCompat.onPullDistanceCompat
import dev.swiftmultiplatform.foundation.EdgeEffectCompat.onReleaseWithOppositeDelta
import kotlin.math.roundToInt

private const val LEFT = 0
private const val TOP = 1
private const val RIGHT = 2
private const val BOTTOM = 3

/** The effects by the numbers Swift gave them. */
internal object OverscrollEffects {
    private val all = SparseArray<EdgeEffects>()
    operator fun get(id: Int): EdgeEffects? = all[id]
    fun remove(id: Int) = all.remove(id)

    fun change(context: Context, id: Int, what: Int, side: Int, a: Float, b: Float): Float {
        val e = all[id] ?: EdgeEffects(context).also { all.put(id, it) }
        when (what) {
            0 -> { e.across[side] = b; return e.getOrCreate(side).onPullDistanceCompat(a, b) }
            1 -> return e.effects[side]?.distanceCompat ?: 0f
            2 -> e.getOrCreate(side).onAbsorbCompat(a.roundToInt())
            3 -> e.effects[side]?.onRelease()
            4 -> return if (e.effects[side]?.isFinished != false) 1f else 0f
            5 -> e.effects[side]?.finish()
            6 -> e.effects[side]?.onReleaseWithOppositeDelta(a)
            7 -> e.onInvalidate?.invoke()
            8 -> return e.getOrCreate(side).absorbToRelaxIfNeeded(a, b, context.resources.displayMetrics.density)
            9 -> e.color = (a.toInt() shl 16) or b.toInt()
            10 -> e.glowPadding[side] = a
        }
        return 0f
    }
}

internal class EdgeEffects(private val context: Context) {
    val effects = arrayOfNulls<EdgeEffect>(4)
    /**
     * Stretch is bound to a render node, so an effect that is not drawn in one frame keeps bending it: what each edge added is taken
     * back by one of the opposite edge in the next frame.
     */
    private val negations = arrayOfNulls<EdgeEffect>(4)
    /** The glow's, before Android 12. Told before the first edge is made. */
    var color = 0xff666666.toInt()
    /** Where the glow begins at each edge, in pixels. */
    val glowPadding = FloatArray(4)
    /** Where the finger is along each edge, as last pulled. */
    val across = FloatArray(4) { 0.5f }
    /** Asks for the layer to be drawn again. */
    var onInvalidate: (() -> Unit)? = null
    private var width = 0
    private var height = 0
    private var renderNode: RenderNode? = null

    fun finishAll() { for (s in 0..3) { effects[s]?.finish(); negations[s]?.finish() } }
    fun getOrCreate(side: Int) = effects[side] ?: create(side).also { effects[side] = it }
    private fun create(side: Int) = EdgeEffectCompat.create(context).apply {
        color = this@EdgeEffects.color
        size(this, side)
    }
    private fun size(e: EdgeEffect, side: Int) {
        if (width > 0 && height > 0) if (side == TOP || side == BOTTOM) e.setSize(width, height) else e.setSize(height, width)
    }

    private fun updateSize(w: Int, h: Int) {
        if (w == width && h == height) return
        val first = width == 0 && height == 0
        width = w; height = h
        for (s in 0..3) { effects[s]?.let { size(it, s) }; negations[s]?.let { size(it, s) } }
        if (!first) for (e in effects) e?.onRelease()
    }
    private fun isAnimating(s: Int) = effects[s]?.isFinished == false
    private fun isStretched(e: EdgeEffect?) = e != null && e.distanceCompat != 0f
    private fun draws(a: Int, b: Int) = isAnimating(a) || isAnimating(b) || isStretched(negations[a]) || isStretched(negations[b])

    /** Draws `content` with the effect. Returns whether it goes on moving. */
    inline fun draw(canvas: Canvas, w: Int, h: Int, content: (Canvas) -> Unit): Boolean {
        updateSize(w, h)
        // A software canvas draws no RenderNode, and no edge effect (Compose's check).
        if (w == 0 || h == 0 || !canvas.isHardwareAccelerated) {
            // Nothing will draw them out, so they end here (finishAll).
            if (w > 0 && h > 0) finishAll()
            content(canvas); return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) { content(canvas); return drawGlow(canvas) }
        val node = begin()
        if (node == null) { content(canvas); return false }
        val room = room()
        // Room across the scroll axis, or shadows would be cut off at the sides (MaxSupportedElevation).
        val left = if (draws(LEFT, RIGHT)) 0 else room
        val top = if (draws(TOP, BOTTOM)) 0 else room
        node.setPosition(0, 0, w + left * 2, h + top * 2)
        val recording = node.beginRecording()
        val moves = drawStretch(recording)
        recording.translate(left.toFloat(), top.toFloat())
        content(recording)
        node.endRecording()
        canvas.save(); canvas.translate(-left.toFloat(), -top.toFloat()); canvas.drawRenderNode(node); canvas.restore()
        return moves
    }
    private fun room() = (30 * context.resources.displayMetrics.density).roundToInt()
    private fun begin(): RenderNode? =
        if (!draws(LEFT, RIGHT) && !draws(TOP, BOTTOM)) null
        else renderNode ?: RenderNode("AndroidEdgeEffectOverscrollEffect").also { renderNode = it }

    private fun drawStretch(canvas: Canvas): Boolean {
        var moves = false
        for (s in 0..3) {
            val opposite = (s + 2) % 4
            negations[s]?.let { if (isStretched(it)) { rotated(opposite, it, canvas); it.finish() } }
            val e = effects[s]
            if (e != null && !e.isFinished) {
                moves = rotated(s, e, canvas) || moves
                if (isStretched(e)) (negations[s] ?: create(opposite).also { negations[s] = it }).onPullDistanceCompat(e.distanceCompat, across[s])
            }
        }
        return moves
    }
    private fun rotated(side: Int, e: EdgeEffect, canvas: Canvas): Boolean {
        if (side == TOP) return e.draw(canvas)
        canvas.save(); canvas.rotate(when (side) { LEFT -> 270f; RIGHT -> 90f; else -> 180f })
        val moves = e.draw(canvas)
        canvas.restore()
        return moves
    }

    private fun drawGlow(canvas: Canvas): Boolean {
        var moves = false
        for (s in 0..3) {
            val e = effects[s] ?: continue
            if (e.isFinished) continue
            canvas.save()
            when (s) {
                LEFT -> { canvas.rotate(270f); canvas.translate(-height.toFloat(), glowPadding[LEFT]) }
                TOP -> canvas.translate(0f, glowPadding[TOP])
                RIGHT -> { canvas.rotate(90f); canvas.translate(0f, glowPadding[RIGHT] - width) }
                BOTTOM -> { canvas.rotate(180f); canvas.translate(-width.toFloat(), glowPadding[BOTTOM] - height) }
            }
            moves = e.draw(canvas) || moves
            canvas.restore()
        }
        return moves
    }
}
