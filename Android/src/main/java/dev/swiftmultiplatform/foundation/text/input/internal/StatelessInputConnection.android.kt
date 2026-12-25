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
// Modified for SwiftMultiplatform: the session is Swift (`Bridge.imeEdit`); no handwriting gestures or styled composing
// text yet.
package dev.swiftmultiplatform.foundation.text.input.internal

import android.os.Bundle
import android.os.Handler
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.*
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView

/** Holds no text of its own: every question and every edit goes to the field in Swift. */
class StatelessInputConnection(private val view: ComposeView) : InputConnection {
    private val text get() = Bridge.on(view) { Bridge.imeText() }
    private val state get() = Bridge.on(view) { Bridge.imeState() }
    private fun edit(op: Int, a: Int = 0, b: Int = 0, text: String? = null) = Bridge.on(view) { Bridge.imeEdit(op, a, b, text) }
    /** A connection serves one session. Once another has started it answers nothing, as Compose's NullableInputConnectionWrapper. */
    private val session = Bridge.on(view) { Bridge.inputSession() }
    private var closed = false
    private val open get() = !closed && view.started && Bridge.on(view) { Bridge.inputSession() } == session

    override fun beginBatchEdit() = open && edit(8)
    override fun endBatchEdit() = open && edit(9)
    override fun closeConnection() {
        if (open) edit(10); closed = true
        if (view.extractedTextMonitor?.first === this) view.extractedTextMonitor = null
        view.cursorAnchor.stop()
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean { if (!open) return false; if (text != null) edit(1, newCursorPosition, 0, text.toString()); return true }
    override fun setComposingRegion(start: Int, end: Int): Boolean { if (!open) return false; edit(2, start, end); return true }
    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean { if (!open) return false; if (text != null) edit(3, newCursorPosition, 0, text.toString()); return true }
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean { if (!open) return false; edit(4, beforeLength, afterLength); return true }
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean { if (!open) return false; edit(5, beforeLength, afterLength); return true }
    override fun setSelection(start: Int, end: Int): Boolean { if (!open) return false; edit(6, start, end); return true }
    override fun finishComposingText(): Boolean { if (!open) return false; edit(7); return true }
    override fun sendKeyEvent(event: KeyEvent): Boolean { if (!open) return false; view.context.getSystemService(InputMethodManager::class.java).dispatchKeyEventFromInputMethod(view, event); return true }

    override fun getTextBeforeCursor(maxChars: Int, flags: Int): CharSequence? { if (!open) return null; val s = state; return text.substring(maxOf(0, s.selMin - maxChars), s.selMin) }
    override fun getTextAfterCursor(maxChars: Int, flags: Int): CharSequence? { if (!open) return null; val s = state; val t = text; return t.substring(s.selMax, minOf(t.length.toLong(), s.selMax.toLong() + maxChars).toInt()) }
    override fun getSelectedText(flags: Int): CharSequence? { if (!open) return null; val s = state; return if (s.selMin == s.selMax) null else text.substring(s.selMin, s.selMax) }
    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
        if (!open) return false
        view.cursorAnchor.requestUpdate(cursorUpdateMode)
        return true
    }
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        if (!open) return null
        if (flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR != 0) view.extractedTextMonitor = this to (request?.token ?: 0)
        return extractedText()
    }
    /** Also what a keyboard that watches hears after a change. */
    internal fun extractedText(): ExtractedText {
        val s = state; val t = text
        return ExtractedText().apply {
            text = t; startOffset = 0; partialEndOffset = t.length; partialStartOffset = -1     // -1 means full text
            selectionStart = s.selMin; selectionEnd = s.selMax; this.flags = if ('\n' in t) 0 else ExtractedText.FLAG_SINGLE_LINE
        }
    }
    override fun getCursorCapsMode(reqModes: Int) = if (!open) 0 else TextUtils.getCapsMode(text, state.selMin, reqModes)

    override fun performContextMenuAction(id: Int): Boolean {
        if (!open) return false
        when (id) {
            android.R.id.selectAll -> edit(6, 0, text.length)
            android.R.id.cut -> sendSynthesizedKeyEvent(KeyEvent.KEYCODE_CUT)
            android.R.id.copy -> sendSynthesizedKeyEvent(KeyEvent.KEYCODE_COPY)
            android.R.id.paste -> sendSynthesizedKeyEvent(KeyEvent.KEYCODE_PASTE)
        }
        return false
    }
    private fun sendSynthesizedKeyEvent(code: Int) { sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
    override fun performEditorAction(editorAction: Int): Boolean { if (!open) return false; edit(11, editorAction); return true }

    override fun commitCompletion(text: CompletionInfo?) = false
    override fun commitCorrection(correctionInfo: CorrectionInfo?) = true
    override fun getHandler(): Handler? = null
    override fun clearMetaKeyStates(states: Int) = false
    override fun reportFullscreenMode(enabled: Boolean) = false
    override fun performPrivateCommand(action: String?, data: Bundle?) = true
    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
        if (!open) return false
        if (flags and InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0) {
            try { inputContentInfo.requestPermission() } catch (e: Exception) {
                android.util.Log.w("RecordingIC", "Can't insert content from IME; requestPermission() failed, $e")
                return false
            }
        }
        val description = inputContentInfo.description
        val clip = android.content.ClipData(description, android.content.ClipData.Item(inputContentInfo.contentUri))
        return Bridge.on(view) { Bridge.commitContent(dev.swiftmultiplatform.ui.platform.ClipDatas.encode(description, clip)) }
    }
}
