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

// Modified for MetalCompose: the parent of all embedded views; Swift places them.
package dev.metalcompose

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup

class NativeViews(context: Context) : ViewGroup(context) {
    init { clipChildren = false }
    override fun dispatchDraw(canvas: Canvas) {}
    override fun onDescendantInvalidated(child: View, target: View) {}
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
    override fun requestLayout() {}
}
