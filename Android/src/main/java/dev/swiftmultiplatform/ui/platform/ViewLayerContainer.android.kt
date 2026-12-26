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

// Modified for SwiftMultiplatform: one class, for the layers of RenderNodeView.
package dev.swiftmultiplatform.ui.platform

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent

/** Holds the views that stand for layers ([ViewLayer]). Nothing of it is drawn or laid out by Android: ComposeView does that. */
internal class ViewLayerContainer(context: Context) : ViewGroup(context) {
    init { clipChildren = false; clipToPadding = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(0, 0)
    @SuppressLint("MissingSuperCall") override fun requestLayout() {}
    override fun forceLayout() {}
    @Deprecated("Android's") override fun invalidateChildInParent(location: IntArray?, dirty: Rect?): ViewParent? = null
    /** ComposeView draws again by itself when something changed. */
    @SuppressLint("MissingSuperCall") override fun onDescendantInvalidated(child: View, target: View) {}
    override fun dispatchDraw(canvas: Canvas) {}
    /** Hides ViewGroup's own, which would bring the display lists up to date (see consumer-rules.pro). */
    @Suppress("unused") protected fun dispatchGetDisplayList() {}
    /** They are no one else's business: transitions, searches. */
    override fun getChildCount(): Int = 0
    fun drawLayer(canvas: Canvas, view: View) { super.drawChild(canvas, view, view.drawingTime) }
}
