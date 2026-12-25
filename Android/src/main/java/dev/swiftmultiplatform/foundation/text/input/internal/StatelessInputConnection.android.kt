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

import android.os.Build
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
    /** Part of [text]: keyboards ask for a few characters around the cursor at every keystroke, however long the text is. */
    private fun slice(from: Int, to: Long) = Bridge.on(view) { Bridge.imeSlice(from, minOf(to, Int.MAX_VALUE.toLong()).toInt()) } ?: ""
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

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = commit(text, newCursorPosition, false)
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean = commit(text, newCursorPosition, selected(textAttribute))
    private fun commit(text: CharSequence?, newCursorPosition: Int, suggestion: Boolean): Boolean { if (!open) return false; if (text != null) edit(1, newCursorPosition, if (suggestion) 1 else 0, text.toString()); return true }
    /** A suggestion was picked (TextAttribute.isTextSuggestionSelected, Android 16). */
    private fun selected(a: TextAttribute?) = Build.VERSION.SDK_INT >= 36 && a?.isTextSuggestionSelected == true
    override fun setComposingRegion(start: Int, end: Int): Boolean { if (!open) return false; edit(2, start, end); return true }
    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = compose(text, newCursorPosition, false)
    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean = compose(text, newCursorPosition, selected(textAttribute))
    private fun compose(text: CharSequence?, newCursorPosition: Int, suggestion: Boolean): Boolean { 
        if (!open) return false
        if (text == null) return true
        // The keyboard's looks for what it composes go ahead of the text.
        composingSpans(text)?.let { edit(12, 0, 0, it) }
        edit(3, newCursorPosition, if (suggestion) 1 else 0, text.toString())
        return true
    }
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean { if (!open) return false; edit(4, beforeLength, afterLength); return true }
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean { if (!open) return false; edit(5, beforeLength, afterLength); return true }
    override fun setSelection(start: Int, end: Int): Boolean { if (!open) return false; edit(6, start, end); return true }
    override fun finishComposingText(): Boolean { if (!open) return false; edit(7); return true }
    override fun sendKeyEvent(event: KeyEvent): Boolean { if (!open) return false; view.context.getSystemService(InputMethodManager::class.java).dispatchKeyEventFromInputMethod(view.inputView, event); return true }

    override fun getTextBeforeCursor(maxChars: Int, flags: Int): CharSequence? { if (!open) return null; val s = state; return slice(maxOf(0, s.selMin - maxChars), s.selMin.toLong()) }
    override fun getTextAfterCursor(maxChars: Int, flags: Int): CharSequence? { if (!open) return null; val s = state; return slice(s.selMax, s.selMax.toLong() + maxChars) }
    override fun getSelectedText(flags: Int): CharSequence? { if (!open) return null; val s = state; return if (s.selMin == s.selMax) null else slice(s.selMin, s.selMax.toLong()) }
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
    override fun performHandwritingGesture(gesture: android.view.inputmethod.HandwritingGesture, executor: java.util.concurrent.Executor?, consumer: java.util.function.IntConsumer?) {
        if (Build.VERSION.SDK_INT < 34) return
        val result = if (!open) InputConnection.HANDWRITING_GESTURE_RESULT_FAILED else HandwritingGestures.perform(view, gesture, false)
        if (consumer == null) return
        if (executor != null) executor.execute { consumer.accept(result) } else consumer.accept(result)
    }
    override fun previewHandwritingGesture(gesture: android.view.inputmethod.PreviewableHandwritingGesture, cancellationSignal: android.os.CancellationSignal?): Boolean {
        if (Build.VERSION.SDK_INT < 34 || !open) return false
        if (HandwritingGestures.perform(view, gesture as android.view.inputmethod.HandwritingGesture, true) != 1) return false
        cancellationSignal?.setOnCancelListener { Bridge.on(view) { Bridge.handwritingGesture(-1, 1, FloatArray(0), true) } }
        return true
    }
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
        // PlatformTransferableContent: the link and the extras; each extra as its name, a zero and its value, zeros between.
        val link = inputContentInfo.linkUri?.toString()
        @Suppress("DEPRECATION") val extras = opts?.let { b -> b.keySet().joinToString("\u0000") { "$it\u0000${b.get(it)}" } } ?: ""
        return Bridge.on(view) { Bridge.commitContent(dev.swiftmultiplatform.ui.platform.ClipDatas.encode(description, clip), link, extras) }
    }
}

/** Compose's toAnnotationList, as `kind,start,end,value;` for ComposingStyles.decode. */
private fun composingSpans(text: CharSequence): String? {
    val s = text as? android.text.Spanned ?: return null
    val out = StringBuilder()
    for (span in s.getSpans(0, s.length, Any::class.java)) {
        val (kind, value) = when (span) {
            is android.text.style.BackgroundColorSpan -> 1 to span.backgroundColor.toString()
            is android.text.style.ForegroundColorSpan -> 2 to span.foregroundColor.toString()
            is android.text.style.StrikethroughSpan -> 3 to ""
            is android.text.style.StyleSpan -> 4 to span.style.toString()
            is android.text.style.TypefaceSpan -> 5 to (span.family ?: "")
            is android.text.style.UnderlineSpan -> 6 to ""
            else -> continue
        }
        if (';' in value || ',' in value) continue
        out.append(kind).append(',').append(s.getSpanStart(span)).append(',').append(s.getSpanEnd(span)).append(',').append(value).append(';')
    }
    return out.toString().ifEmpty { null }
}

/** HandwritingGestureApi34: the gesture's kind and areas (in the view's pixels) for Swift, which carries it out. */
@androidx.annotation.RequiresApi(34)
private object HandwritingGestures {
    fun perform(view: ComposeView, gesture: android.view.inputmethod.HandwritingGesture, preview: Boolean): Int {
        val origin = IntArray(2).also { view.getLocationOnScreen(it) }
        fun rect(r: android.graphics.RectF) = floatArrayOf(r.left - origin[0], r.top - origin[1], r.right - origin[0], r.bottom - origin[1])
        fun point(p: android.graphics.PointF) = floatArrayOf(p.x - origin[0], p.y - origin[1])
        fun send(kind: Int, areas: FloatArray, granularity: Int = android.view.inputmethod.HandwritingGesture.GRANULARITY_CHARACTER, text: String = ""): Int {
            val word = if (granularity == android.view.inputmethod.HandwritingGesture.GRANULARITY_WORD) 2 else 1
            val r = Bridge.on(view) { Bridge.handwritingGesture(kind, word, areas, preview, text, gesture.fallbackText) }
            if (preview) return r
            return when (r) {
                1 -> InputConnection.HANDWRITING_GESTURE_RESULT_SUCCESS
                2 -> InputConnection.HANDWRITING_GESTURE_RESULT_FALLBACK
                else -> InputConnection.HANDWRITING_GESTURE_RESULT_FAILED
            }
        }
        return when (gesture) {
            is android.view.inputmethod.SelectGesture -> send(0, rect(gesture.selectionArea), gesture.granularity)
            is android.view.inputmethod.DeleteGesture -> send(1, rect(gesture.deletionArea), gesture.granularity)
            is android.view.inputmethod.SelectRangeGesture -> send(2, rect(gesture.selectionStartArea) + rect(gesture.selectionEndArea), gesture.granularity)
            is android.view.inputmethod.DeleteRangeGesture -> send(3, rect(gesture.deletionStartArea) + rect(gesture.deletionEndArea), gesture.granularity)
            is android.view.inputmethod.JoinOrSplitGesture -> send(4, point(gesture.joinOrSplitPoint))
            is android.view.inputmethod.InsertGesture -> send(5, point(gesture.insertionPoint), text = gesture.textToInsert)
            is android.view.inputmethod.RemoveSpaceGesture -> send(6, point(gesture.startPoint) + point(gesture.endPoint))
            else -> if (preview) 0 else InputConnection.HANDWRITING_GESTURE_RESULT_UNSUPPORTED
        }
    }
}
