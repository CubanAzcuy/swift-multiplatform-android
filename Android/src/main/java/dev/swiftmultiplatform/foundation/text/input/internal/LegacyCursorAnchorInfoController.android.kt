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
// Modified for SwiftMultiplatform: it asks Swift for the field's layout when it sends, and after each drawn frame while
// the keyboard watches, sending only what changed.
package dev.swiftmultiplatform.foundation.text.input.internal

import android.graphics.Matrix
import android.os.Build
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView

internal class LegacyCursorAnchorInfoController(private val view: ComposeView) {
    private var monitorEnabled = false
    private var hasPendingImmediateRequest = false
    private var includeInsertionMarker = false
    private var includeCharacterBounds = false
    private var includeEditorBounds = false
    private var includeLineBounds = false
    private val builder = CursorAnchorInfo.Builder()
    private var sent: CursorAnchorInfo? = null

    /** [mode] as InputConnection.requestCursorUpdates gets it. */
    fun requestUpdate(mode: Int) {
        var marker = false; var characters = false; var editor = false; var lines = false
        if (Build.VERSION.SDK_INT >= 33) {
            editor = mode and InputConnection.CURSOR_UPDATE_FILTER_EDITOR_BOUNDS != 0
            characters = mode and InputConnection.CURSOR_UPDATE_FILTER_CHARACTER_BOUNDS != 0
            marker = mode and InputConnection.CURSOR_UPDATE_FILTER_INSERTION_MARKER != 0
            if (Build.VERSION.SDK_INT >= 34) lines = mode and InputConnection.CURSOR_UPDATE_FILTER_VISIBLE_LINE_BOUNDS != 0
        }
        if (!marker && !characters && !editor && !lines) {
            marker = true; characters = true
            editor = Build.VERSION.SDK_INT >= 33; lines = Build.VERSION.SDK_INT >= 34
        }
        includeInsertionMarker = marker; includeCharacterBounds = characters; includeEditorBounds = editor; includeLineBounds = lines
        monitorEnabled = mode and InputConnection.CURSOR_UPDATE_MONITOR != 0
        if (mode and InputConnection.CURSOR_UPDATE_IMMEDIATE != 0) {
            hasPendingImmediateRequest = true
            update()
        }
    }
    fun stop() { monitorEnabled = false; hasPendingImmediateRequest = false; sent = null }
    fun onDrawn() { if (monitorEnabled || hasPendingImmediateRequest) update() }

    private fun update() {
        val imm = view.context.getSystemService(InputMethodManager::class.java)
        // In a dialog or popup the keyboard serves that window's view.
        if (!imm.isActive(view.inputView)) return
        val (words, text) = view.mine {
            val n = Bridge.cursorAnchor()
            val w = IntArray(n) { Bridge.words.get(it) }
            // The text is only for the composing range: not copied on every frame without one.
            w to (if (includeCharacterBounds && n > 3 && w[2] >= 0 && w[2] < w[3]) Bridge.imeText() else "")
        }
        if (words.isEmpty()) return
        fun f(i: Int) = Float.fromBits(words[i])
        val at = IntArray(2); view.getLocationOnScreen(at)
        val matrix = Matrix()
        // The last nine words: a square at the text's origin and where its corners show, so that turned and slanted layers are in the matrix.
        val first = words.size - 9
        val side = f(first)
        matrix.setPolyToPoly(floatArrayOf(0f, 0f, side, 0f, 0f, side, side, side), 0, FloatArray(8) { f(first + 1 + it) }, 0, 4)
        matrix.postTranslate(at[0].toFloat(), at[1].toFloat())
        val info = builder.build(words, text, matrix, includeInsertionMarker, includeCharacterBounds, includeEditorBounds, includeLineBounds)
        if (!hasPendingImmediateRequest && info == sent) return
        sent = info
        imm.updateCursorAnchorInfo(view.inputView, info)
        hasPendingImmediateRequest = false
    }
}
