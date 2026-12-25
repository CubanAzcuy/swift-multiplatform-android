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
    /** Android's ids that hovered: a press that follows keeps Compose's id (activeHoverIds). */
    private val hoverIds = android.util.SparseBooleanArray()
    private var previousToolType = -1
    private var previousSource = -1

    /** Where the mouse last hovered: a trackpad's pinch is at the cursor. */
    var hover: android.graphics.PointF? = null
    private var panning = false
    private var pinching = false
    private var cursorX = 0f
    private var cursorY = 0f

    /** A trackpad's swipe or pinch comes as a finger that isn't there: Compose makes Pan and Scale events of it, at the cursor. */
    private fun trackpad(e: MotionEvent): Int? {
        if (android.os.Build.VERSION.SDK_INT < 34) return null
        val action = e.actionMasked
        // Decided when the gesture begins: a finger that Swift already has goes on as a finger.
        val swipe = if (action == ACTION_DOWN) e.classification == CLASSIFICATION_TWO_FINGER_SWIPE else panning
        val pinch = if (action == ACTION_DOWN) e.classification == CLASSIFICATION_PINCH && hover != null else pinching
        if (action == ACTION_DOWN) { panning = false; pinching = false }
        if (!swipe && !pinch) return null
        if (action == ACTION_DOWN) {
            cursorX = if (pinch) hover?.x ?: e.getX(0) else e.getX(0)
            cursorY = if (pinch) hover?.y ?: e.getY(0) else e.getY(0)
        }
        panning = swipe; pinching = pinch
        val phase = when (action) {
            ACTION_DOWN -> if (swipe) 0 else 3
            ACTION_POINTER_DOWN -> if (swipe) 0 else 4
            ACTION_UP, ACTION_CANCEL -> if (swipe) 2 else 5
            ACTION_POINTER_UP -> if (swipe) 2 else 4
            ACTION_MOVE -> if (swipe) 1 else 4
            else -> return 0
        }
        fun scale(v: Float) = if (v > 0) v else 1f
        var used = false
        for (h in 0 until e.historySize) {
            used = Bridge.trackpad(if (swipe) 1 else 4, cursorX, cursorY,
                if (swipe) e.getHistoricalAxisValue(AXIS_GESTURE_SCROLL_X_DISTANCE, 0, h) else 0f,
                if (swipe) e.getHistoricalAxisValue(AXIS_GESTURE_SCROLL_Y_DISTANCE, 0, h) else 0f,
                scale(e.getHistoricalAxisValue(AXIS_GESTURE_PINCH_SCALE_FACTOR, 0, h)), e.getHistoricalEventTime(h)) || used
        }
        used = Bridge.trackpad(phase, cursorX, cursorY,
            if (swipe) e.getAxisValue(AXIS_GESTURE_SCROLL_X_DISTANCE) else 0f, if (swipe) e.getAxisValue(AXIS_GESTURE_SCROLL_Y_DISTANCE) else 0f,
            scale(e.getAxisValue(AXIS_GESTURE_PINCH_SCALE_FACTOR)), e.eventTime) || used
        if (action == ACTION_UP || action == ACTION_CANCEL) { panning = false; pinching = false }
        return if (used) 3 else 1
    }

    /** Bits as [Bridge.touch] answers them. */
    fun send(e: MotionEvent): Int {
        trackpad(e)?.let { return it }
        // AndroidComposeView.isBadMotionEvent: some devices send places that are no numbers.
        for (i in 0 until e.pointerCount) if (!e.getX(i).isFinite() || !e.getY(i).isFinite()) return 0
        val action = when (e.actionMasked) {
            ACTION_DOWN, ACTION_POINTER_DOWN -> 0
            ACTION_UP, ACTION_POINTER_UP -> 1
            ACTION_MOVE -> 2
            ACTION_CANCEL -> 3
            else -> return 0
        }
        clearOnDeviceChange(e)
        if (action == 0) {
            val p = e.getPointerId(e.actionIndex)
            // A mouse's id outlives the release, as after a hover (addFreshIds).
            if (ids.indexOfKey(p) < 0) { ids.put(p, nextId++); if (e.getToolType(e.actionIndex) == MotionEvent.TOOL_TYPE_MOUSE) hoverIds.put(p, true) }
        }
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
        // MotionEvent's historical samples (PointerInputChange.historical): how many, then for each how long before this one and every
        // finger's place. The newest, if there are more than the buffer takes.
        var at = e.pointerCount * 6 + 4
        val each = 1 + e.pointerCount * 2
        val history = if (action == 2) minOf(e.historySize, (w.capacity() - at - 1) / each) else 0
        w.put(at++, history)
        for (h in e.historySize - history until e.historySize) {
            w.put(at, (e.eventTime - e.getHistoricalEventTime(h)).toInt())
            for (i in 0 until e.pointerCount) { w.put(at + 1 + i * 2, e.getHistoricalX(i, h).toRawBits()); w.put(at + 2 + i * 2, e.getHistoricalY(i, h).toRawBits()) }
            at += each
        }
        val changed = composeId(e.getPointerId(e.actionIndex))
        if (action == 3) { ids.clear(); hoverIds.clear() }
        removeStaleIds(e)
        return Bridge.touch(action, changed, e.pointerCount, e.eventTime)
    }
    /** The id of a hovering pointer, which is also that of its press. */
    fun hoverId(e: MotionEvent): Int {
        clearOnDeviceChange(e)
        val p = e.getPointerId(e.actionIndex)
        hoverIds.put(p, true)
        return composeId(p)
    }
    private fun composeId(p: Int): Int { val i = ids.indexOfKey(p); return if (i >= 0) ids.valueAt(i) else nextId++.also { ids.put(p, it) } }
    private fun removeStaleIds(e: MotionEvent) {
        if (e.actionMasked == ACTION_UP || e.actionMasked == ACTION_POINTER_UP) e.getPointerId(e.actionIndex).let { if (!hoverIds.get(it)) ids.delete(it) }
        // Remove any ids that don't currently exist in the event.
        if (ids.size() > e.pointerCount) for (i in ids.size() - 1 downTo 0) if (e.findPointerIndex(ids.keyAt(i)) < 0) { hoverIds.delete(ids.keyAt(i)); ids.removeAt(i) }
    }
    /** When the tool or its source changes, ids start over. */
    private fun clearOnDeviceChange(e: MotionEvent) {
        if (e.pointerCount != 1) return
        val tool = e.getToolType(0); val source = e.source
        // A mouse or touchpad that is now called a finger, or the other way, is still the same device.
        val changed = if (source == android.view.InputDevice.SOURCE_MOUSE || source == android.view.InputDevice.SOURCE_TOUCHPAD)
            source != previousSource || tool != previousToolType && tool != MotionEvent.TOOL_TYPE_MOUSE && tool != MotionEvent.TOOL_TYPE_FINGER
        else tool != previousToolType || source != previousSource
        if (changed) { previousToolType = tool; previousSource = source; ids.clear(); hoverIds.clear() }
    }
}
