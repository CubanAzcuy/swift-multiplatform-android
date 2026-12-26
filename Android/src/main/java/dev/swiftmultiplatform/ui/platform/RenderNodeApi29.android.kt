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

// Modified for SwiftMultiplatform: what our view asks of a layer.
package dev.swiftmultiplatform.ui.platform

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderNode
import androidx.annotation.RequiresApi

/** The layer on Android 10 and later. */
@RequiresApi(29)
internal class RenderNodeApi29(name: String) : DeviceRenderNode() {
    val node = RenderNode(name)
    override val left get() = node.left
    override val top get() = node.top
    override val width get() = node.width
    override val height get() = node.height
    override val elevation get() = node.elevation
    override val hasDisplayList get() = node.hasDisplayList()
    override fun setPosition(left: Int, top: Int, right: Int, bottom: Int) { node.setPosition(left, top, right, bottom) }
    override fun setTransform(translationX: Float, translationY: Float, scaleX: Float, scaleY: Float, rotationZ: Float, pivotX: Float, pivotY: Float, alpha: Float, elevation: Float) {
        val n = node
        n.translationX = translationX; n.translationY = translationY; n.scaleX = scaleX; n.scaleY = scaleY; n.rotationZ = rotationZ
        n.pivotX = pivotX; n.pivotY = pivotY; n.alpha = alpha; n.elevation = elevation
    }
    override fun setRotation3D(rotationX: Float, rotationY: Float, cameraDistance: Float) { node.rotationX = rotationX; node.rotationY = rotationY; node.setCameraDistance(cameraDistance) }
    override fun setClipToBounds(clip: Boolean) { node.clipToBounds = clip }
    override fun setClipRect(rect: Rect?) { node.setClipRect(rect) }
    override fun setClipToOutline(clip: Boolean) { node.clipToOutline = clip }
    override fun setOutline(outline: Outline?) { node.setOutline(outline) }
    override fun setShadowColors(ambient: Int, spot: Int) { node.ambientShadowColor = ambient; node.spotShadowColor = spot }
    override fun setCompositing(offscreen: Boolean, paint: Paint?, overlaps: Boolean) { node.setUseCompositingLayer(offscreen, paint); node.setHasOverlappingRendering(overlaps) }
    override fun record(recording: Recording) { val canvas = node.beginRecording(); try { recording.draw(canvas) } finally { node.endRecording() } }
    override fun drawInto(canvas: Canvas) = canvas.drawRenderNode(node)
    override fun discardDisplayList() = node.discardDisplayList()
}
