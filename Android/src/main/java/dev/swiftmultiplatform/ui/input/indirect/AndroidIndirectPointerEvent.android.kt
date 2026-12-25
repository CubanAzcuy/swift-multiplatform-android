/*
 * Copyright 2025 The Android Open Source Project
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

// Modified for SwiftMultiplatform: the Android half. The event's numbers go to Swift, which makes Compose's IndirectPointerEvent of them;
// the swipe that moves the focus (AndroidComposeView's IndirectPointerNavigationGestureDetector) stays here.
package dev.swiftmultiplatform.ui.input.indirect

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import dev.swiftmultiplatform.Bridge
import kotlin.math.abs

internal class IndirectPointers(private val view: View) {
    private var axis = NONE
    private var ignoreCurrentGestureStream = false
    private val detector by lazy {
        GestureDetector(view.context, object : GestureDetector.OnGestureListener {
            override fun onDown(e: MotionEvent) = true
            override fun onShowPress(e: MotionEvent) {}
            override fun onSingleTapUp(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float) = true
            override fun onLongPress(e: MotionEvent) {}
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (ignoreCurrentGestureStream) return true
                if (axis == X && abs(velocityX) > abs(velocityY)) Bridge.moveFocus(velocityX > 0f)
                else if (axis == Y && abs(velocityY) > abs(velocityX)) Bridge.moveFocus(velocityY > 0f)
                return true
            }
        }, view.handler)
    }

    fun dispatch(e: MotionEvent) {
        // AndroidComposeView.isBadMotionEvent, as for a finger's events.
        for (i in 0 until e.pointerCount) if (!e.getX(i).isFinite() || !e.getY(i).isFinite()) return
        val eventAxis = primaryAxis(e)
        val w = Bridge.words
        for (i in 0 until e.pointerCount) {
            val o = i * 4
            w.put(o, e.getPointerId(i)); w.put(o + 1, e.getX(i).toRawBits()); w.put(o + 2, e.getY(i).toRawBits()); w.put(o + 3, e.getPressure(i).toRawBits())
        }
        val at = e.pointerCount * 4
        val samples = minOf(e.historySize, 100)
        w.put(at, samples)
        for (j in 0 until samples) {
            val o = at + 1 + j * (1 + e.pointerCount * 2)
            val h = e.historySize - samples + j
            w.put(o, (e.eventTime - e.getHistoricalEventTime(h)).toInt())
            for (i in 0 until e.pointerCount) { w.put(o + 1 + i * 2, e.getHistoricalX(i, h).toRawBits()); w.put(o + 2 + i * 2, e.getHistoricalY(i, h).toRawBits()) }
        }
        current = e
        val consumed = try { Bridge.indirect(e.actionMasked, e.getPointerId(e.actionIndex), e.pointerCount, e.eventTime, eventAxis) } finally { current = null }
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { cancel(); return }
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { axis = eventAxis; ignoreCurrentGestureStream = false }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (consumed) cancel()
        }
        detector.onTouchEvent(e)
    }

    private fun cancel() { axis = NONE; ignoreCurrentGestureStream = true }

    /** indirectPrimaryDirectionalScrollAxis */
    private fun primaryAxis(e: MotionEvent): Int {
        val device = e.device ?: return NONE
        val x = device.getMotionRange(MotionEvent.AXIS_X); val y = device.getMotionRange(MotionEvent.AXIS_Y)
        if (x != null && y == null) return X
        if (y != null && x == null) return Y
        if (x != null && y != null) {
            val xr = x.range; val yr = y.range
            if (xr > yr && (yr == 0f || xr / yr >= RATIO_CUTOFF)) return X
            if (yr > xr && (xr == 0f || yr / xr >= RATIO_CUTOFF)) return Y
        }
        return NONE
    }

    companion object {
        private var current: MotionEvent? = null
        /** IndirectPointerEvent.nativeEvent: the event that Swift is being told about. */
        @JvmStatic fun current(): MotionEvent? = current
        const val NONE = 0; const val X = 1; const val Y = 2
        const val RATIO_CUTOFF = 5f
    }
}
