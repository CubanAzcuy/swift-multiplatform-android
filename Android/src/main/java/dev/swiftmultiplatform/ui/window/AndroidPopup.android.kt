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
// Modified for SwiftMultiplatform: PopupLayout's window for popups that Swift composed and drew. Swift sends where each is; the
// window shows its layer and hands every event on to the ComposeView, in the ComposeView's own coordinates.
package dev.swiftmultiplatform.ui.window

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView
import dev.swiftmultiplatform.NativeViews
import dev.swiftmultiplatform.AndroidComposeViewAccessibilityDelegateCompat

/** One window of Swift's list: [ComposeView] pixels, and the flags of AndroidWindowFlag. */
internal data class WindowEntry(val layer: Int, val semantics: Int, val dialog: Boolean, val x: Int, val y: Int, val width: Int, val height: Int,
    val flags: Int, val blur: Int, val dim: Float, val type: Int) {
    val focusable get() = flags and FOCUSABLE != 0
    val leaving get() = flags and LEAVING != 0
    companion object {
        const val SIZE = 11
        const val FOCUSABLE = 1; const val NOT_TOUCH_MODAL = 2; const val SECURE_ON = 4; const val SECURE_OFF = 8
        const val EXCLUDE_GESTURES = 16; const val NO_LIMITS = 32; const val LEAVING = 64
        const val DARK_STATUS_ICONS = 128; const val DARK_NAVIGATION_ICONS = 256
        fun read(w: IntArray, at: Int) = WindowEntry(w[at], w[at + 1], w[at + 2] != 0, w[at + 3], w[at + 4], w[at + 5], w[at + 6], w[at + 7], w[at + 8], Float.fromBits(w[at + 9]), w[at + 10])
    }
}

/** What is in a popup's or dialog's own window. */
@SuppressLint("ViewConstructor")
internal open class PopupLayout(val host: ComposeView, var entry: WindowEntry) : ViewGroup(host.context) {
    val natives = NativeViews(context)
    val accessibility = AndroidComposeViewAccessibilityDelegateCompat(host, this, entry.semantics)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var params: WindowParams? = null
    private var backCallback: Any? = null

    init {
        setWillNotDraw(false); clipChildren = false; addView(natives)
        isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_YES
        host.findViewTreeLifecycleOwner()?.let { setViewTreeLifecycleOwner(it) }
        host.findViewTreeViewModelStoreOwner()?.let { setViewTreeViewModelStoreOwner(it) }
        host.findViewTreeSavedStateRegistryOwner()?.let { setViewTreeSavedStateRegistryOwner(it) }
    }

    /** Puts the window up, or changes it to what [entry] says now. [token]: the window it is attached to. */
    open fun show(token: android.os.IBinder?) {
        layoutDirection = host.layoutDirection
        val p = params ?: WindowParams().also {
            it.type = entry.type
            it.format = PixelFormat.TRANSLUCENT; it.gravity = Gravity.START or Gravity.TOP; it.windowAnimations = 0
            it.title = "Pop-Up Window"
            // Room for the shadows of what is in it, which would be cut at the window's edge (PopupLayout's maxSupportedElevation).
            elevation = 8 * resources.displayMetrics.density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, result: Outline) { result.setRect(0, 0, view.width, view.height); result.alpha = 0f }
            }
        }
        val at = IntArray(2); host.getLocationInWindow(at)
        p.x = at[0] + entry.x; p.y = at[1] + entry.y
        p.width = maxOf(entry.width, 1); p.height = maxOf(entry.height, 1)
        var flags = WindowParams.FLAG_WATCH_OUTSIDE_TOUCH
        if (!entry.focusable) flags = flags or WindowParams.FLAG_NOT_FOCUSABLE
        if (entry.flags and WindowEntry.NOT_TOUCH_MODAL != 0) flags = flags or WindowParams.FLAG_NOT_TOUCH_MODAL
        if (entry.leaving || entry.width <= 0 || entry.height <= 0) flags = flags or WindowParams.FLAG_NOT_TOUCHABLE
        if (entry.flags and WindowEntry.NO_LIMITS != 0) flags = flags or WindowParams.FLAG_LAYOUT_NO_LIMITS
        flags = flags or secureFlag()
        if (Build.VERSION.SDK_INT >= 31 && entry.blur >= 0) { flags = flags or WindowParams.FLAG_BLUR_BEHIND; p.blurBehindRadius = entry.blur }
        if (entry.dim >= 0) { flags = flags or WindowParams.FLAG_DIM_BEHIND; p.dimAmount = entry.dim }
        p.flags = flags
        if (params == null) {
            if (token == null) return        // the window below has no token yet: the next frame tries again
            p.token = token; params = p; windowManager.addView(this, p)
        } else { windowManager.updateViewLayout(this, p); requestLayout() }
        // PopupProperties.excludeFromSystemGesture.
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = if (entry.flags and WindowEntry.EXCLUDE_GESTURES != 0) listOf(Rect(0, 0, entry.width, entry.height)) else emptyList()
    }
    /** SecureFlagPolicy: inherit is what the window of the ComposeView has. */
    protected fun secureFlag(): Int = when {
        entry.flags and WindowEntry.SECURE_ON != 0 -> WindowParams.FLAG_SECURE
        entry.flags and WindowEntry.SECURE_OFF != 0 -> 0
        else -> (host.rootView.layoutParams as? WindowParams)?.flags?.and(WindowParams.FLAG_SECURE) ?: 0
    }
    open val isShowing get() = params != null
    open fun dismiss() {
        natives.removeAllViews()
        if (params != null) { params = null; windowManager.removeViewImmediate(this) }
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = if (MeasureSpec.getMode(ws) == MeasureSpec.EXACTLY) MeasureSpec.getSize(ws) else maxOf(entry.width, 1)
        val h = if (MeasureSpec.getMode(hs) == MeasureSpec.EXACTLY) MeasureSpec.getSize(hs) else maxOf(entry.height, 1)
        setMeasuredDimension(w, h)
        natives.measure(MeasureSpec.makeMeasureSpec(maxOf(host.width, 1), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxOf(host.height, 1), MeasureSpec.EXACTLY))
    }
    /** The embedded views keep the ComposeView's coordinates. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = placeNatives()
    fun placeNatives() { natives.layout(-entry.x, -entry.y, -entry.x + maxOf(host.width, 1), -entry.y + maxOf(host.height, 1)) }

    override fun dispatchDraw(canvas: Canvas) {
        if (!host.started) return
        host.mine { canvas.save(); canvas.translate(-entry.x.toFloat(), -entry.y.toFloat()); host.drawWindow(canvas, entry.layer); canvas.restore() }
        drawChild(canvas, natives, drawingTime)
    }

    /** [e] as the ComposeView would have had it. */
    private inline fun <T> moved(e: MotionEvent, block: (MotionEvent) -> T): T {
        val c = MotionEvent.obtain(e); c.offsetLocation(entry.x.toFloat(), entry.y.toFloat())
        try { return block(c) } finally { c.recycle() }
    }
    override fun onInterceptTouchEvent(e: MotionEvent) = true
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (entry.leaving) return true
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            // A touch on the ComposeView or on another of its windows is told to Swift as a touch.
            if (!host.isOnContent(e.rawX, e.rawY)) host.mine { Bridge.touchedBeyondWindows() }
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) host.touchedWindow = this
        moved(e) { host.onTouchEvent(it) }
        return true
    }
    override fun dispatchHoverEvent(e: MotionEvent): Boolean = moved(e) { m -> host.mine { accessibility.dispatchHoverEvent(m) || host.hover(m) } } || super.dispatchHoverEvent(e)
    override fun onGenericMotionEvent(e: MotionEvent): Boolean = moved(e) { host.onGenericMotionEvent(it) } || super.onGenericMotionEvent(e)
    override fun onResolvePointerIcon(e: MotionEvent, pointerIndex: Int): android.view.PointerIcon? = moved(e) { host.onResolvePointerIcon(it, pointerIndex) }
    // Every window hears a drag start and end; the ComposeView's own telling of those is enough.
    override fun onDragEvent(e: android.view.DragEvent): Boolean =
        if (e.action == android.view.DragEvent.ACTION_DRAG_STARTED || e.action == android.view.DragEvent.ACTION_DRAG_ENDED) true
        else host.drag(e, entry.x.toFloat(), entry.y.toFloat())
    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = accessibility
    // Autofill: the fields of this window are asked of it.
    override fun onProvideAutofillVirtualStructure(structure: android.view.ViewStructure, flags: Int) = accessibility.populateViewStructure(structure)
    override fun autofill(values: android.util.SparseArray<android.view.autofill.AutofillValue>) = host.autofill(values)

    override fun dispatchKeyEventPreIme(e: KeyEvent): Boolean = isFocused && host.keyBeforeKeyboard(e) || super.dispatchKeyEventPreIme(e)
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // PopupLayout.dispatchKeyEvent: only an up whose down this window saw, and not a cancelled one.
        if (e.keyCode == KeyEvent.KEYCODE_BACK) keyDispatcherState?.let { state ->
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) state.startTracking(e, this)
            else if (e.action == KeyEvent.ACTION_UP && state.isTracking(e) && !e.isCanceled && host.goBack()) return true
        }
        return super.dispatchKeyEvent(e)
    }
    override fun onKeyDown(code: Int, e: KeyEvent) = host.onKeyDown(code, e)
    override fun onKeyUp(code: Int, e: KeyEvent) = host.onKeyUp(code, e)
    override fun requestChildFocus(child: View, focused: View) { host.nativeTookFocus(); super.requestChildFocus(child, focused) }

    // The keyboard: this window's view is what it talks to while the window has the focus.
    override fun onCheckIsTextEditor() = host.onCheckIsTextEditor()
    override fun onCreateInputConnection(info: EditorInfo): InputConnection? = host.onCreateInputConnection(info)
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has && findFocus() == null) requestFocus()
        host.windowFocusChanged(this, has)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 33 && entry.focusable) findOnBackInvokedDispatcher()?.let { d ->
            val callback = host.newBackCallback()
            d.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        }
    }
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (Build.VERSION.SDK_INT >= 33) (backCallback as? android.window.OnBackInvokedCallback)?.let { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(it) }
        backCallback = null
    }
}

/** The windows of one ComposeView's popups and dialogs, in the order they are over each other. */
internal class PopupLayouts(private val host: ComposeView) {
    private val windows = LinkedHashMap<Int, PopupLayout>()
    private var entries = emptyList<WindowEntry>()
    private var applying = false
    private val apply = Runnable { apply() }
    val isEmpty get() = windows.isEmpty()
    /** PopupProperties.windowToken and DialogProperties.windowToken, by layer. */
    val tokens = HashMap<Int, android.os.IBinder>()
    fun has(layer: Int) = entries.any { it.layer == layer }
    /** The semantics nodes that are told of by their windows. */
    val semantics: List<Int> get() = entries.map { it.semantics }
    val dialog: DialogLayout? get() = windows.values.lastOrNull { it is DialogLayout && !it.entry.leaving } as DialogLayout?
    /** The one the keyboard and the keys are for. */
    val focused: PopupLayout? get() = windows.values.lastOrNull { it.hasWindowFocus() }
    fun all(): Collection<PopupLayout> = windows.values

    /** Swift's new list. [later] while drawing: a window can't be added or taken away then. */
    fun update(words: IntArray, later: Boolean) {
        entries = List(words.size / WindowEntry.SIZE) { WindowEntry.read(words, it * WindowEntry.SIZE) }
        host.removeCallbacks(apply)
        if (later) host.post(apply) else apply()
    }
    private fun apply() {
        if (applying || !host.isAttachedToWindow) return
        applying = true
        try {
            val kept = entries.mapTo(HashSet()) { it.layer }
            var dialogGone = false
            // The upper ones first: a popup goes before the dialog it is attached to.
            for (layer in windows.keys.toList().asReversed()) if (layer !in kept) {
                val w = windows.remove(layer)!!
                if (w is DialogLayout) dialogGone = true
                if (host.touchedWindow === w) host.touchedWindow = null
                tokens.remove(layer); host.takeBackViews(w); w.dismiss()
            }
            // PopupLayout's resolveWindowToken: the token of a sub window the view is in, else the application window's.
            val root = host.rootView.layoutParams as? WindowParams
            var token = root?.takeIf { it.type in WindowParams.FIRST_SUB_WINDOW..WindowParams.LAST_SUB_WINDOW }?.token ?: host.applicationWindowToken
            for (e in entries) {
                val old = windows[e.layer]
                val w = old ?: (if (e.dialog) DialogLayout(host, e) else PopupLayout(host, e)).also { windows[e.layer] = it }
                val changed = old != null && old.entry != e
                w.entry = e; w.accessibility.top = e.semantics
                // A popup over a dialog is attached to the dialog's window, or it would be under it.
                if (old == null || changed || moved || !w.isShowing) w.show(tokens[e.layer] ?: token)
                if (w is DialogLayout && !e.leaving) token = w.windowToken
                w.placeNatives()
            }
            if (dialogGone && dialog == null) host.insetsBack()
        } finally { applying = false; moved = false }
        host.placeViews()
        invalidate()
        if (windows.values.any { !it.isShowing }) host.postOnAnimation(apply)
    }
    /** The ComposeView moved on the screen: what is placed from its corner moves along. */
    fun reposition() { if (!isEmpty) { host.removeCallbacks(apply); moved = true; host.post(apply) } }
    private var moved = false
    fun invalidate() { for (w in windows.values) w.invalidate() }
    /** The view left its window: theirs go too, and come back with it. */
    fun detach() {
        host.removeCallbacks(apply)
        for (w in windows.values) { host.takeBackViews(w); w.dismiss() }
        windows.clear()
    }
    fun reattach() { if (entries.isNotEmpty()) host.post(apply) }
    fun dismissAll() { detach(); entries = emptyList() }
    /** The window that shows one of [layers], the chain from a view's layer up to its root. */
    fun showing(layer: Int): PopupLayout? = windows[layer]
}
