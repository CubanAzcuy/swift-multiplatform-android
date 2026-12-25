/*
 * Copyright 2019 The Android Open Source Project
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

// Modified for SwiftMultiplatform: fingers and their ids, mouse buttons and keys. Hover and the wheel come through ComposeView.
package dev.swiftmultiplatform

import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.MotionEvent.*

/** Turns a MotionEvent into Swift's pointers. Ids are never used twice, as in Compose, so a new finger isn't taken for an old one. */
internal class MotionEventAdapter {
    /** Pixels a stylus may move before it is writing; 0 where Android can't take handwriting. */
    var handwritingSlop = 0f
    private var nextId = 0
    private val ids = SparseIntArray()
    private var previousToolType = -1
    private var previousSource = -1

    /** Bits as [Bridge.touch] answers them. */
    fun send(e: MotionEvent): Int {
        val action = when (e.actionMasked) {
            ACTION_DOWN, ACTION_POINTER_DOWN -> 0
            ACTION_UP, ACTION_POINTER_UP -> 1
            ACTION_MOVE -> 2
            ACTION_CANCEL -> 3
            else -> return 0
        }
        clearOnDeviceChange(e)
        if (action == 0) { val p = e.getPointerId(e.actionIndex); if (ids.indexOfKey(p) < 0) ids.put(p, nextId++) }
        val w = Bridge.words
        for (i in 0 until e.pointerCount) {
            val o = i * 5
            w.put(o, composeId(e.getPointerId(i))); w.put(o + 1, e.getX(i).toRawBits()); w.put(o + 2, e.getY(i).toRawBits())
            w.put(o + 3, e.getPressure(i).toRawBits()); w.put(o + 4, e.getToolType(i))
        }
        w.put(e.pointerCount * 5, e.buttonState); w.put(e.pointerCount * 5 + 1, e.metaState)
        w.put(e.pointerCount * 5 + 2, java.lang.Float.floatToRawIntBits(handwritingSlop))
        w.put(e.pointerCount * 5 + 3, if (android.os.Build.VERSION.SDK_INT >= 29) e.classification else 0)
        for (i in 0 until e.pointerCount) w.put(e.pointerCount * 5 + 4 + i, e.getPointerId(i))
        val changed = composeId(e.getPointerId(e.actionIndex))
        if (action == 3) ids.clear()
        removeStaleIds(e)
        return Bridge.touch(action, changed, e.pointerCount, e.eventTime)
    }
    private fun composeId(p: Int): Int { val i = ids.indexOfKey(p); return if (i >= 0) ids.valueAt(i) else nextId++.also { ids.put(p, it) } }
    private fun removeStaleIds(e: MotionEvent) {
        if (e.actionMasked == ACTION_UP || e.actionMasked == ACTION_POINTER_UP) ids.delete(e.getPointerId(e.actionIndex))
        // Remove any ids that don't currently exist in the event.
        if (ids.size() > e.pointerCount) for (i in ids.size() - 1 downTo 0) if (e.findPointerIndex(ids.keyAt(i)) < 0) ids.removeAt(i)
    }
    /** When the tool or its source changes, ids start over. */
    private fun clearOnDeviceChange(e: MotionEvent) {
        if (e.pointerCount != 1) return
        val tool = e.getToolType(0); val source = e.source
        if (tool != previousToolType || source != previousSource) { previousToolType = tool; previousSource = source; ids.clear() }
    }
}
