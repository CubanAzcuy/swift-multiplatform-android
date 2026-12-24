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

// Modified for SwiftMultiplatform: the parent of all embedded views; Swift places them.
package dev.swiftmultiplatform

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup

class NativeViews(context: Context) : ViewGroup(context) {
    init { clipChildren = false }
    private fun holders() = (0 until childCount).map { getChildAt(it) as ViewHolder }
    override fun dispatchDraw(canvas: Canvas) {}
    /** The holder has asked for a new drawing already. */
    override fun onDescendantInvalidated(child: View, target: View) {}
    /** Swift lays the views out. This is for when Android forces a layout on all views: it clears their flags. */
    override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h)); for (h in holders()) h.remeasure() }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { for (h in holders()) h.layout(h.left, h.top, h.right, h.bottom) }
    /** Touches come through Swift's pointer input. */
    override fun dispatchTouchEvent(e: android.view.MotionEvent) = true
    override fun shouldDelayChildPressedState() = false
    /** A view wants another size: Swift measures it again. No call to super, or the whole host would be laid out. */
    override fun requestLayout() {
        for (h in holders()) if (h.isLayoutRequested) Bridge.viewWantsLayout(h.viewId)
    }
}
