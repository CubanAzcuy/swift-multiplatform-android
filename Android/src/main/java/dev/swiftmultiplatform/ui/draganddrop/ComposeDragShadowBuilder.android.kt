/*
 * Copyright 2023 The Android Open Source Project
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
// Modified for SwiftMultiplatform: the picture is drawn before, by Swift.
package dev.swiftmultiplatform.ui.draganddrop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.view.View

/** Draws a drag and drop shadow, with the finger in its middle. */
internal class ComposeDragShadowBuilder(private val picture: Bitmap) : View.DragShadowBuilder() {
    override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
        outShadowSize.set(picture.width, picture.height)
        outShadowTouchPoint.set(outShadowSize.x / 2, outShadowSize.y / 2)
    }

    override fun onDrawShadow(canvas: Canvas) {
        val b = if (picture.config == Bitmap.Config.HARDWARE && !canvas.isHardwareAccelerated) picture.copy(Bitmap.Config.ARGB_8888, false) else picture
        b.density = Bitmap.DENSITY_NONE
        canvas.drawBitmap(b, 0f, 0f, null)
    }
}
