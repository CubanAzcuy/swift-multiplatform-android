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

// Modified for MetalCompose: a small version so far: it records one Android view for Swift's list. AndroidView itself is still to be ported.
package dev.metalcompose

import android.content.Context
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup

class ViewHolder(context: Context, val view: View, private val host: ComposeView) : ViewGroup(context) {
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(info); host.accessibility.describeHolder(this, info) }
    val node = RenderNode("view")
    var dirty = true
    private var drawing = false
    init { clipChildren = false; addView(view); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    fun recordIfNeeded() {
        if (!dirty && node.hasDisplayList()) return
        dirty = false
        node.setPosition(0, 0, width, height)
        val c = node.beginRecording()
        drawing = true
        try { draw(c) } finally { drawing = false; node.endRecording() }
    }
    override fun onMeasure(w: Int, h: Int) { view.measure(w, h); setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h)) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = view.layout(0, 0, r - l, b - t)
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (drawing) postOnAnimation { dirty = true; host.invalidate() } else { dirty = true; host.invalidate() }
    }
}
