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
// Modified for SwiftMultiplatform: the half that asks the views around the ComposeView. The other half is in Swift.
package dev.swiftmultiplatform.ui.platform

import android.view.View
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import androidx.core.view.ViewCompat.TYPE_NON_TOUCH
import androidx.core.view.ViewCompat.TYPE_TOUCH
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

internal class NestedScrollInteropConnection(view: View) {
    private val nestedScrollChildHelper = NestedScrollingChildHelper(view).apply { isNestedScrollingEnabled = true }
    private val consumedScrollCache = IntArray(2)
    // Parents that look for a nested scrolling child (a bottom sheet) ask the view itself.
    init { ViewCompat.setNestedScrollingEnabled(view, true) }

    /** 0 before a scroll, 1 after it, 2 before a fling, 3 after it. Two floats: what the views took. */
    fun ask(kind: Int, x: Float, y: Float, consumedX: Float, consumedY: Float, isTouch: Boolean): Long = when (kind) {
        0, 1 -> scroll(kind == 0, x, y, consumedX, consumedY, if (isTouch) TYPE_TOUCH else TYPE_NON_TOUCH)
        2 -> if (nestedScrollChildHelper.dispatchNestedPreFling(-x, -y) || nestedScrollChildHelper.dispatchNestedFling(-x, -y, true)) pack(x, y) else 0L
        else -> {
            for (type in intArrayOf(TYPE_TOUCH, TYPE_NON_TOUCH)) if (nestedScrollChildHelper.hasNestedScrollingParent(type)) nestedScrollChildHelper.stopNestedScroll(type)
            0L
        }
    }

    private fun scroll(pre: Boolean, x: Float, y: Float, consumedX: Float, consumedY: Float, type: Int): Long {
        if (!nestedScrollChildHelper.startNestedScroll(axes(x, y), type)) return 0L
        consumedScrollCache.fill(0)
        val dx = toView(x); val dy = toView(y)
        if (pre) nestedScrollChildHelper.dispatchNestedPreScroll(dx, dy, consumedScrollCache, null, type)
        else nestedScrollChildHelper.dispatchNestedScroll(toView(consumedX), toView(consumedY), dx, dy, null, type, consumedScrollCache)
        return pack(taken(dx, consumedScrollCache[0], x), taken(dy, consumedScrollCache[1], y))
    }

    /** Views count in whole pixels: what rounding dropped goes to a view that took something. */
    private fun taken(d: Int, consumed: Int, available: Float): Float {
        val overflow = if (consumed == 0) 0f else available + d
        return if (available >= 0) (overflow - consumed).coerceAtMost(available) else (overflow - consumed).coerceAtLeast(available)
    }
    private fun toView(offset: Float) = -offset.roundToInt()
    private fun axes(x: Float, y: Float) =
        (if (x.absoluteValue >= 0.5f) ViewCompat.SCROLL_AXIS_HORIZONTAL else 0) or (if (y.absoluteValue >= 0.5f) ViewCompat.SCROLL_AXIS_VERTICAL else 0)
    private fun pack(x: Float, y: Float): Long = (x.toRawBits().toLong() shl 32) or (y.toRawBits().toLong() and 0xffffffffL)
}
