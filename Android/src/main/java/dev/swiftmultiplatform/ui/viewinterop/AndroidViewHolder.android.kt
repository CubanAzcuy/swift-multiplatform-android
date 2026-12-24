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

// Modified for SwiftMultiplatform: the view half. Its LayoutNode, the pointer filter and the nested scroll dispatcher are in Swift
// (AndroidView.android.swift), and Android's own nested scrolling calls stand in for androidx.core's.
package dev.swiftmultiplatform

import android.content.Context
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.Region
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets

class ViewHolder(context: Context, val view: View, private val host: ComposeView, val viewId: Int) : ViewGroup(context) {
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(info); host.accessibility.describeHolder(this, info) }
    val node = RenderNode("view")
    var dirty = true
    private var drawing = false
    private var lastWidthSpec = UNMEASURED; private var lastHeightSpec = UNMEASURED
    private val location = IntArray(2)
    private var insets: WindowInsets? = null
    init { clipChildren = false; isSaveFromParentEnabled = false; addView(view); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    fun recordIfNeeded() {
        if (!dirty && node.hasDisplayList()) return
        dirty = false
        node.setPosition(0, 0, width, height)
        val c = node.beginRecording()
        drawing = true
        try { if (view.visibility != GONE) draw(c) } finally { drawing = false; node.endRecording() }
    }

    // Measuring. AndroidViewHolder's MeasurePolicy, which Swift calls.
    override fun onMeasure(w: Int, h: Int) {
        if (view.parent !== this) { setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h)); return }
        if (view.visibility == GONE) { setMeasuredDimension(0, 0); return }
        view.measure(w, h)
        setMeasuredDimension(view.measuredWidth, view.measuredHeight)
        lastWidthSpec = w; lastHeightSpec = h
    }
    fun remeasure() { if (lastWidthSpec != UNMEASURED && lastHeightSpec != UNMEASURED) measure(lastWidthSpec, lastHeightSpec) }
    /** [INFINITY] as a maximum means no limit. The answer has the width in its upper half. */
    fun measureFor(minW: Int, maxW: Int, minH: Int, maxH: Int): Long {
        if (minW != 0) view.minimumWidth = minW
        if (minH != 0) view.minimumHeight = minH
        val p = layoutParams
        measure(obtainMeasureSpec(minW, maxW, p.width), obtainMeasureSpec(minH, maxH, p.height))
        return measuredWidth.toLong() shl 32 or measuredHeight.toLong()
    }
    /** Intersects constraints and the view's LayoutParams to obtain the suitable MeasureSpec for measuring the view. */
    private fun obtainMeasureSpec(min: Int, max: Int, preferred: Int): Int = when {
        // Fixed size due to fixed size layout param or fixed constraints.
        preferred >= 0 || min == max -> MeasureSpec.makeMeasureSpec(preferred.coerceIn(min, max), MeasureSpec.EXACTLY)
        // Wrap content layout param with finite max constraint. If it is infinite, the child is measured with UNSPECIFIED.
        preferred == LayoutParams.WRAP_CONTENT && max != INFINITY -> MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST)
        // Match parent layout param, so we force the child to fill the available space.
        preferred == LayoutParams.MATCH_PARENT && max != INFINITY -> MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY)
        else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    }
    override fun getLayoutParams(): LayoutParams = view.layoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = view.layout(0, 0, r - l, b - t)
    /** Swift's place for it, in the host's pixels. */
    fun placeAt(x: Int, y: Int, w: Int, h: Int) {
        val moved = x != left || y != top
        if (measuredWidth != w || measuredHeight != h) measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        if (width != w || height != h || isLayoutRequested) { layout(x, y, x + w, y + h); dirty = true } else { offsetLeftAndRight(x - left); offsetTopAndBottom(y - top) }
        // If no parent consumed them, moving changes the insets that are left for the view.
        if (moved) insets?.let { if (it.hasInsets()) view.dispatchApplyWindowInsets(insetToLayoutPosition(it)) }
    }

    // Drawing.
    override fun onDescendantInvalidated(child: View, target: View) { super.onDescendantInvalidated(child, target); invalidateOrDefer() }
    private fun invalidateOrDefer() {
        // While drawing, the next frame does it, so that the same content isn't drawn several times in one frame.
        if (drawing) view.postOnAnimation { dirty = true; host.invalidate() } else { dirty = true; host.invalidate() }
    }
    /**
     * Always mark the region of the view to not be transparent, to disable an optimisation which would otherwise cause buggy
     * drawing: what Compose draws on top of a SurfaceView would sometimes not be displayed.
     */
    override fun gatherTransparentRegion(region: Region?): Boolean {
        if (region == null) return true
        getLocationInWindow(location)
        region.op(location[0], location[1], location[0] + width, location[1] + height, Region.Op.DIFFERENCE)
        return true
    }

    // Touch.
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) { host.mine { Bridge.viewDisallowsIntercept(viewId, disallow) }; super.requestDisallowInterceptTouchEvent(disallow) }
    override fun shouldDelayChildPressedState() = true
    private var downLeft = 0; private var downTop = 0
    fun touch(e: MotionEvent, cancel: Boolean): Boolean {
        val c = MotionEvent.obtain(e)
        if (cancel) c.action = MotionEvent.ACTION_CANCEL
        // Seen from where the view was when the finger came down: when its own scrolling moves the containers around it, a
        // collapsing header for example, the view would otherwise lose that much of the finger's way.
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { downLeft = left; downTop = top }
        c.offsetLocation(-downLeft.toFloat(), -downTop.toFloat())
        return dispatchTouchEvent(c).also { c.recycle() }
    }
    override fun requestChildRectangleOnScreen(child: View, r: Rect, immediate: Boolean): Boolean {
        host.mine { Bridge.viewIntoView(viewId, r.left, r.top, r.right, r.bottom) }
        return true     // Compose doesn't tell whether this caused a scroll
    }

    // Nested scrolling: the view scrolls inside Compose's scrolling containers.
    override fun onStartNestedScroll(child: View, target: View, axes: Int) = axes and (SCROLL_AXIS_VERTICAL or SCROLL_AXIS_HORIZONTAL) != 0
    override fun onNestedPreScroll(target: View, dx: Int, dy: Int, consumed: IntArray) {
        if (!isNestedScrollingEnabled) return
        val c = host.mine { Bridge.viewScroll(viewId, true, 0, 0, dx, dy) }
        consumed[0] = (c shr 32).toInt(); consumed[1] = c.toInt()
    }
    override fun onNestedScroll(target: View, dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int) {
        if (isNestedScrollingEnabled) host.mine { Bridge.viewScroll(viewId, false, dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed) }
    }
    override fun onNestedPreFling(target: View, vx: Float, vy: Float): Boolean { if (isNestedScrollingEnabled) host.mine { Bridge.viewFling(viewId, true, false, vx, vy) }; return false }
    override fun onNestedFling(target: View, vx: Float, vy: Float, consumed: Boolean): Boolean { if (isNestedScrollingEnabled) host.mine { Bridge.viewFling(viewId, false, consumed, vx, vy) }; return false }
    override fun isNestedScrollingEnabled() = view.isNestedScrollingEnabled

    // Insets: what is left of them where the view stands.
    override fun dispatchApplyWindowInsets(i: WindowInsets): WindowInsets { insets = i; super.dispatchApplyWindowInsets(insetToLayoutPosition(i)); return i }
    private fun insetToLayoutPosition(i: WindowInsets): WindowInsets =
        if (!i.hasInsets()) i else i.inset(maxOf(left, 0), maxOf(top, 0), maxOf(host.width - right, 0), maxOf(host.height - bottom, 0))

    companion object {
        const val INFINITY = Int.MAX_VALUE
        private const val UNMEASURED = Int.MIN_VALUE
    }
}
