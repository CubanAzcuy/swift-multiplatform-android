/*
 * Copyright 2024 The Android Open Source Project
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

// Modified for SwiftMultiplatform: ViewLayer and GraphicsViewLayer for what our view asks of a layer.
package dev.swiftmultiplatform.ui.platform

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewOutlineProvider

private class ViewLayer(context: Context) : View(context) {
    var recording: DeviceRenderNode.Recording? = null
    var layerOutline: Outline? = null
    /** Whether Android has the drawing: it drops it when the view leaves the window. */
    var isRecorded = false
    /** Its drawing would be asked for again if it were drawn now. */
    var isStale = true
    var overlaps = true
    init { outlineProvider = LayerOutlineProvider; setWillNotDraw(true) }       // no background and no onDraw: straight to dispatchDraw
    override fun hasOverlappingRendering() = overlaps
    override fun dispatchDraw(canvas: Canvas) { recording?.draw(canvas); isRecorded = true; isStale = false }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
    override fun forceLayout() {}
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); isRecorded = false; isStale = true }
    private object LayerOutlineProvider : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) { (view as ViewLayer).layerOutline?.let { outline.set(it) } }
    }
}

/** The layer where Android 9 keeps its RenderNode from the app: a view, whose own RenderNode does the work. */
internal class RenderNodeView(private val container: ViewLayerContainer) : DeviceRenderNode() {
    private val view = ViewLayer(container.context)
    init { container.addView(view) }
    override val left get() = view.left
    override val top get() = view.top
    override val width get() = view.width
    override val height get() = view.height
    override val elevation get() = view.elevation
    override val hasDisplayList get() = view.isRecorded
    override val isStale get() = view.isStale
    override fun setPosition(left: Int, top: Int, right: Int, bottom: Int) {
        if (right - left == view.width && bottom - top == view.height) {
            if (left != view.left) view.offsetLeftAndRight(left - view.left)
            if (top != view.top) view.offsetTopAndBottom(top - view.top)
        } else { view.layout(left, top, right, bottom); view.isStale = true; updateClipBounds() }
    }
    override fun setTransform(translationX: Float, translationY: Float, scaleX: Float, scaleY: Float, rotationZ: Float, pivotX: Float, pivotY: Float, alpha: Float, elevation: Float) {
        val v = view
        v.translationX = translationX; v.translationY = translationY; v.scaleX = scaleX; v.scaleY = scaleY; v.rotation = rotationZ
        v.pivotX = pivotX; v.pivotY = pivotY; v.alpha = alpha; v.elevation = elevation
    }
    override fun setRotation3D(rotationX: Float, rotationY: Float, cameraDistance: Float) {
        view.rotationX = rotationX; view.rotationY = rotationY; view.cameraDistance = cameraDistance * container.resources.displayMetrics.densityDpi
    }
    private var clipToBounds = false
    private var clipRect: Rect? = null
    private fun updateClipBounds() { view.clipBounds = clipRect ?: if (clipToBounds) Rect(0, 0, view.width, view.height) else null }
    override fun setClipToBounds(clip: Boolean) { if (clip != clipToBounds) { clipToBounds = clip; updateClipBounds() } }
    override fun setClipRect(rect: Rect?) { if (rect != clipRect) { clipRect = rect?.let { Rect(it) }; updateClipBounds() } }
    override fun setClipToOutline(clip: Boolean) { if (view.clipToOutline != clip) view.clipToOutline = clip }
    override fun setOutline(outline: Outline?) { if (outline == null && view.layerOutline == null) return; view.layerOutline = outline; view.invalidateOutline() }
    override fun setShadowColors(ambient: Int, spot: Int) { view.outlineAmbientShadowColor = ambient; view.outlineSpotShadowColor = spot }
    override fun setCompositing(offscreen: Boolean, paint: Paint?, overlaps: Boolean) {
        val type = if (offscreen) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (type != view.layerType || overlaps != view.overlaps) view.isStale = true
        view.overlaps = overlaps; view.setLayerType(type, if (offscreen) paint else null)
    }
    override fun record(recording: Recording) {
        view.recording = recording
        if (view.parent == null) container.addView(view)
        if (!view.isAttachedToWindow) { view.isRecorded = false; return }       // recorded when the window is there
        // Or Android skips a view whose drawing it takes to be up to date.
        view.visibility = View.INVISIBLE; view.visibility = View.VISIBLE
        // It casts the canvas to its own class, but only after it has asked the view for its drawing.
        try { container.drawLayer(PlaceholderCanvas, view) } catch (_: ClassCastException) {}
    }
    override fun drawInto(canvas: Canvas) { if (view.isAttachedToWindow) container.drawLayer(canvas, view) }
    override fun discardDisplayList() { container.removeViewInLayout(view); view.recording = null; view.isRecorded = false; view.isStale = true }

    override fun windowReturned() { view.isRecorded = false; view.isStale = true }

    private object PlaceholderCanvas : Canvas() { override fun isHardwareAccelerated() = true }
}
