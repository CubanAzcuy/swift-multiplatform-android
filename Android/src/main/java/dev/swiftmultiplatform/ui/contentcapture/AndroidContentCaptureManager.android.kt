/*
 * Copyright 2024 The Android Open Source Project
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

// Modified for SwiftMultiplatform: reads the semantics nodes the accessibility delegate parses from Swift; text substitution
// actions go to Swift through Bridge.semanticsAction.
package dev.swiftmultiplatform

import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.LongSparseArray
import android.view.View
import android.view.ViewStructure
import android.view.autofill.AutofillId
import android.view.contentcapture.ContentCaptureSession
import android.view.translation.TranslationRequestValue
import android.view.translation.ViewTranslationCallback
import android.view.translation.ViewTranslationRequest
import android.view.translation.ViewTranslationResponse
import java.util.function.Consumer
import kotlin.math.max

/** SemanticsBit's counterparts below zero: SetTextSubstitution, ShowTextSubstitution (x 1 or 0), ClearTextSubstitution. */
private const val SetTextSubstitution = -1
private const val ShowTextSubstitution = -2
private const val ClearTextSubstitution = -3
private const val SendRecurringContentCaptureEventsIntervalMillis = 100L

@androidx.annotation.RequiresApi(29)
internal class AndroidContentCaptureManager(private val view: ComposeView) {
    private var session: ContentCaptureSession? = null
    /** What the session was told of: id to text. */
    private val previous = HashMap<Int, String?>()
    private var showTranslated = false
    private var checking = false
    private var lastCheck = 0L
    /** Swift's contentVersion when the nodes were last read; null: not yet. */
    private var seen: Int? = null
    private val checker = Runnable {
        checking = false; lastCheck = SystemClock.uptimeMillis()
        if (session != null && view.isAttachedToWindow) check()
    }

    init { if (Build.VERSION.SDK_INT >= 31) Translation.observe(view, this) }

    /** onStart and onStop. */
    fun setStarted(started: Boolean) {
        if (started == (session != null)) return
        if (started) {
            if (!view.mine { Bridge.contentCaptureEnabled() }) return
            session = view.contentCaptureSession ?: return
            seen = null
            onFrame()
        } else {
            val s = session ?: return
            for (id in previous.keys) s.newAutofillId(view.autofillId, id.toLong()).let { s.notifyViewDisappeared(it) }
            if (previous.isNotEmpty()) flush(s)          // ends the batch (notifyContentCaptureChanges)
            previous.clear(); session = null
            view.removeCallbacks(checker); checking = false
        }
    }

    /** Called after every frame: nothing unless a content capture service listens. */
    fun onFrame() {
        if (session == null || checking) return
        checking = true
        view.postDelayed(checker, max(0L, lastCheck + SendRecurringContentCaptureEventsIntervalMillis - SystemClock.uptimeMillis()))
    }

    /** The view's nodes and those of its popups' and dialogs' windows. */
    private fun nodes() = view.accessibility.captureNodes() + view.windowCaptureNodes()

    private fun check() {
        val s = session ?: return
        if (!view.mine { Bridge.contentCaptureEnabled() }) { setStarted(false); return }
        // As Compose's onSemanticsChange and onLayoutChange: a frame that only draws reads nothing.
        val version = view.mine { Bridge.contentVersion() }
        if (version == seen) return
        seen = version
        val nodes = nodes()
        val here = HashSet<Int>()
        for ((n, parent) in nodes) here += n.id
        val gone = previous.keys.filter { it !in here }
        var told = gone.isNotEmpty()
        for (id in gone) { s.notifyViewDisappeared(s.newAutofillId(view.autofillId, id.toLong())); previous.remove(id) }
        val timestamp = System.currentTimeMillis()
        val index = HashMap<Int, Int>()
        for ((n, parent) in nodes) {
            val i = if (parent == null) -1 else (index[parent.id] ?: 0).also { index[parent.id] = it + 1 }
            val text = n.text
            if (n.id !in previous) {
                updateTranslationOnAppeared(n)
                structure(s, n, parent, i, timestamp)?.let { s.notifyViewAppeared(it); told = true }
            } else if (previous[n.id] != text && text != null) {
                s.notifyViewTextChanged(s.newAutofillId(view.autofillId, n.id.toLong()), text); told = true
            }
            previous[n.id] = text
        }
        if (told) flush(s)
    }
    /** ContentCaptureSessionCompat.flush: the batch is complete, said by a view that can't be there going away. */
    private fun flush(s: ContentCaptureSession) = s.notifyViewsDisappeared(view.autofillId, longArrayOf(Long.MIN_VALUE))

    private fun structure(s: ContentCaptureSession, n: Node, parent: Node?, index: Int, timestamp: Long): ViewStructure? {
        if (n.password) return null
        val parentId: AutofillId = if (parent != null) s.newAutofillId(view.autofillId, parent.id.toLong()) else view.autofillId
        val structure = s.newVirtualViewStructure(parentId, n.id.toLong())
        structure.extras?.let {
            it.putLong("android.view.contentcapture.EventTimestamp", timestamp)
            it.putInt("android.view.ViewStructure.extra.EXTRA_VIEW_NODE_INDEX", index)
        }
        n.testTag?.let { structure.setId(n.id, null, null, it) }
        if (n.isTraversalGroup) structure.setClassName("android.widget.ViewGroup")
        n.text?.let { structure.setClassName("android.widget.TextView"); structure.text = it }
        n.editableText?.let { structure.setClassName("android.widget.EditText"); structure.text = it }
        n.contentDescription?.let { structure.setContentDescription(it) }
        n.role?.let { legacyClassName(it) }?.let { structure.setClassName(it) }
        Bridge.layouts[n.layout]?.let { structure.setTextStyle(it.paint.textSize, 0, 0, 0) }
        val left = n.visible.left - (parent?.visible?.left ?: 0); val top = n.visible.top - (parent?.visible?.top ?: 0)
        structure.setDimens(left, top, 0, 0, n.visible.width(), n.visible.height())
        return structure
    }

    // Translation: the system asks for the texts, then has them shown in another language (TextSubstitution).
    private fun act(n: Node, action: Int, on: Boolean = false, text: String? = null) =
        view.mine { Bridge.semanticsAction(n.id, action, if (on) 1f else 0f, 0f, text) }
    private fun updateTranslationOnAppeared(n: Node) {
        if (!showTranslated && n.substitution == 1) act(n, ShowTextSubstitution, false)
        else if (showTranslated && n.substitution == 0) act(n, ShowTextSubstitution, true)
    }
    private fun each(action: (Node) -> Unit) { for ((n, _) in nodes()) action(n) }
    fun onShowTranslation() { showTranslated = true; each { if (it.substitution == 0) act(it, ShowTextSubstitution, true) } }
    fun onHideTranslation() { showTranslated = false; each { if (it.substitution == 1) act(it, ShowTextSubstitution, false) } }
    fun onClearTranslation() { showTranslated = false; each { if (it.substitution >= 0) act(it, ClearTextSubstitution) } }

    @androidx.annotation.RequiresApi(31)
    fun onCreateVirtualViewTranslationRequests(virtualIds: LongArray, requestsCollector: Consumer<ViewTranslationRequest>) {
        val nodes = nodes().associate { it.first.id to it.first }
        for (id in virtualIds) {
            val n = nodes[id.toInt()] ?: continue
            val text = n.text ?: continue
            val request = ViewTranslationRequest.Builder(view.autofillId, n.id.toLong())
            request.setValue(ViewTranslationRequest.ID_TEXT, TranslationRequestValue.forText(text))
            requestsCollector.accept(request.build())
        }
    }

    @androidx.annotation.RequiresApi(31)
    fun onVirtualViewTranslationResponses(response: LongSparseArray<ViewTranslationResponse>) {
        if (Looper.getMainLooper().thread != Thread.currentThread()) { view.post { onVirtualViewTranslationResponses(response) }; return }
        val nodes = nodes().associate { it.first.id to it.first }
        for (i in 0 until response.size()) {
            val text = response.valueAt(i)?.getValue(ViewTranslationRequest.ID_TEXT)?.text ?: continue
            nodes[response.keyAt(i).toInt()]?.let { act(it, SetTextSubstitution, text = text.toString()) }
        }
    }

    @androidx.annotation.RequiresApi(31)
    private object Translation {
        fun observe(view: View, manager: AndroidContentCaptureManager) {
            view.setViewTranslationCallback(object : ViewTranslationCallback {
                override fun onShowTranslation(view: View): Boolean { manager.onShowTranslation(); return true }
                override fun onHideTranslation(view: View): Boolean { manager.onHideTranslation(); return true }
                override fun onClearTranslation(view: View): Boolean { manager.onClearTranslation(); return true }
            })
        }
    }
}
