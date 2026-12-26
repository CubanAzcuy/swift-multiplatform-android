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

// Modified for SwiftMultiplatform: what our view asks of a layer, on Android 9 only (Compose's goes back to Android 6).
package dev.swiftmultiplatform.ui.platform

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.view.DisplayListCanvas
import android.view.RenderNode
import android.view.View

/** The layer on Android 9, where RenderNode is there but hidden: compiled against stubs/, as Compose does with its ui-android-stubs. */
internal class RenderNodeApi23(name: String, owner: View) : DeviceRenderNode() {
    private val node = RenderNode.create(name, owner)
    // The hidden class can't be asked for its place.
    override var left = 0; private set
    override var top = 0; private set
    override var width = 0; private set
    override var height = 0; private set
    override var elevation = 0f; private set
    init {
        // An app made for Android 9 or later may not call all of these there: it has to fail here, for views to take over.
        if (needToValidateAccess) {
            setTransform(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 0f); setRotation3D(0f, 0f, 8f); setClipRect(null); setClipToOutline(false); setOutline(null)
            setShadowColors(-0x1000000, -0x1000000); setCompositing(false, null, true); setPosition(0, 0, 0, 0); node.isValid; node.discardDisplayList()
            needToValidateAccess = false
        }
        node.setClipToBounds(false)
    }
    private companion object { var needToValidateAccess = true }
    override val hasDisplayList get() = node.isValid
    override fun setPosition(left: Int, top: Int, right: Int, bottom: Int) {
        this.left = left; this.top = top; width = right - left; height = bottom - top
        node.setLeftTopRightBottom(left, top, right, bottom)
    }
    override fun setTransform(translationX: Float, translationY: Float, scaleX: Float, scaleY: Float, rotationZ: Float, pivotX: Float, pivotY: Float, alpha: Float, elevation: Float) {
        val n = node
        n.setTranslationX(translationX); n.setTranslationY(translationY); n.setScaleX(scaleX); n.setScaleY(scaleY); n.setRotation(rotationZ)
        n.setPivotX(pivotX); n.setPivotY(pivotY); n.setAlpha(alpha); n.setElevation(elevation); this.elevation = elevation
    }
    // Camera distance was negated in older API levels.
    override fun setRotation3D(rotationX: Float, rotationY: Float, cameraDistance: Float) { node.setRotationX(rotationX); node.setRotationY(rotationY); node.setCameraDistance(-cameraDistance) }
    override fun setClipToBounds(clip: Boolean) { node.setClipToBounds(clip) }
    override fun setClipRect(rect: Rect?) { node.setClipBounds(rect) }
    override fun setClipToOutline(clip: Boolean) { node.setClipToOutline(clip) }
    override fun setOutline(outline: Outline?) { node.setOutline(outline) }
    override fun setShadowColors(ambient: Int, spot: Int) { node.setAmbientShadowColor(ambient); node.setSpotShadowColor(spot) }
    override fun setCompositing(offscreen: Boolean, paint: Paint?, overlaps: Boolean) {
        node.setLayerType(if (offscreen) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE); node.setLayerPaint(paint)
        node.setHasOverlappingRendering(overlaps)
    }
    override fun record(recording: Recording) { val canvas = node.start(width, height); try { recording.draw(canvas) } finally { node.end(canvas) } }
    override fun drawInto(canvas: Canvas) = (canvas as DisplayListCanvas).drawRenderNode(node)
    override fun discardDisplayList() = node.discardDisplayList()
}
