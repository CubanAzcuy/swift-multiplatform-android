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

// Modified for SwiftMultiplatform: what our view asks of a layer, in place of Compose's whole interface.
package dev.swiftmultiplatform.ui.platform

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.view.View

/** A layer's drawing and its place: the system's RenderNode, which has a public class from Android 10 and a hidden one before. */
internal abstract class DeviceRenderNode {
    abstract val left: Int
    abstract val top: Int
    abstract val width: Int
    abstract val height: Int
    abstract val elevation: Float
    abstract val hasDisplayList: Boolean
    abstract fun setPosition(left: Int, top: Int, right: Int, bottom: Int)
    /** Everything Swift sends with a layer's place. */
    abstract fun setTransform(translationX: Float, translationY: Float, scaleX: Float, scaleY: Float, rotationZ: Float, pivotX: Float, pivotY: Float, alpha: Float, elevation: Float)
    abstract fun setRotation3D(rotationX: Float, rotationY: Float, cameraDistance: Float)
    abstract fun setClipToBounds(clip: Boolean)
    abstract fun setClipRect(rect: Rect?)
    abstract fun setClipToOutline(clip: Boolean)
    abstract fun setOutline(outline: Outline?)
    abstract fun setShadowColors(ambient: Int, spot: Int)
    /** applyCompositingStrategy: a layer of its own with [paint], and whether what is in it overlaps. */
    abstract fun setCompositing(offscreen: Boolean, paint: Paint?, overlaps: Boolean)
    abstract fun beginRecording(): Canvas
    abstract fun endRecording()
    abstract fun drawInto(canvas: Canvas)
    abstract fun discardDisplayList()

    companion object {
        fun create(name: String, owner: View): DeviceRenderNode = if (Build.VERSION.SDK_INT >= 29) RenderNodeApi29(name) else RenderNodeApi23(name, owner)
    }
}
