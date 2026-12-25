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
// Modified for SwiftMultiplatform: reads what Swift's field wrote (CursorAnchorInfoData.android.swift).
package dev.swiftmultiplatform.foundation.text.input.internal

import android.graphics.Matrix
import android.graphics.RectF
import android.os.Build
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorBoundsInfo

/** [w]: Swift's words; [text]: the field's text as shown; [matrix] takes text layout coordinates to the screen. */
internal fun CursorAnchorInfo.Builder.build(
    w: IntArray, text: CharSequence, matrix: Matrix, includeInsertionMarker: Boolean, includeCharacterBounds: Boolean,
    includeEditorBounds: Boolean, includeLineBounds: Boolean,
): CursorAnchorInfo {
    fun f(i: Int) = Float.fromBits(w[i])
    fun rect(i: Int) = RectF(f(i), f(i + 1), f(i + 2), f(i + 3))
    reset()
    setMatrix(matrix)
    setSelectionRange(w[0], w[1])
    val inner = rect(8)
    val decoration = rect(12)
    if (includeInsertionMarker && w[0] >= 0) {
        val x = f(16); val top = f(17); val bottom = f(18)
        val topVisible = inner.containsInclusive(x, top); val bottomVisible = inner.containsInclusive(x, bottom)
        var flags = 0
        if (topVisible || bottomVisible) flags = flags or CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION
        if (!topVisible || !bottomVisible) flags = flags or CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION
        if (w[19] != 0) flags = flags or CursorAnchorInfo.FLAG_IS_RTL
        setInsertionMarkerLocation(x, top, bottom, bottom, flags)
    }
    val characters = w[20]
    var at = 21
    val start = w[2]; val end = w[3]
    if (includeCharacterBounds && start >= 0 && start < end && end <= text.length) {
        setComposingText(start, text.subSequence(start, end))
        for (i in 0 until characters) {
            val o = at + i * 5; val r = rect(o)
            var flags = 0
            if (RectF.intersects(inner, r)) flags = flags or CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION
            if (!inner.containsInclusive(r.left, r.top) || !inner.containsInclusive(r.right, r.bottom)) flags = flags or CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION
            if (w[o + 4] != 0) flags = flags or CursorAnchorInfo.FLAG_IS_RTL
            addCharacterBounds(start + i, r.left, r.top, r.right, r.bottom, flags)
        }
    }
    at += characters * 5
    if (Build.VERSION.SDK_INT >= 33 && includeEditorBounds) {
        setEditorBoundsInfo(EditorBoundsInfo.Builder().setEditorBounds(decoration).setHandwritingBounds(decoration).build())
    }
    if (Build.VERSION.SDK_INT >= 34 && includeLineBounds) {
        for (i in 0 until w[at]) {
            val r = rect(at + 1 + i * 4)
            addVisibleLineBounds(r.left, r.top, r.right, r.bottom)
        }
    }
    return build()
}

/** Also true on the right and bottom edges, unlike RectF.contains. */
private fun RectF.containsInclusive(x: Float, y: Float) = x >= left && x <= right && y >= top && y <= bottom
