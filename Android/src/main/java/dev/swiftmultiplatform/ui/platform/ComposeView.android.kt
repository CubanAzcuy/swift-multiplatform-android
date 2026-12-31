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

// Modified for SwiftMultiplatform: one view does the work of ComposeView and AndroidComposeView. It replays what Swift drew and passes on input, size,
// insets, lifecycle and saved state; the tree itself is in Swift.
package dev.swiftmultiplatform

import kotlin.math.roundToInt
import dev.swiftmultiplatform.foundation.text.selection.AndroidTextFieldOverlays
import dev.swiftmultiplatform.ui.graphics.AndroidImageBitmaps
import dev.swiftmultiplatform.ui.autofill.AndroidAutofillManager
import dev.swiftmultiplatform.ui.platform.AndroidTextToolbar
import dev.swiftmultiplatform.ui.window.PopupLayout
import dev.swiftmultiplatform.ui.window.PopupLayouts

import android.content.Context
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.swiftmultiplatform.haze.Haze
import dev.swiftmultiplatform.haze.HazeGlass
import android.os.Build
import dev.swiftmultiplatform.ui.graphics.BlendModes
import dev.swiftmultiplatform.ui.graphics.CanvasUtils
import dev.swiftmultiplatform.ui.platform.DeviceRenderNode
import dev.swiftmultiplatform.ui.platform.RenderNodeApi29
import dev.swiftmultiplatform.ui.platform.ViewLayerContainer
import android.graphics.*
import android.text.BoringLayout
import android.text.Layout
import android.text.TextDirectionHeuristics
import android.text.StaticLayout
import android.text.TextPaint
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.*
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import dev.swiftmultiplatform.foundation.text.input.internal.LegacyCursorAnchorInfoController
import dev.swiftmultiplatform.foundation.text.input.internal.*
import dev.swiftmultiplatform.ui.text.android.selection.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/** Android's side of Compose's AndroidComposeView: hosts, replays the list, forwards touch. No UI logic. */
class ComposeView @JvmOverloads constructor(context: Context, attrs: android.util.AttributeSet? = null) : ViewGroup(context, attrs) {
    private class Layer(val id: Int, val owner: ComposeView) : DeviceRenderNode.Recording {
        /** The view that records it: movable content can come to another one. */
        var by = owner
        override fun draw(canvas: Canvas) = by.play(canvas, this)
        var animates = false; val redraw = { owner.animate(this) }
        /** GraphicsLayerV29's outsets: the node is that much larger than the layer, and its drawing moved in by them. */
        var ol = 0; var ot = 0; var or = 0; var ob = 0; var paint: Paint? = null
        var parent: Layer? = null; var raised = false; var queued = false; var cut: Path? = null; var partClip = false
        /** The last frame in which something in it changed. */
        var changed = 0; var hazes: ArrayList<Haze>? = null
        val node = DeviceRenderNode.create("l$id", owner); val outline = Outline().apply { alpha = 1f }     // starts at 0, which casts no shadow
        /** Kept because Android discards a RenderNode's drawing once it leaves the tree; a reused row must be recorded again. */
        var commands = IntArray(0); val texts = SparseArray<Layout>(); val images = SparseArray<Bitmap>(); val children = ArrayList<Layer>()
    }
    private var buffer = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder())
    private var w = buffer.asIntBuffer()
    companion object {
        /** Swift's FoundFromView. */
        private const val CONTENT = 1
        private const val CANCELLED = 2
        /** For checks, before the view starts: keeps what each frame took. */
        @JvmField var measures = false
        /** By Swift's layer numbers, for all views: Swift says once that a layer is gone, to whichever view draws next. */
        private val layers = SparseArray<Layer>()
    }
    val number = Bridge.nextViewNumber()
    internal val imeControl by lazy { ImeInsetsControl(this) }
    /** The name the content was given in Swift (`ComposeApp.setContent("name")`); empty for the app's own. */
    private var screen = attrs?.let { a -> context.obtainStyledAttributes(a, dev.swiftmultiplatform.R.styleable.ComposeView).run { val s = getString(dev.swiftmultiplatform.R.styleable.ComposeView_screen); recycle(); s } } ?: ""
    /** Shows another of the app's screens, as AbstractComposeView's setContent. */
    fun setContent(name: String) {
        if (name == screen) return
        screen = name; savedState = null
        if (started) { end(); savedState = null; requestLayout() }
        if (composeViewContext?.view?.isAttachedToWindow == true) createComposition()
    }
    /** Ends the content here; it starts again at the next layout. */
    fun disposeComposition() = end()
    /** AbstractComposeView.showLayoutBounds: a red line around every layout node. */
    var showLayoutBounds: Boolean = false
        set(value) { field = value; if (started) mine { Bridge.showLayoutBounds(value) } }
    /** AbstractComposeView.createComposition: composes now rather than at the first measure or layout. */
    fun createComposition() {
        check(isAttachedToWindow || composeViewContext?.view?.isAttachedToWindow == true) {
            "createComposition requires a previous call to createComposition(ComposeViewContext), or the View to be attached to a window"
        }
        if (started) return
        val m = resources.displayMetrics
        val near = composeViewContext?.view
        start(if (width > 0) width else near?.width?.takeIf { it > 0 } ?: m.widthPixels,
            if (height > 0) height else near?.height?.takeIf { it > 0 } ?: m.heightPixels)
        // Without a window the view has no frames of its own: the window's recomposer sends them.
        if (!isAttachedToWindow) mine { Bridge.detached(true) }
    }
    /** Composes before the view is attached, with what [composeViewContext] gives. */
    fun createComposition(composeViewContext: ComposeViewContext) {
        check(composeViewContext.view.isAttachedToWindow) { "createComposition requires the ComposeViewContext's view to be attached to a window." }
        if (this.composeViewContext !== composeViewContext) {
            end()
            this.composeViewContext = composeViewContext
            treeState.given = composeViewContext.savedStateRegistryOwner
            treeLifecycle.attach(activity, composeViewContext.lifecycleOwner)
        }
        createComposition()
    }
    internal var composeViewContext: ComposeViewContext? = null
        private set
    /** The window recomposer the content composes with, or a context's number; 0 in an `AndroidView` or without either. */
    private var parentNumber = 0
    /** AbstractComposeView.resolveParentCompositionContext: the `AndroidView` around it, the view tree's context, the window's. */
    private fun parentOfContent(): Pair<ViewHolder?, CompositionContext?> {
        composeViewContext?.givenContext?.let { return null to it }
        // With a ComposeViewContext the parent is found from its view.
        val from = composeViewContext?.view ?: this
        var v: View? = from
        while (v != null) {
            if (v is ViewHolder) return v to null
            v.compositionContext?.let { return null to it }
            v = v.parent as? View
        }
        return null to if (from.isAttachedToWindow) from.windowRecomposer else null
    }
    /** Tells Swift, before `start` or `rejoin`, what the content's parent is. */
    private fun tellParent(holder: ViewHolder?, context: CompositionContext?) {
        parentNumber = context?.number ?: 0
        if (holder != null) Bridge.parentComposition(holder.viewId, holder.host.number)
        else if (context != null) Bridge.treeComposition(context.number)
    }
    /** Whether there is a composition, as AbstractComposeView.hasComposition. */
    val hasComposition: Boolean get() = started
    val holders = SparseArray<ViewHolder>()
    internal val natives = NativeViews(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val shrunkOutline = Path(); private val shrinkPaint = Paint().apply { style = Paint.Style.STROKE }; private val layerPaint = Paint()
    private val matrix = Matrix(); private val m9 = FloatArray(9)
    private var wanted = true
    internal var started = false
        private set
    /**
     * The first frame is late while Android sets up the GPU. Asking for the second before the first is handed over
     * leaves the app one buffer ahead of the screen for as long as something animates ("buffer stuffing").
     */
    private var holding = false
    // How long each frame took and what it did, where `measures` is on.
    val swiftNs = ArrayList<Long>(); val replayNs = ArrayList<Long>(); val recorded = ArrayList<Int>(); val propsChanged = ArrayList<Int>()
    val stages = ArrayList<IntArray>()

    /** Where Android 9 has views for layers. */
    internal val layerViews by lazy { ViewLayerContainer(context).also { addView(it) } }
    init {
        setWillNotDraw(false); clipChildren = false; addView(natives); Bridge.logIfDebuggable(context); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private var disposeStrategy: () -> Unit = dev.swiftmultiplatform.ui.platform.ViewCompositionStrategy.Default.installFor(this)
    /** When the content ends, as AbstractComposeView's: by default when the view leaves its window or its pooling container. */
    fun setViewCompositionStrategy(strategy: dev.swiftmultiplatform.ui.platform.ViewCompositionStrategy) {
        disposeStrategy()
        disposeStrategy = strategy.installFor(this)
    }

    internal val nestedScrollInterop by lazy { dev.swiftmultiplatform.ui.platform.NestedScrollInteropConnection(this) }

    // Drag and drop: AndroidDragAndDropManager.android.swift.
    private val localDrag = Any()
    private var dropping: android.view.DragEvent? = null
    /** Popups and dialogs, each in a window of its own, as Compose's. */
    private val windows = PopupLayouts(this)
    /** The semantics nodes of what has windows of its own. */
    internal val windowNodes: List<Int> get() = windows.semantics
    private val area = IntArray(10)
    internal fun startDrag(shadow: Bitmap, clip: String, flags: Int): Boolean {
        val data = dev.swiftmultiplatform.ui.platform.ClipDatas.decode(clip) ?: return false
        return startDragAndDrop(data, dev.swiftmultiplatform.ui.draganddrop.ComposeDragShadowBuilder(shadow), localDrag, flags)
    }
    internal fun requestDragPermission() { dropping?.let { activity?.requestDragAndDropPermissions(it) } }
    override fun onDragEvent(e: android.view.DragEvent): Boolean = drag(e, 0f, 0f)
    internal fun drag(e: android.view.DragEvent, dx: Float, dy: Float): Boolean {
        if (!started) return false
        dropping = e.takeIf { it.action == android.view.DragEvent.ACTION_DROP }
        val clip = e.clipDescription?.let { dev.swiftmultiplatform.ui.platform.ClipDatas.encode(it, dropping?.clipData) }
        return mine { Bridge.drag(e.action, e.x + dx, e.y + dy, clip, e.localState != null) }.also { dropping = null }
    }

    internal val ripples = dev.swiftmultiplatform.material.ripple.Ripples(dev.swiftmultiplatform.material.ripple.RippleContainer(context).also { addView(it) })
    internal val accessibility = AndroidComposeViewAccessibilityDelegateCompat(this)
    private val contentCapture = if (Build.VERSION.SDK_INT >= 29) AndroidContentCaptureManager(this) else null
    /** Accessibility on without an accessibility service, for tests. */
    var forceAccessibilityForTesting by accessibility::forceServicesForTesting
    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = accessibility
    internal inline fun <T> mine(block: () -> T): T = Bridge.on(this, block)
    override fun dispatchHoverEvent(e: MotionEvent): Boolean = mine {
        if (accessibility.dispatchHoverEvent(e)) return@mine true
        hover(e)
        super.dispatchHoverEvent(e)
    }
    /** A mouse or pen over the content; always false, for the windows' sake. */
    internal fun hover(e: MotionEvent): Boolean {
        val tool = e.getToolType(0)
        if (started && (tool == MotionEvent.TOOL_TYPE_MOUSE || tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER)) {
            val exit = e.actionMasked == MotionEvent.ACTION_HOVER_EXIT
            if (tool == MotionEvent.TOOL_TYPE_MOUSE) motionEventAdapter.hover = android.graphics.PointF(e.x, e.y)
            // AndroidComposeView: Android sends an exit right before a press too. It waits, and a press that follows drops it.
            val id = motionEventAdapter.hoverId(e) + 1f
            if (exit && e.x >= 0 && e.x <= width && e.y >= 0 && e.y <= height) {
                if (e.buttonState == 0) { hoverExit?.let(::removeCallbacks); hoverExit = hoverGone(e.x, e.y, tool, id).also { postDelayed(it, 8) } }
            } else { sendHoverExit(); Bridge.mouse(if (exit) 2 else 1, e.x, e.y, tool.toFloat(), id, 0f, 0f) }
        }
        return false
    }
    private var hoverExit: Runnable? = null
    private fun hoverGone(x: Float, y: Float, tool: Int, id: Float) = Runnable { hoverExit = null; if (started) mine { Bridge.mouse(2, x, y, tool.toFloat(), id, 0f, 0f) } }
    /** Sends an exit that still waits, at once. */
    private fun sendHoverExit() { hoverExit?.let { removeCallbacks(it); it.run() } }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean = mine {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL) sendHoverExit() else hoverExit?.let { removeCallbacks(it); hoverExit = null }
        if (started && e.actionMasked == MotionEvent.ACTION_SCROLL && e.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)) {
            val c = android.view.ViewConfiguration.get(context)
            if (Bridge.mouse(3, e.deviceId.toFloat(), 0f, 0f, e.getAxisValue(MotionEvent.AXIS_SCROLL), c.scaledHorizontalScrollFactor, c.scaledVerticalScrollFactor)) return@mine true
        }
        if (started && e.actionMasked == MotionEvent.ACTION_SCROLL && e.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)) {
            val c = android.view.ViewConfiguration.get(context)
            if (Bridge.mouse(0, e.x, e.y, e.getAxisValue(MotionEvent.AXIS_HSCROLL), e.getAxisValue(MotionEvent.AXIS_VSCROLL), c.scaledHorizontalScrollFactor, c.scaledVerticalScrollFactor)) return@mine true
        }
        super.onGenericMotionEvent(e)
    }
    private val indirectPointers by lazy { dev.swiftmultiplatform.ui.input.indirect.IndirectPointers(this) }
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (started && isAttachedToWindow && e.actionMasked != MotionEvent.ACTION_SCROLL && e.isFromSource(android.view.InputDevice.SOURCE_TOUCH_NAVIGATION)) {
            mine { indirectPointers.dispatch(e) }
            return true
        }
        return super.dispatchGenericMotionEvent(e)
    }
    override fun onResolvePointerIcon(e: MotionEvent, pointerIndex: Int): android.view.PointerIcon? = mine {
        val tool = e.getToolType(pointerIndex)
        val stylus = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
        val type = if (!started) 0 else when (val icon = Bridge.pointerIcon(e.getX(pointerIndex), e.getY(pointerIndex), stylus)) {
            1 -> android.view.PointerIcon.TYPE_TEXT; 2 -> android.view.PointerIcon.TYPE_HAND; 3 -> android.view.PointerIcon.TYPE_CROSSHAIR; 0 -> 0; else -> icon
        }
        if (type >= dev.swiftmultiplatform.ui.input.pointer.PointerIcons.FIRST) dev.swiftmultiplatform.ui.input.pointer.PointerIcons.get(type)
        else if (type != 0) android.view.PointerIcon.getSystemIcon(context, type) else super.onResolvePointerIcon(e, pointerIndex)
    }
    private var semanticsBuffer: ByteBuffer? = null
    /** Swift's current semantics tree, or null before the first frame. */
    fun readSemantics(): java.nio.IntBuffer? = mine {
        if (!started) return@mine null
        var b = semanticsBuffer ?: ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
        var n = Bridge.semantics(b)
        if (n < 0) { b = ByteBuffer.allocateDirect(-n * 8).order(ByteOrder.nativeOrder()); n = Bridge.copy(b) }
        semanticsBuffer = b
        b.asIntBuffer().apply { limit(n) }
    }

    fun host(id: Int, v: View, lifecycle: Int = -1, savedState: androidx.savedstate.SavedStateRegistryOwner? = null) {
        val h = ViewHolder(context, v, this, id); h.layoutDirection = layoutDirection; holders.put(id, h)
        if (lifecycle >= 0) h.lifecycle(lifecycle)
        savedState?.let { h.setViewTreeSavedStateRegistryOwner(it) }
        natives.addView(h); h.requestApplyInsets()
    }
    fun unhost(id: Int) { val h = holders[id] ?: return; if (h.hasFocus()) h.clearFocus(); holders.remove(id); h.node.discardDisplayList(); h.removeAllViews(); (h.parent as? ViewGroup)?.removeView(h) }
    /** The touch that Swift is being told about. */
    private var touching: MotionEvent? = null
    fun touchView(id: Int, cancel: Boolean): Boolean {
        val h = holders[id] ?: return false
        touching?.let { return h.touch(it, cancel) }
        if (!cancel) return false
        // Cancelled outside a touch, a view that leaves the content for one (emptyCancelMotionEventScope).
        val now = android.os.SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        e.source = android.view.InputDevice.SOURCE_UNKNOWN
        return h.touch(e, true).also { e.recycle() }
    }
    fun motionEvent(time: Long, dx: Float, dy: Float, cancel: Boolean): MotionEvent? {
        val t = touching?.takeIf { it.eventTime == time } ?: return null
        return MotionEvent.obtain(t).apply { offsetLocation(dx, dy); if (cancel) action = MotionEvent.ACTION_CANCEL }
    }
    /** A native view took the focus: a Swift text field gives it up. */
    override fun requestChildFocus(child: View, focused: View) { nativeTookFocus(); super.requestChildFocus(child, focused) }
    internal fun nativeTookFocus() { if (started) mine { if (Bridge.hasField()) Bridge.clearFocus() } }
    /** A field of this view gives up the focus when another view takes it. */
    override fun onFocusChanged(gain: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gain, direction, previous)
        if (!gain && started && !hasFocus()) mine { Bridge.clearFocus() }
        // AndroidComposeView.requestFocus: a direction key that brings the focus here gives it to what is first on that side.
        else if (gain && started && !focusingSelf && !isInTouchMode) mine {
            Bridge.enterFocus(direction, previous != null, previous?.left ?: 0, previous?.top ?: 0, previous?.right ?: 0, previous?.bottom ?: 0)
        }
    }
    /** Set while the view asks for the focus itself: no direction key brought it. */
    private var focusingSelf = false
    /** True if the view has the focus itself afterwards. */
    internal fun takeFocus(): Boolean { focusingSelf = true; try { return requestFocus() } finally { focusingSelf = false } }
    /** AndroidComposeView's findNextNonChildView: the next view in [direction] that isn't in this one. */
    internal fun leave(direction: Int): Boolean {
        val root = rootView as ViewGroup
        var next: View? = this
        while (next != null) {
            next = android.view.FocusFinder.getInstance().findNextFocus(root, next, direction)
            if (next === this) return false
            if (next != null && !contains(next)) return next.requestFocus(direction)
        }
        return false
    }
    private fun contains(v: View) = generateSequence(v.parent) { it.parent }.any { it === this }
    /** From an embedded view the search goes on in the content, whose targets Android doesn't see. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        if (!started || focused == null || focused === this) return super.focusSearch(focused, direction)
        val holder = (0 until holders.size()).map { holders.valueAt(it) }.firstOrNull { h -> generateSequence(focused.parent) { it.parent }.any { it === h } }
            ?: return super.focusSearch(focused, direction)
        // Within the view first.
        android.view.FocusFinder.getInstance().findNextFocus(holder, focused, direction)?.takeIf { it !== focused }?.let { return it }
        // Another embedded view that way: the content's target takes the focus only if it is the better one.
        val other = android.view.FocusFinder.getInstance().findNextFocus(this, focused, direction)?.takeIf { it !== this && it !== focused }
        val from = Rect(); val to = Rect()
        focused.getFocusedRect(from); offsetDescendantRectToMyCoords(focused, from)
        if (other != null) {
            other.getFocusedRect(to); offsetDescendantRectToMyCoords(other, to)
        }
        // Only an answer: a text field asks this while it opens the keyboard, to know whether there is a next one. The focus moves in requestFocus.
        found = null
        return when (mine { Bridge.searchFocusFromView(direction, other != null, from.left, from.top, from.right, from.bottom, to.left, to.top, to.right, to.bottom) }) {
            CANCELLED -> focused
            CONTENT -> { found = Found(focused, direction, other != null, from, to); this }
            else -> other ?: super.focusSearch(focused, direction)
        }
    }
    /** What the last [focusSearch] found in the content, seen from [focused]. */
    private class Found(focused: View, val direction: Int, val hasOther: Boolean, val from: Rect, val to: Rect) { val focused = java.lang.ref.WeakReference(focused) }
    private var found: Found? = null
    /** Android asks for what [focusSearch] answered: the content's target takes the focus from the embedded view. */
    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        val f = found; found = null
        if (f != null && !focusingSelf && f.direction == direction && f.focused.get().let { it != null && it.isFocused } &&
            mine { Bridge.moveFocusFromView(direction, f.hasOther, f.from.left, f.from.top, f.from.right, f.from.bottom, f.to.left, f.to.top, f.to.right, f.to.bottom) }) return true
        return super.requestFocus(direction, previouslyFocusedRect)
    }
    /** The keyboard belongs to the view that said last that it has the focus. One that has it, and isn't asked by the keyboard, says so again. */
    private fun claimKeyboard() { if (isFocused && hasWindowFocus() && !imm.isActive(this)) super.onFocusChanged(true, FOCUS_DOWN, null) }
    fun swiftWantsFrame() {
        val tick = WindowRecomposer.ticking
        // Asked while the window's recomposer composes: drawn in this frame. Popups' windows would draw before it.
        if (tick != 0L && !holding && isShown && width > 0 && height > 0 && windows.isEmpty) { wanted = true; frames.at(tick); invalidate() }
        else if (!wanted) { wanted = true; if (!holding) frames.schedule() }
    }
    private val frames = AndroidUiFrameClock(this) {
        // Not possible now: the draw makes it, or whatever ends the wait.
        if (started && lifecycle >= 2 && isAttachedToWindow && wanted && !holding) { mine { runFrame() }; changedFrame } else true
    }
    /** Whether the last frame gave anything to draw. */
    private var changedFrame = true

    /** Some side is measured by the content: Swift keeps the constraints, and asks for a new layout when the size changes. */
    private var wraps = false
    /** AndroidComposeView.onMeasure: a side that isn't EXACTLY takes the content's size. */
    override fun onMeasure(ws: Int, hs: Int) {
        val wm = MeasureSpec.getMode(ws); val hm = MeasureSpec.getMode(hs)
        var w = MeasureSpec.getSize(ws); var h = MeasureSpec.getSize(hs)
        val exact = wm == MeasureSpec.EXACTLY && hm == MeasureSpec.EXACTLY
        // Another padding is part of what is measured.
        if (started && sentPadding != padding()) sendWindow(windowSize.first, windowSize.second)
        // To measure the content it has to be there. Until the view has its size, an open side counts as the screen's.
        if (!exact && !started && isAttachedToWindow) {
            val m = resources.displayMetrics
            start(if (wm == MeasureSpec.UNSPECIFIED || w <= 0) m.widthPixels else w, if (hm == MeasureSpec.UNSPECIFIED || h <= 0) m.heightPixels else h)
        }
        if (started && (!exact || wraps)) {
            wraps = !exact
            val size = mine { Bridge.measure(if (wm == MeasureSpec.EXACTLY) w else 0, if (wm == MeasureSpec.UNSPECIFIED) -1 else w,
                if (hm == MeasureSpec.EXACTLY) h else 0, if (hm == MeasureSpec.UNSPECIFIED) -1 else h) }
            w = (size shr 32).toInt(); h = size.toInt()
        }
        setMeasuredDimension(w, h)
        natives.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        natives.layout(0, 0, r - l, b - t)
        if (r <= l || b <= t) return
        if (started && changed) post { updateArea() }
        if (!started) start(r - l, b - t) else if (changed || windowSize != (r - l to b - t) || sentPadding != padding()) sendWindow(r - l, b - t)
    }
    /** The size Swift was last told. */
    private var windowSize = 0 to 0
    private var sentPadding = listOf(0, 0, 0, 0)
    private fun padding() = listOf(paddingLeft, paddingTop, paddingRight, paddingBottom)
    private fun start(w: Int, h: Int) {
        started = true; Bridge.started(this)
        mine {
            writeWindow(w, h); val tree = treeState.restore()
            val models = ViewModelNumber.of(this@ComposeView, composeViewContext?.viewModelStoreOwner) ?: activity?.let { ActivityStores.of(it) } ?: 0
            // Inside an AndroidView the content takes what is provided around that; else what the view tree names.
            val (holder, context) = parentOfContent()
            tellParent(holder, context)
            Bridge.start(number, screen, models, Bridge.text, savedState ?: tree); savedState = null
            Bridge.lifecycle(lifecycle); insetsListener.send(); updatePosition(true)
            contentCapture?.setStarted(lifecycle >= 2)
            if (showLayoutBounds) Bridge.showLayoutBounds(true)
        }
        wanted = true; holdUntilCommitted(); invalidate()
    }

    // The window: size and settings, insets, lifecycle, saved state, Back.
    private fun writeWindow(w: Int, h: Int) {
        windowSize = w to h; sentPadding = padding(); sentDirection = layoutDirection
        val c = resources.configuration; val m = accessibility.manager
        var f = 0
        if (c.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES) f = f or 1
        if (layoutDirection == LAYOUT_DIRECTION_RTL) f = f or 2
        if (hasWindowFocus() || !isAttachedToWindow || windows.focused != null) f = f or 4
        if (m.isEnabled && m.isTouchExplorationEnabled) f = f or 8
        // AccessibilityServiceStateProvider.android.kt: Switch Access and Voice Access, told by name from Android 13 on.
        if (m.isEnabled && Build.VERSION.SDK_INT >= 33) {
            val names = m.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC).mapNotNull { it.settingsActivityName }
            if (names.any { it.contains("SwitchAccess", ignoreCase = true) }) f = f or 16
            if (names.any { it.contains("VoiceAccess", ignoreCase = true) }) f = f or (1 shl 20)
        }
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) f = f or 32
        if (Build.VERSION.SDK_INT >= 31 && c.fontWeightAdjustment in 1..1000) f = f or 64
        // PlatformPasswordVisibilitySettingImpl: one setting, and from Android 17 on one each for touch and a physical keyboard.
        if (Build.VERSION.SDK_INT >= 37) {
            if (android.text.ShowSecretsSetting.shouldShowTouchInput(context)) f = f or 256
            if (android.text.ShowSecretsSetting.shouldShowPhysicalInput(context)) f = f or (1 shl 21)
        } else if (android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.TEXT_SHOW_PASSWORD, 1) != 0) f = f or 256 or (1 shl 21)
        if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)) f = f or 1024
        if (hasKeyboardAndMouse()) f = f or 128
        if (!isInTouchMode) f = f or 512
        f = f or dev.swiftmultiplatform.ui.adaptive.deviceFacts(context, docked)
        val dialog = resources.getIdentifier("config_prefDialogWidth", "dimen", "android")
        Bridge.writeWindow(w, h, resources.displayMetrics.density, c.fontScale, f, if (dialog != 0) resources.getDimensionPixelSize(dialog) else Math.round(320 * resources.displayMetrics.density), folds.words(), touchSettings())
    }
    /** AndroidViewConfiguration.android.kt: times in milliseconds, distances and speeds in pixels; -1 where this Android has none. */
    private fun touchSettings(): IntArray {
        val v = android.view.ViewConfiguration.get(context); val pen = Build.VERSION.SDK_INT >= 34
        return intArrayOf(android.view.ViewConfiguration.getLongPressTimeout(), android.view.ViewConfiguration.getDoubleTapTimeout(), v.scaledTouchSlop,
            v.scaledMaximumFlingVelocity, v.scaledMinimumFlingVelocity, if (pen) v.scaledHandwritingSlop else -1, if (pen) v.scaledHandwritingGestureLineMargin else -1,
            fontWeightAdjustment(), context.readAnimationScale().toRawBits(), *configurationWords(resources.configuration), paddingLeft, paddingTop, paddingRight, paddingBottom)
    }
    /** AndroidFontResolveInterceptor's getFontWeightAdjustment: 0 before Android 12 or when not set. */
    private fun fontWeightAdjustment(): Int {
        if (Build.VERSION.SDK_INT < 31) return 0
        val a = resources.configuration.fontWeightAdjustment
        return if (a == android.content.res.Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED) 0 else a
    }
    private var docked = false
    /** Compose's dock receiver: docked or undocked while the app is open. */
    private val dockEvents = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            val now = intent.getIntExtra(android.content.Intent.EXTRA_DOCK_STATE, android.content.Intent.EXTRA_DOCK_STATE_UNDOCKED) != android.content.Intent.EXTRA_DOCK_STATE_UNDOCKED
            if (now != docked) { docked = now; sendWindow() }
        }
    }
    private val folds = dev.swiftmultiplatform.window.FoldingFeatures(this) { sendWindow() }
    private val inputManager get() = context.getSystemService(android.hardware.input.InputManager::class.java)
    private val inputDevices = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) = sendWindow()
        override fun onInputDeviceRemoved(id: Int) = sendWindow()
        override fun onInputDeviceChanged(id: Int) = sendWindow()
    }
    /** BasicSecureTextField's and WindowRecomposer's observer: "Show passwords" and the animator duration scale reach Swift with the window. */
    private var secrets: Runnable? = null
    private val showPassword = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = sendWindow()
    }
    /** material3's PrecisionPointer: real devices only, and a drawing tablet is no mouse. */
    private fun hasKeyboardAndMouse(): Boolean {
        var keyboard = false; var mouse = false
        for (id in android.view.InputDevice.getDeviceIds()) {
            val d = android.view.InputDevice.getDevice(id) ?: continue
            if (d.isVirtual) continue
            if (d.supportsSource(android.view.InputDevice.SOURCE_KEYBOARD) && d.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) keyboard = true
            if (d.supportsSource(android.view.InputDevice.SOURCE_MOUSE) && !d.supportsSource(android.view.InputDevice.SOURCE_STYLUS)) mouse = true
        }
        return keyboard && mouse
    }
    /** Compose's InputModeManager follows this. */
    private val touchMode = android.view.ViewTreeObserver.OnTouchModeChangeListener { sendWindow() }
    private fun sendWindow(w: Int = width, h: Int = height) { if (started && w > 0 && h > 0) mine { writeWindow(w, h); Bridge.update() } }
    /** An accessibility service came or went: the window's words say which run. */
    internal fun accessibilityChanged() = sendWindow()
    /** The View's direction, which a parent or android:layoutDirection may set, is the content's. */
    private var sentDirection = -1
    override fun onRtlPropertiesChanged(direction: Int) {
        super.onRtlPropertiesChanged(direction)
        // Null while the View's own constructor runs.
        if (sentDirection != -1 && sentDirection != direction) sendWindow()
    }
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c); sendWindow()
        // enableEdgeToEdge's own listener puts the phone's theme back on a turn; what the app chose comes after it.
        if (darkBarIcons != null) post { applyBarIcons() }
    }
    /** What the app chose with setDarkSystemBarIcons; null while it follows the phone. */
    private var darkBarIcons: Boolean? = null
    private fun applyBarIcons() {        // dark icons in the system bars, for a light app
        val dark = darkBarIcons ?: return
        val w = (context as? android.app.Activity)?.window ?: return
        if (Build.VERSION.SDK_INT >= 30) w.insetsController?.setSystemBarsAppearance(if (dark) LIGHT_BARS else 0, LIGHT_BARS)
        else @Suppress("DEPRECATION") { val f = SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; val v = w.decorView; v.systemUiVisibility = if (dark) v.systemUiVisibility or f else v.systemUiVisibility and f.inv() }
    }
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has && lifecycle < 3 && !treeLifecycle.isOwn) lifecycle = 3        // a view added to a running activity has seen none of its calls
        sendWindow()
    }

    private val insetsListener = InsetsListener(this)
    /** While a dialog has a window of its own, the insets are that window's: it is the one the keyboard comes up in. */
    internal fun sendInsets(values: IntArray, from: View = this) {
        // A dialog's window has insets of its own, for its content; of several the one in front.
        if (!started || from !== this && from !== windows.dialog) return
        mine { Bridge.writeWords(values); if (from === this) Bridge.insets() else Bridge.dialogInsets() }
    }
    /** The last dialog's window is gone. */
    internal fun insetsBack() { insetsListener.send(); requestApplyInsets() }

    /** AbstractComposeView.consumeWindowInsets: whether the views under this one are told that the insets are used up. */
    var consumeWindowInsets = false
        set(value) { if (field != value) { field = value; insetsListener.setAnimationCallback(); requestApplyInsets() } }

    /** Under a dialog the bars' icons are light, as Compose's dialog window makes them. */
    private var iconsBefore = -1
    private fun updateBarIcons() {
        if (Build.VERSION.SDK_INT < 30) return
        val c = windowInsetsController ?: return; val dialog = Bridge.hasDialog()     // false where the dialog has a window
        if (dialog && iconsBefore < 0) { iconsBefore = c.systemBarsAppearance; c.setSystemBarsAppearance(0, LIGHT_BARS) }
        else if (!dialog && iconsBefore >= 0) { c.setSystemBarsAppearance(iconsBefore and LIGHT_BARS, LIGHT_BARS); iconsBefore = -1 }
    }

    private var frameWatch: android.view.Window.OnFrameMetricsAvailableListener? = null
    /** The one vote a view casts (Compose's `View.requestedFrameRate`, from Android 15). */
    internal fun preferFrameRate(rate: Float) { if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = rate }
    internal fun watchFrames(on: Boolean) {
        val window = activity?.window ?: return
        frameWatch?.let { window.removeOnFrameMetricsAvailableListener(it); frameWatch = null }
        if (!on) return
        val watch = android.view.Window.OnFrameMetricsAvailableListener { _, m, _ ->
            val new = Build.VERSION.SDK_INT >= 31
            if (started) mine { Bridge.frameShown(m.getMetric(android.view.FrameMetrics.INTENDED_VSYNC_TIMESTAMP), m.getMetric(android.view.FrameMetrics.TOTAL_DURATION),
                if (new) m.getMetric(android.view.FrameMetrics.GPU_DURATION) else 0, if (new) m.getMetric(android.view.FrameMetrics.DEADLINE) else 0, display?.refreshRate ?: 60f) }
        }
        window.addOnFrameMetricsAvailableListener(watch, android.os.Handler(android.os.Looper.getMainLooper()))
        frameWatch = watch
    }

    private var savedState: ByteArray? = null
    private class Saved(val state: android.os.Parcelable?, val swift: ByteArray?) : android.os.Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(p: android.os.Parcel, flags: Int) { p.writeParcelable(state, flags); p.writeByteArray(swift) }
        companion object {
            @JvmField val CREATOR = object : android.os.Parcelable.ClassLoaderCreator<Saved> {
                @Suppress("DEPRECATION") override fun createFromParcel(p: android.os.Parcel, l: ClassLoader?) = Saved(p.readParcelable(l ?: Saved::class.java.classLoader), p.createByteArray())
                override fun createFromParcel(p: android.os.Parcel) = createFromParcel(p, null)
                override fun newArray(n: Int) = arrayOfNulls<Saved>(n)
            }
        }
    }
    /** `rememberSaveable`. Android only asks views that have an id. */
    override fun onSaveInstanceState(): android.os.Parcelable = Saved(super.onSaveInstanceState(), if (started) mine { Bridge.save() } else savedState)
    override fun onRestoreInstanceState(s: android.os.Parcelable?) {
        if (s is Saved) { super.onRestoreInstanceState(s.state); savedState = s.swift } else super.onRestoreInstanceState(s)
    }

    private val activity: android.app.Activity? = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull()
    /** 1 made, 2 started, 3 resumed. Outside an activity the content is always resumed. */
    private var lifecycle = if (activity == null) 3 else 1
        set(v) { field = v; if (started) { mine { Bridge.lifecycle(v) }; contentCapture?.setStarted(v >= 2) } }
    // WrappedComposition: the owner's ON_DESTROY ends the content, whatever the strategy.
    private val treeLifecycle = ViewTreeLifecycle(this, { end() }) { lifecycle = it }
    private val treeState = ViewTreeSavedState(this) { if (started) mine { Bridge.save() } else savedState }
    private val trimmed = ComposeViewContextCallback { if (started) mine { Bridge.trimMemory() } }
    internal fun activityState(a: android.app.Activity, state: Int) { if (a === activity && !treeLifecycle.isOwn) lifecycle = state }
    internal fun livesIn(a: android.app.Activity) = a === activity
    // Registered from the start: the view joins its window only after the activity has resumed.
    init { activity?.application?.registerActivityLifecycleCallbacks(ActivityWatch(this)) }

    /** For an activity of your own: call it from `onBackPressed`. False when the content has no use for Back. */
    fun goBack() = started && mine { Bridge.goBack() }
    /** Android 13 and later ask in advance who takes Back; before that it comes as a key. */
    private var backCallback: Any? = null
    private fun updateBack(can: Boolean = started && mine { Bridge.canGoBack() }) {
        if (Build.VERSION.SDK_INT < 33) return
        val d = findOnBackInvokedDispatcher() ?: return
        val old = backCallback as android.window.OnBackInvokedCallback?
        if (can && old == null) backCallback = newBackCallback().also { d.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, it) }
        else if (!can && old != null) { d.unregisterOnBackInvokedCallback(old); backCallback = null }
    }

    /** Android 14 and later also tell how far the back gesture is. */
    internal fun newBackCallback(): android.window.OnBackInvokedCallback {
        if (Build.VERSION.SDK_INT < 34) return android.window.OnBackInvokedCallback { mine { Bridge.goBack() } }
        return object : android.window.OnBackAnimationCallback {
            override fun onBackStarted(e: android.window.BackEvent) { if (started) mine { Bridge.backStarted(e.touchX, e.touchY, e.progress, e.swipeEdge) } }
            override fun onBackProgressed(e: android.window.BackEvent) { if (started) mine { Bridge.backProgressed(e.touchX, e.touchY, e.progress, e.swipeEdge) } }
            override fun onBackCancelled() { if (started) mine { Bridge.backCancelled() } }
            override fun onBackInvoked() { mine { Bridge.goBack() } }
        }
    }

    private fun holdUntilCommitted() {
        if (!holdFirstFrame || Build.VERSION.SDK_INT < 29) return
        holding = true
        viewTreeObserver.registerFrameCommitCallback { post { holding = false; if (wanted) frames.schedule() } }
    }

    private fun f(i: Int) = Float.fromBits(w.get(i))
    private fun layer(id: Int) = layers[id] ?: Layer(id, this).also { layers.put(id, it) }

    override fun dispatchDraw(canvas: Canvas) {
        if (!started) return
        mine { drawing = true; try { drawContent(canvas) } finally { drawing = false }; cursorAnchor.onDrawn() }
    }
    private var drawing = false
    /** Swift's frame: composition, layout and the drawing that changed. */
    private fun runFrame() {
        wanted = false
        val t0 = System.nanoTime()
        var n = Bridge.frame(buffer, frames.frameTimeNanos())
        if (n < 0) { buffer = ByteBuffer.allocateDirect(-n * 8).order(ByteOrder.nativeOrder()); w = buffer.asIntBuffer(); n = Bridge.copy(buffer) }
        val t1 = System.nanoTime()
        anyRecorded = false; stamp++
        if (n > 0) replay(n)
        if (!windows.isEmpty) placeViews()
        if (anyRecorded) for (r in roots) restore(layer(r))
        val t2 = System.nanoTime()
        changedFrame = n > 0 || anyRecorded
        if (changedFrame) windows.invalidate()
        for (w in windows.all()) w.accessibility.onFrame()
        accessibility.onFrame(); contentCapture?.onFrame(); textOverlays.onFrame(); magnifiers.onFrame(); updateBack(); updateBarIcons()
        if (measures) {
            swiftNs += t1 - t0; replayNs += t2 - t1; recorded += if (n > 0) Bridge.stat(2) else 0; propsChanged += if (n > 0) Bridge.stat(3) else 0
            stages += intArrayOf(Bridge.stat(4), Bridge.stat(5), Bridge.stat(6))
        }
        if (wanted && !holding) frames.schedule()
    }
    private fun drawContent(canvas: Canvas) {
        if (!wanted && animating.isNotEmpty()) stamp++
        if (wanted) runFrame()
        drawEdges()
        if (returned) { returned = false; for (r in roots) restore(layer(r)) }
        for (i in 0 until holders.size()) { val h = holders.valueAt(i); if (h.isLayoutRequested && h.width > 0) h.placeAt(h.left, h.top, h.width, h.height); if (h.dirty) changed(viewLayers[h.viewId]); h.recordIfNeeded() }
        recordHazes()
        for ((i, r) in roots.withIndex()) {
            if (i > 0 && windows.has(r)) continue
            layer(r).node.drawInto(canvas)
            if (i == 0) drawChild(canvas, natives, drawingTime)      // popups and dialogs are above native views
        }
    }

    /**
     * ui-test's captureToImage (AndroidImageHelpers.android.kt): the pixels of a part of this view, popups and dialogs in
     * windows of their own over it; [only] a dialog's layer alone, as PixelCopy of its window has it, or 0. Compose copies the
     * window or takes a screenshot; a test here holds the main thread, so no new frame reaches the screen: the same RenderNodes
     * are drawn once more, by a renderer of this call's own. SurfaceViews are not in it.
     */
    internal fun captureRegion(left: Int, top: Int, width: Int, height: Int, only: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < 29 || width <= 0 || height <= 0) return null
        // What the test's own frames drew and this view hasn't heard of.
        mine {
            var n = Bridge.untold(buffer)
            if (n < 0) { buffer = ByteBuffer.allocateDirect(-n * 8).order(ByteOrder.nativeOrder()); w = buffer.asIntBuffer(); n = Bridge.copy(buffer) }
            if (n > 0) { stamp++; replay(n) }
        }
        val node = android.graphics.RenderNode("captureToImage")
        node.setPosition(0, 0, width, height)
        val canvas = node.beginRecording()
        canvas.translate(-left.toFloat(), -top.toFloat())
        for ((i, r) in roots.withIndex()) {
            if (only != 0 && r != only) continue
            val l = layers[r] ?: continue
            restore(l)
            val window = if (i > 0) windows.showing(r) else null
            val dim = window?.entry?.dim ?: -1f
            if (dim > 0f) canvas.drawColor((dim * 255).toInt() shl 24)
            l.node.drawInto(canvas)
            if (i == 0) natives.draw(canvas)
            else window?.let { p -> canvas.save(); canvas.translate((p.entry.x + p.natives.left).toFloat(), (p.entry.y + p.natives.top).toFloat()); p.natives.draw(canvas); canvas.restore() }
        }
        node.endRecording()
        val reader = android.media.ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 1,
            android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        val renderer = android.graphics.HardwareRenderer()
        try {
            renderer.setSurface(reader.surface)
            renderer.isOpaque = false
            renderer.setContentRoot(node)
            // Shadows are lit as the window's are.
            val theme = context.obtainStyledAttributes(intArrayOf(android.R.attr.ambientShadowAlpha, android.R.attr.spotShadowAlpha))
            renderer.setLightSourceAlpha(theme.getFloat(0, 0.039f), theme.getFloat(1, 0.19f))
            theme.recycle()
            val d = resources.displayMetrics.density
            val at = IntArray(2); getLocationOnScreen(at)
            renderer.setLightSourceGeometry(resources.displayMetrics.widthPixels / 2f - at[0] - left, -(at[1] + top).toFloat(), 500 * d, 800 * d)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = reader.acquireNextImage() ?: return null
            val pixels = image.hardwareBuffer ?: return null
            val bitmap = Bitmap.wrapHardwareBuffer(pixels, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))?.copy(Bitmap.Config.ARGB_8888, false)
            pixels.close(); image.close()
            return bitmap
        } finally { renderer.destroy(); reader.close() }
    }

    /** A popup's or dialog's layer, in its own window, in the ComposeView's coordinates. */
    internal fun drawWindow(canvas: Canvas, id: Int) {
        val l = layers[id] ?: return
        restore(l); l.node.drawInto(canvas)
    }
    override fun onDescendantInvalidated(child: View, target: View) { super.onDescendantInvalidated(child, target); windows.invalidate() }
    /** Whether the place on the screen is on the view or on one of its windows. */
    internal fun isOnContent(x: Float, y: Float): Boolean {
        val at = IntArray(2)
        return (listOf<View>(this) + windows.all()).any { v -> v.getLocationOnScreen(at); x >= at[0] && y >= at[1] && x < at[0] + v.width && y < at[1] + v.height }
    }
    /** Embedded views live in the window that shows them. */
    internal fun placeViews() {
        for (i in 0 until holders.size()) {
            val h = holders.valueAt(i)
            var l = viewLayers[h.viewId] ?: continue
            while (true) l = l.parent ?: break
            val target = windows.showing(l.id)?.takeIf { it.isShowing }?.natives ?: natives
            if (h.parent !== target) { (h.parent as? ViewGroup)?.removeView(h); target.addView(h) }
        }
    }
    internal fun takeBackViews(w: PopupLayout) {
        while (w.natives.childCount > 0) { val h = w.natives.getChildAt(0); w.natives.removeView(h); natives.addView(h) }
    }
    internal fun accessibilityOf(holder: ViewHolder) = (holder.parent?.parent as? PopupLayout)?.accessibility ?: accessibility
    /** What the input method talks to: the window that has the focus. */
    internal val inputView: View get() = windows.focused ?: this
    /** The popup's or dialog's window that the last finger came down on; null for the view itself. */
    internal var touchedWindow: dev.swiftmultiplatform.ui.window.PopupLayout? = null
    internal fun windowToken(layer: Int, token: android.os.IBinder) { windows.tokens[layer] = token }
    /** What content capture hears of from the popups' and dialogs' windows. */
    internal fun windowCaptureNodes() = windows.all().flatMap { it.accessibility.captureNodes() }
    /** Where [inputView]'s corner is, in the ComposeView's pixels. */
    internal val inputOrigin: Pair<Int, Int> get() = windows.focused?.let { it.entry.x to it.entry.y } ?: (0 to 0)
    /** Set while Swift wants the software keyboard. */
    private var wantsKeyboard = false
    internal fun windowFocusChanged(w: PopupLayout, has: Boolean) {
        sendWindow()
        if (!has || !started || !mine { Bridge.hasInput() }) return
        imm.restartInput(w)
        if (wantsKeyboard) w.post { imm.showSoftInput(w, 0) }
    }
    /**
     * Tells Swift where the windows of popups and dialogs go, in pixels from this view's corner: the origin of the window a
     * popup is attached to and the size a dialog can cover, what PopupLayout tells a position provider the window's size is
     * (the visible display frame), and where the window manager lets a popup's window be (outside the system bars).
     */
    private fun updateArea() {
        if (!started || !isAttachedToWindow || width <= 0 || height <= 0) return
        val root = rootView
        val at = IntArray(2); getLocationOnScreen(at)
        val r = IntArray(2); root.getLocationOnScreen(r)
        val visible = Rect(); getWindowVisibleDisplayFrame(visible)
        val screen = Rect(); val bounds = Rect()
        if (Build.VERSION.SDK_INT >= 30) {
            val m = context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
            screen.set(m.bounds); bounds.set(m.bounds)
            val bars = m.windowInsets.getInsets(android.view.WindowInsets.Type.systemBars())
            bounds.set(bounds.left + bars.left, bounds.top + bars.top, bounds.right - bars.right, bounds.bottom - bars.bottom)
        } else {
            screen.set(r[0], r[1], r[0] + root.width, r[1] + root.height); bounds.set(visible)
        }
        val now = intArrayOf(r[0] - at[0], r[1] - at[1], screen.width(), screen.height(), visible.width(), visible.height(),
            bounds.left - at[0], bounds.top - at[1], bounds.right - at[0], bounds.bottom - at[1])
        if (now.contentEquals(area)) return
        now.copyInto(area)
        mine { Bridge.overlayArea(now[0], now[1], now[2], now[3], now[4], now[5], now[6], now[7], now[8], now[9]) }
    }

    /** Android throws away every RenderNode's drawing while the window is hidden, and Swift has nothing new to send on return. */
    private var returned = false
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); if (visibility == VISIBLE) { windowReturned(); invalidate() } }
    private fun windowReturned() {
        returned = true
        if (Build.VERSION.SDK_INT >= 29) return
        for (k in 0 until layers.size()) layers.valueAt(k).let { if (it.owner === this) it.node.windowReturned() }
        for (k in 0 until holders.size()) holders.valueAt(k).node.windowReturned()
    }
    override fun onAttachedToWindow() {
        docked = dev.swiftmultiplatform.ui.adaptive.isDocked(context)
        context.registerReceiver(dockEvents, android.content.IntentFilter(android.content.Intent.ACTION_DOCK_EVENT))
        super.onAttachedToWindow(); returned = true; inputManager.registerInputDeviceListener(inputDevices, null); viewTreeObserver.addOnTouchModeChangeListener(touchMode)
        context.contentResolver.registerContentObserver(android.provider.Settings.System.getUriFor(android.provider.Settings.System.TEXT_SHOW_PASSWORD), false, showPassword)
        if (Build.VERSION.SDK_INT >= 37) secrets = android.text.ShowSecretsSetting.registerCallback(context) { sendWindow() }
        context.contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, showPassword)
        treeLifecycle.attach(activity, composeViewContext?.lifecycleOwner); context.registerComponentCallbacks(trimmed)
        viewTreeObserver.addOnGlobalLayoutListener(layoutWatch); viewTreeObserver.addOnScrollChangedListener(scrollWatch)
        activity?.let { folds.start(it) }
        if (rootView.findFocus() == null) takeFocus()          // the first view in the window; a second one doesn't take it away
        if (hasWindowFocus() && lifecycle < 3) lifecycle = 3
        if (!started) requestLayout()
        else {
            mine { Bridge.detached(false) }
            // Another window than the one it composed for (or its first one): the content starts anew with that recomposer.
            if (composeViewContext == null) {
                val (holder, context) = parentOfContent()
                if (holder == null && context != null && context.number != parentNumber) mine { tellParent(null, context); Bridge.rejoin() }
            }
        }
        windows.reattach()
        sendWindow(); invalidate()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); if (isVisible) { windowReturned(); invalidate() } }

    override fun onScrollCaptureSearch(localVisibleRect: Rect, windowOffset: android.graphics.Point, targets: java.util.function.Consumer<android.view.ScrollCaptureTarget>) {
        if (Build.VERSION.SDK_INT >= 31 && started) ComposeScrollCaptureCallback.search(this, targets)
    }
    init { if (Build.VERSION.SDK_INT >= 31) scrollCaptureHint = SCROLL_CAPTURE_HINT_INCLUDE }
    @android.annotation.TargetApi(31)
    override fun onCreateVirtualViewTranslationRequests(virtualIds: LongArray, supportedFormats: IntArray, requestsCollector: java.util.function.Consumer<android.view.translation.ViewTranslationRequest>) {
        contentCapture?.onCreateVirtualViewTranslationRequests(virtualIds, requestsCollector)
    }
    @android.annotation.TargetApi(31)
    override fun onVirtualViewTranslationResponses(response: android.util.LongSparseArray<android.view.translation.ViewTranslationResponse>) {
        contentCapture?.onVirtualViewTranslationResponses(response)
    }

    /** AndroidComposeView's updatePositionCacheAndDispatch: the view can move without anything of ours changing (a scrolled or dragged parent). */
    private val position = IntArray(6)
    private val positionNow = IntArray(2)
    private fun updatePosition(force: Boolean = false) {
        if (!started) return
        getLocationInWindow(positionNow); val wx = positionNow[0]; val wy = positionNow[1]
        getLocationOnScreen(positionNow)
        val w = rootView.width; val h = rootView.height
        updateArea()
        // How this view and what it is in are scaled or turned (the linear part of the view-to-window matrix).
        viewToWindow.reset()
        var v: View? = this
        while (v != null) { viewToWindow.postConcat(v.matrix); v = v.parent as? View }
        viewToWindow.getValues(viewToWindowValues)
        val turned = !viewToWindowValues.contentEquals(sentViewToWindow)
        if (!force && !turned && wx == position[0] && wy == position[1] && positionNow[0] == position[2] && positionNow[1] == position[3] && w == position[4] && h == position[5]) return
        viewToWindowValues.copyInto(sentViewToWindow)
        windows.reposition()
        position[0] = wx; position[1] = wy; position[2] = positionNow[0]; position[3] = positionNow[1]; position[4] = w; position[5] = h
        mine { Bridge.positionChanged(wx, wy, positionNow[0], positionNow[1], w, h, sentViewToWindow[Matrix.MSCALE_X], sentViewToWindow[Matrix.MSKEW_Y], sentViewToWindow[Matrix.MSKEW_X], sentViewToWindow[Matrix.MSCALE_Y]) }
    }
    private val viewToWindow = Matrix(); private val viewToWindowValues = FloatArray(9); private val sentViewToWindow = FloatArray(9)
    private val layoutWatch = android.view.ViewTreeObserver.OnGlobalLayoutListener { updatePosition() }
    private val scrollWatch = android.view.ViewTreeObserver.OnScrollChangedListener { updatePosition() }

    /** The content's layer, then one for each open popup or dialog. */
    private var roots = IntArray(0)
    private var anyRecorded = false
    var restored = 0
    /** Records again whatever is back in the tree without its drawing (Compose does this in drawLayer). */
    private fun restore(l: Layer) {
        if (!l.node.hasDisplayList) { record(l); restored++ }
        for (i in l.children.indices) restore(l.children[i])
    }
    // Blurs (Haze). A layer drawn a second time doesn't tell Android when something inside it changes, so that is tracked here.
    private val hazes = SparseArray<Haze>(); private val hazeOwners = SparseArray<Layer>(); private val viewLayers = SparseArray<Layer>()
    private var stamp = 0
    private fun changed(l: Layer?) { var p = l; while (p != null && p.changed != stamp) { p.changed = stamp; p = p.parent } }
    private fun recordHazes() {
        if (hazes.size() == 0 || Build.VERSION.SDK_INT < 31) return
        for (i in 0 until hazes.size()) { val z = hazes.valueAt(i); if (z.dirty) findLoops(z, hazeOwners[z.id]) }
        // One blur can lie in what another one blurs: go on until nothing more follows.
        var left = List(hazes.size()) { hazes.valueAt(it) }
        while (true) {
            val now = left.filter { z -> z.dirty || !z.node.hasDisplayList() || (0 until z.sources).any { layers[z.source(it)]?.changed == stamp } }
            if (now.isEmpty()) return
            for (z in now) { recordHaze(z); changed(hazeOwners[z.id]) }
            left = left - now.toSet()
        }
    }
    private fun findLoops(z: Haze, owner: Layer?) {
        z.left.clear()
        for (i in 0 until z.sources) {
            val seen = HashSet<Layer>()
            fun holds(l: Layer): Boolean = l === owner || seen.add(l) && (l.children.any(::holds) || l.hazes?.any { h -> h !== z && (0 until h.sources).any { k -> h.source(k) !in h.left && layers[h.source(k)]?.let(::holds) == true } } == true)
            if (!z.own && layers[z.source(i)]?.let(::holds) == true) z.left += z.source(i)
        }
    }
    @android.annotation.TargetApi(31)
    private fun recordHaze(z: Haze) {
        z.dirty = false
        z.node.setPosition(0, 0, z.width, z.height); z.setEffect(context)
        val cv = z.node.beginRecording()
        cv.scale(z.width / (z.r - z.l), z.height / (z.b - z.t)); cv.translate(-z.l, -z.t)
        if (android.graphics.Color.alpha(z.background) > 0) cv.drawColor(z.background)
        for (i in 0 until z.sources) {
            val s = layers[z.source(i)]?.node ?: continue
            if (z.source(i) in z.left) continue
            val inset = layers[z.source(i)]!!
            cv.save(); cv.translate(z.sourceX(i) - s.left - inset.ol, z.sourceY(i) - s.top - inset.ot); s.drawInto(cv); cv.restore()
        }
        z.node.endRecording()
    }
    private var c = IntArray(0)
    private fun g(i: Int) = Float.fromBits(c[i])
    private fun collect(l: Layer) {
        l.texts.clear(); l.images.clear(); l.children.clear(); c = l.commands
        val before = l.hazes; l.hazes = null
        var i = 0
        while (i < c.size) when (c[i]) {
            10 -> i += 9
            11 -> { val k = layer(c[i + 1]); k.parent = l; l.children += k; i += 2 }
            12 -> { viewLayers.put(c[i + 1], l); i += 4 }
            26 -> if (Build.VERSION.SDK_INT < 29) i += 2 + c[i + 1] else {
                val z = hazes[c[i + 2]] ?: Haze(c[i + 2]).also { hazes.put(it.id, it) }
                val words = c.copyOfRange(i + 2, i + 2 + c[i + 1])
                if (!words.contentEquals(z.words)) { z.words = words; z.dirty = true }
                if (z.own) for (k in 0 until z.sources) { val s = layer(z.source(k)); s.parent = l; l.children += s }
                hazeOwners.put(z.id, l); (l.hazes ?: ArrayList<Haze>().also { l.hazes = it }) += z
                i += 2 + c[i + 1]
            }
            13 -> { l.texts.put(c[i + 1], Bridge.layouts[c[i + 1]] ?: error("no text ${c[i + 1]}")); i += 5 }
            14 -> i += 12
            15 -> i += 1
            17 -> i += 8 + c[i + 7]
            18 -> i += 3 + c[i + 2]
            19 -> i += 3
            32 -> i += 3
            31 -> i += 6 + 5 * c[i + 2] + c[i + 3]
            20 -> { if (c[i + 1] == 3) l.images.put(c[i + 4], AndroidImageBitmaps[c[i + 4]] ?: error("no image ${c[i + 4]}")); i += 8 + (if (c[i + 1] and 16 != 0) 6 else 2) * c[i + 3] }
            21 -> i += 8
            22 -> i += 11
            23 -> i += 11 + c[i + 10]
            24 -> { l.images.put(c[i + 1], AndroidImageBitmaps[c[i + 1]] ?: error("no image ${c[i + 1]}")); i += 14 + c[i + 13] }
            25, 47 -> i += 2
            27 -> i += 2 + c[i + 1]
            28 -> i += 2
            29 -> i += 2 + c[i + 1]
            30 -> i += 3
            40 -> i += 7
            41 -> i += 5
            42 -> i += 2 + c[i + 1]
            43 -> i += 23
            44 -> i += 2
            45 -> i += 116
            else -> error("command ${c[i]}")
        }
        before?.let { drop(l, it) }
    }

    private fun drop(l: Layer, was: List<Haze>) { for (z in was) if (hazeOwners[z.id] === l && l.hazes?.contains(z) != true) { z.node.discardDisplayList(); hazes.remove(z.id); hazeOwners.remove(z.id) } }

    private fun replay(count: Int) {
        var i = 0
        while (i < count) when (val op = w.get(i)) {
            1 -> {
                val l = layer(w.get(i + 1)); val n = l.node; changed(l)
                val x = f(i + 2).toInt(); val y = f(i + 3).toInt(); val ww = f(i + 4).toInt(); val hh = f(i + 5).toInt()
                val ol = l.ol; val ot = l.ot
                n.setPosition(x - ol, y - ot, x + ww + l.or, y + hh + l.ob)
                n.setTransform(f(i + 6), f(i + 7), f(i + 8), f(i + 9), f(i + 10), f(i + 11) + ol, f(i + 12) + ot, f(i + 13), f(i + 15))
                val clip = f(i + 14)
                // The clip is the layer's, not the outsets': a rectangle moved in by them when there are any.
                val outsets = l.ol or l.ot or l.or or l.ob != 0
                n.setClipToBounds(clip == 0f && !outsets)
                if (clip == 0f && outsets) { side.set(ol, ot, ol + ww, ot + hh); n.setClipRect(side); l.partClip = true }
                if (clip == -4f) {     // clipped to part of the layer: a carousel item's mask
                    side.set(f(i + 16).toInt() + ol, f(i + 17).toInt() + ot, f(i + 18).toInt() + ol, f(i + 19).toInt() + ot); n.setClipRect(side)
                    l.partClip = true
                } else if (l.partClip && !(clip == 0f && outsets)) { n.setClipRect(null); l.partClip = false }
                if (clip == -2f || clip == -3f) {     // a scroll container: room for shadows across the scroll axis
                    val o = Math.round(30 * resources.displayMetrics.density); val ox = if (clip == -2f) o else 0; val oy = o - ox
                    side.set(ol - ox, ot - oy, ol + ww + ox, ot + hh + oy); n.setClipRect(side); l.partClip = true
                }
                val r = f(i + 16); val even = r >= 0 && r == f(i + 17) && r == f(i + 18) && r == f(i + 19)
                var own: Path? = null
                if (clip > 0 || n.elevation > 0) {        // a shadow falls from the outline, clipped or not
                    if (even) l.outline.setRoundRect(ol, ot, ol + ww, ot + hh, r) else {
                        own = if (r.isNaN()) free!! else corners(ww.toFloat(), hh.toFloat(), i + 16)
                        if (ol != 0 || ot != 0) own = Path().also { own!!.offset(ol.toFloat(), ot.toFloat(), it) }
                        if (Build.VERSION.SDK_INT >= 30) l.outline.setPath(own) else if (Build.VERSION.SDK_INT > 28 || own.isConvex) l.outline.setConvexPath(own) else l.outline.setEmpty()
                    }
                    l.outline.alpha = 1f; n.setOutline(l.outline)
                    n.setShadowColors(w.get(i + 20), w.get(i + 21))
                } else n.setOutline(null)
                n.setClipToOutline(clip > 0 && even)
                // Android can't clip to such an outline, so the drawing is clipped, as Compose does.
                val cut = if (clip > 0) own else null
                if ((cut != null || l.cut != null) && l.commands.isNotEmpty() && !l.queued) { l.queued = true; toRecord += l }
                l.cut = cut
                // A shadow is only drawn where the parent asked for it, so gaining or losing one records the parent again.
                if (l.raised != n.elevation > 0) l.parent?.let { if (!it.queued) { it.queued = true; toRecord += it } }
                i += 22
            }
            2 -> { val n = w.get(i + 2); val l = layer(w.get(i + 1)); val from = i + 3; if (l.commands.size != n) l.commands = IntArray(n); for (k in 0 until n) l.commands[k] = w.get(from + k); collect(l); changed(l); if (!l.queued) { l.queued = true; toRecord += l }; anyRecorded = true; i += 3 + n }
            3 -> {
                holders[w.get(i + 1)]?.let { h ->
                    h.placeAt(f(i + 2).toInt(), f(i + 3).toInt(), f(i + 4).toInt(), f(i + 5).toInt())
                }
                i += 6
            }
            9 -> { val n = w.get(i + 2); val from = i + 3; if (Build.VERSION.SDK_INT >= 31) (layer(w.get(i + 1)).node as RenderNodeApi29).node.setRenderEffect(Haze.layerEffect(IntArray(n) { w.get(from + it) })); i += 3 + n }
            4 -> { layers[w.get(i + 1)]?.let { l -> l.hazes?.let { h -> l.hazes = null; l.owner.drop(l, h) }; l.node.discardDisplayList() }; layers.remove(w.get(i + 1)); i += 2 }
            5 -> { Bridge.layouts.remove(w.get(i + 1)); Bridge.tops.delete(w.get(i + 1)); Bridge.cuts.delete(w.get(i + 1)); i += 2 }
            7 -> { Bridge.pictures.remove(w.get(i + 1)); i += 2 }
            10 -> { dev.swiftmultiplatform.foundation.OverscrollEffects.remove(w.get(i + 1)); i += 2 }
            12 -> { dev.swiftmultiplatform.ui.graphics.RuntimeShaders.free(w.get(i + 1)); i += 2 }
            13 -> { if (Build.VERSION.SDK_INT >= 34) dev.swiftmultiplatform.ui.graphics.MeshGradientRendererV34Impl.free(w.get(i + 1)); i += 2 }
            8 -> { val n = w.get(i + 1); c = IntArray(n + 1) { w.get(i + 1 + it) }; readPath(0); free = Path(path); i += 2 + n }
            6 -> { val from = i + 2; roots = IntArray(w.get(i + 1)) { w.get(from + it) }; i = from + roots.size }
            60 -> { val from = i + 2; val n = w.get(i + 1) * dev.swiftmultiplatform.ui.window.WindowEntry.SIZE; windows.update(IntArray(n) { w.get(from + it) }, drawing); i = from + n }
            11 -> {      // GraphicsLayerV29: rotationX, rotationY, cameraDistance, compositingStrategy, blendMode, outsets, colorFilter
                val l = layer(w.get(i + 1)); val n = l.node; changed(l)
                n.setRotation3D(f(i + 2), f(i + 3), f(i + 4))
                val strategy = w.get(i + 5); val mode = w.get(i + 6)
                val ol = f(i + 7).toInt(); val ot = f(i + 8).toInt(); val or = f(i + 9).toInt(); val ob = f(i + 10).toInt()
                if (ol != l.ol || ot != l.ot || or != l.or || ob != l.ob) {
                    l.ol = ol; l.ot = ot; l.or = or; l.ob = ob
                    if (l.commands.isNotEmpty() && !l.queued) { l.queued = true; toRecord += l }
                }
                val kind = w.get(i + 11); val count = w.get(i + 12)
                // obtainLayerPaint, requiresCompositingLayer, applyCompositingStrategy.
                if (mode >= 0 || kind != 0 || l.paint != null) {
                    val p = l.paint ?: Paint().also { l.paint = it }
                    BlendModes.set(p, mode)
                    p.colorFilter = when (kind) {
                        1 -> BlendModes.tint(w.get(i + 13), w.get(i + 14))
                        2 -> ColorMatrixColorFilter(FloatArray(20) { f(i + 13 + it) })
                        else -> null
                    }
                }
                val offscreen = mode >= 0 || kind != 0 || strategy == 1
                n.setCompositing(offscreen, l.paint, offscreen || strategy != 2)
                i += 13 + count
            }
            else -> error("op $op at $i of $count")
        }
        // After every property is in place: whether a child has a shadow decides how its parent draws it.
        for (k in toRecord.indices) { val l = toRecord[k]; if (l.queued) { l.queued = false; record(l) } }
        toRecord.clear()
    }
    private val toRecord = ArrayList<Layer>()
    private val side = Rect()
    private val eight = FloatArray(8)
    /** The free-form outline of the layer that comes next in the list. */
    private var free: Path? = null
    /** A rectangle with four radii from the list; a negative one cuts the corner off. */
    private fun corners(ww: Float, hh: Float, at: Int): Path {
        val a = f(at); val b = f(at + 1); val d = f(at + 2); val e = f(at + 3); val p = Path()
        if (minOf(a, b, d, e) >= 0) { p.addRoundRect(0f, 0f, ww, hh, floatArrayOf(a, a, b, b, d, d, e, e), Path.Direction.CCW); return p }
        p.moveTo(0f, -a); p.lineTo(-a, 0f); p.lineTo(ww + b, 0f); p.lineTo(ww, -b); p.lineTo(ww, hh + d); p.lineTo(ww + d, hh); p.lineTo(-e, hh); p.lineTo(0f, hh + e); p.close()
        return p
    }

    private fun readPath(at: Int): Int {
        path.rewind()
        val end = at + 1 + c[at]; var i = at + 1
        while (i < end) when (c[i]) {
            0 -> { path.moveTo(g(i + 1), g(i + 2)); i += 3 }
            1 -> { path.lineTo(g(i + 1), g(i + 2)); i += 3 }
            2 -> { path.quadTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4)); i += 5 }
            3 -> { path.cubicTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4), g(i + 5), g(i + 6)); i += 7 }
            5 -> {
                for (k in 0 until 4) { eight[2 * k] = g(i + 5 + k); eight[2 * k + 1] = eight[2 * k] }
                path.addRoundRect(g(i + 1), g(i + 2), g(i + 3), g(i + 4), eight, Path.Direction.CCW); i += 9
            }
            else -> { path.close(); i += 1 }
        }
        return end
    }

    private var effectAt = 0
    /** AndroidPathEffect.android.kt */
    private fun readPathEffect(): android.graphics.PathEffect {
        val i = effectAt
        return when (c[i]) {
            1 -> { val n = c[i + 1]; effectAt = i + 3 + n; android.graphics.DashPathEffect(FloatArray(n) { g(i + 3 + it) }, g(i + 2)) }
            2 -> { effectAt = i + 2; android.graphics.CornerPathEffect(g(i + 1)) }
            3 -> { effectAt = i + 1; val outer = readPathEffect(); android.graphics.ComposePathEffect(outer, readPathEffect()) }
            else -> {
                effectAt = readPath(i + 4)
                android.graphics.PathDashPathEffect(Path(path), g(i + 1), g(i + 2), when (c[i + 3]) {
                    0 -> android.graphics.PathDashPathEffect.Style.TRANSLATE; 1 -> android.graphics.PathDashPathEffect.Style.ROTATE; else -> android.graphics.PathDashPathEffect.Style.MORPH })
            }
        }
    }

    private fun gradient(i: Int): Shader = Haze.gradient(c, i)
    private var shaderMatrix: Matrix? = null
    /** The colour of the next shape where sRGB doesn't hold it (command 41): an extended sRGB long; 0 for none. */
    private var wideColor = 0L
    private fun useWideColor() {
        if (wideColor != 0L) { if (Build.VERSION.SDK_INT >= 29) paint.setColor(wideColor); wideColor = 0L }
    }
    private fun imageShader(l: Layer, i: Int): Shader {
        fun tile(t: Int) = when (t) { 1 -> Shader.TileMode.REPEAT; 2 -> Shader.TileMode.MIRROR; 3 -> if (Build.VERSION.SDK_INT >= 31) Shader.TileMode.DECAL else Shader.TileMode.CLAMP; else -> Shader.TileMode.CLAMP }
        // collect doesn't look into a picture, whose image is then asked for here.
        val s = android.graphics.BitmapShader(l.images[c[i + 4]] ?: AndroidImageBitmaps[c[i + 4]] ?: error("no image ${c[i + 4]}"), tile(c[i + 2] and 255), tile(c[i + 2] shr 8))
        s.setLocalMatrix(Matrix().apply { setScale(g(i + 7), g(i + 7)); postTranslate(g(i + 5), g(i + 6)) })
        return s
    }

    /** LayerSnapshot.android.kt, LayerSnapshotV28: a picture of a layer that the graphics processor draws. */
    internal fun picture(id: Int, w: Int, h: Int): Bitmap? {
        val l = layers[id] ?: return null
        return Bitmap.createBitmap(object : android.graphics.Picture() {
            override fun beginRecording(width: Int, height: Int) = Canvas()
            override fun endRecording() {}
            override fun getWidth() = w
            override fun getHeight() = h
            override fun requiresHardwareAcceleration() = true
            override fun draw(canvas: Canvas) { val z = l.node.elevation > 0; if (z) CanvasUtils.enableZ(canvas, true); l.node.drawInto(canvas); if (z) CanvasUtils.enableZ(canvas, false) }
        })
    }

    /** Draws a list of drawing commands (no layers or views in it) into [b]. */
    internal fun drawInto(b: Bitmap, commands: IntArray) {
        val outer = c; val l = Layer(-1, this); l.commands = commands; collect(l)
        run(Canvas(b), l)
        l.node.discardDisplayList()       // where a layer is a view, it would stay
        blend = -1; BlendModes.set(paint, -1); paint.isAntiAlias = true; imagePaint.isAntiAlias = true; c = outer
    }
    /** Layers whose edge effect moves: drawn again in the next frame, without Swift. */
    private var animating = ArrayList<Layer>()
    private fun animate(l: Layer) { if (!l.animates) { l.animates = true; animating += l; postInvalidateOnAnimation() } }
    private fun drawEdges() {
        if (animating.isEmpty()) return
        val now = animating; animating = ArrayList()
        for (l in now) { l.animates = false; if (layers[l.id] === l && l.node.hasDisplayList) { changed(l); record(l) } }
        windows.invalidate()      // one of them may be in a popup
    }
    private fun record(l0: Layer) {
        // A view is recorded when it is drawn for the first time: before this one's, not in the middle of it.
        if (Build.VERSION.SDK_INT < 29) for (k in l0.children.indices) { val l = l0.children[k]; if (l.node.isStale) { l.queued = false; record(l) } }
        l0.by = this; l0.node.record(l0)
    }
    /** What [l0] draws, on the canvas of its node. */
    private fun play(cv: Canvas, l0: Layer) {
        val outer = c; c = l0.commands
        if (l0.ol != 0 || l0.ot != 0) cv.translate(l0.ol.toFloat(), l0.ot.toFloat())
        l0.cut?.let { cv.clipPath(it) }
        val edges = if (c.size > 1 && c[0] == 28) dev.swiftmultiplatform.foundation.OverscrollEffects[c[1]] else null
        if (edges == null) run(cv, l0) else {
            edges.onInvalidate = l0.redraw
            if (edges.draw(cv, l0.node.width, l0.node.height) { run(it, l0) }) animate(l0)
        }
        c = outer
    }
    /** Vector images as Compose has them: drawn once into a bitmap of their size, one of only transparency when they have one colour, then tinted. */
    private fun picture(cv: Canvas, l0: Layer, i: Int) {
        val outer = c
        val b = Bridge.pictures[outer[i + 1]] ?: Bitmap.createBitmap(outer[i + 2], outer[i + 3], if (outer[i + 4] != 0) Bitmap.Config.ALPHA_8 else Bitmap.Config.ARGB_8888).also {
            it.density = Bitmap.DENSITY_NONE
            c = outer.copyOfRange(i + 11, i + 11 + outer[i + 10]); run(Canvas(it), l0); c = outer
            it.prepareToDraw(); Bridge.pictures.put(outer[i + 1], it)
        }
        val x = g(i + 5); val y = g(i + 6)
        picturePaint.alpha = kotlin.math.round(g(i + 7) * 255).toInt()
        picturePaint.colorFilter = if (outer[i + 8] != 0) BlendModes.tint(outer[i + 9], BlendModes.SRC_IN) else null
        BlendModes.set(picturePaint, blend)
        cv.drawBitmap(b, x, y, picturePaint)
    }
    /** AndroidCanvas.drawImageRect, with the paint as CanvasDrawScope sets it up. */
    private fun image(cv: Canvas, b: Bitmap, i: Int) {
        src.set(c[i + 2], c[i + 3], c[i + 4], c[i + 5]); dst.set(g(i + 6), g(i + 7), g(i + 8), g(i + 9))
        imagePaint.alpha = kotlin.math.round(g(i + 10) * 255).toInt(); imagePaint.isFilterBitmap = c[i + 11] == 0; BlendModes.set(imagePaint, blend)
        imagePaint.colorFilter = when (c[i + 12]) {
            1 -> BlendModes.tint(c[i + 14], c[i + 15])
            2 -> ColorMatrixColorFilter(FloatArray(20) { g(i + 14 + it) })
            else -> null
        }
        cv.drawBitmap(b, src, dst, imagePaint)
    }
    private val src = Rect(); private val dst = RectF()
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** The blend mode of the next drawings; -1 for the usual one. */
    private var blend = -1
    private var textStyled = false; private var textStroke = -1f; private var textCap = 0
    private var shrink = 0f
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** Set by the app's enableZ, for the layer being played. */
    private var appZ = false
    private fun run(cv: Canvas, l0: Layer) {
        var i = 0
        appZ = false
        while (i < c.size) when (val op = c[i]) {
            10 -> {
                val r = g(i + 5); val stroke = g(i + 6)
                paint.color = c[i + 8]; useWideColor()
                var l = g(i + 1); var t = g(i + 2); var rr = g(i + 3); var b = g(i + 4)
                if (stroke > 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke; l += stroke / 2; t += stroke / 2; rr -= stroke / 2; b -= stroke / 2 } else paint.style = Paint.Style.FILL
                val rad = if (stroke > 0) maxOf(r - stroke / 2, 0f) else r
                if (r > 0) cv.drawRoundRect(l, t, rr, b, rad, rad, paint) else cv.drawRect(l, t, rr, b, paint)
                paint.shader = null
                i += 9
            }
            11 -> {
                val k = layer(c[i + 1]); k.raised = k.node.elevation > 0
                // Where the app has enabled Z itself (command 44), it stays on for the layers that follow.
                if (k.raised && !appZ) { CanvasUtils.enableZ(cv, true); k.node.drawInto(cv); CanvasUtils.enableZ(cv, false) } else k.node.drawInto(cv)
                i += 2
            }
            12 -> {
                cv.save(); cv.translate(g(i + 2), g(i + 3)); holders[c[i + 1]]?.let { it.recordIfNeeded(); it.node.drawInto(cv) }; cv.restore(); i += 4
            }
            26 -> {
                hazes[c[i + 2]]?.let { z ->
                    cv.save(); cv.translate(z.x, z.y)
                    if (z.bounded) cv.clipRect(0f, 0f, z.w, z.h)
                    cv.translate(z.l, z.t); cv.scale((z.r - z.l) / z.width, (z.b - z.t) / z.height); cv.drawRenderNode(z.node); cv.restore()
                }
                i += 2 + c[i + 1]
            }
            27 -> { if (Build.VERSION.SDK_INT >= 33) HazeGlass.drawRim(cv, c, i + 2); i += 2 + c[i + 1] }
            13 -> {
                val l = l0.texts[c[i + 1]]
                val p = l.paint
                p.color = c[i + 4]; BlendModes.set(p, blend)
                // The text's brush and draw style, where command 30 came before it (AndroidTextPaint.setBrush and setDrawStyle).
                p.shader = if (textStyled) paint.shader else null
                p.style = if (textStyled && textStroke >= 0) Paint.Style.STROKE else Paint.Style.FILL
                if (textStyled) {
                    if (textStroke >= 0) {
                        p.strokeWidth = textStroke
                        p.strokeCap = when (textCap) { 1 -> Paint.Cap.ROUND; 2 -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
                        p.strokeJoin = paint.strokeJoin; p.strokeMiter = paint.strokeMiter; p.pathEffect = paint.pathEffect
                    } else p.pathEffect = null
                    paint.shader = null; textStyled = false
                } else if (p.pathEffect != null) p.pathEffect = null       // one layout may be drawn with and without
                cv.save(); cv.translate(g(i + 2), g(i + 3) + Bridge.tops[c[i + 1]]); Bridge.cuts[c[i + 1]].let { if (it > 0) cv.clipRect(0, -Bridge.tops[c[i + 1]], l.width, it) }; l.draw(cv); cv.restore(); i += 5
            }
            14 -> {
                cv.save()
                m9[0] = g(i + 1); m9[3] = g(i + 2); m9[1] = g(i + 3); m9[4] = g(i + 4); m9[2] = g(i + 5); m9[5] = g(i + 6); m9[8] = 1f
                if (c[i + 7] != 0) cv.clipRect(g(i + 8), g(i + 9), g(i + 10), g(i + 11))
                matrix.setValues(m9); cv.concat(matrix); i += 12
            }
            15 -> { cv.restore(); i += 1 }
            // Canvas.concat with perspective: clip, an affine, android.graphics.Matrix's nine, and back to the canvas's corner.
            43 -> {
                cv.save()
                if (c[i + 1] != 0) cv.clipRect(g(i + 2), g(i + 3), g(i + 4), g(i + 5))
                m9[0] = g(i + 6); m9[3] = g(i + 7); m9[1] = g(i + 8); m9[4] = g(i + 9); m9[2] = g(i + 10); m9[5] = g(i + 11); m9[6] = 0f; m9[7] = 0f; m9[8] = 1f
                matrix.setValues(m9); cv.concat(matrix)
                for (k in 0 until 9) m9[k] = g(i + 12 + k)
                matrix.setValues(m9); cv.concat(matrix)
                m9[6] = 0f; m9[7] = 0f
                cv.translate(g(i + 21), g(i + 22)); i += 23
            }
            45 -> {      // one patch of a mesh gradient (Android 14, as Swift chooses)
                if (Build.VERSION.SDK_INT >= 34) dev.swiftmultiplatform.ui.graphics.MeshGradientRendererV34Impl.of(c[i + 1]).draw(cv, c, i, dev.swiftmultiplatform.ui.graphics.BlendModesApi29.of(blend))
                i += 116
            }
            44 -> { appZ = c[i + 1] != 0; CanvasUtils.enableZ(cv, appZ); i += 2 }
            17 -> {
                paint.color = c[i + 1]; useWideColor(); val s = g(i + 2)
                paint.style = if (s >= 0) Paint.Style.STROKE else Paint.Style.FILL; if (s >= 0) paint.strokeWidth = s
                paint.strokeCap = when (c[i + 4]) { 1 -> Paint.Cap.ROUND; 2 -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
                val even = c[i + 3] != 0; val x = g(i + 5); val y = g(i + 6); i = readPath(i + 7)
                path.fillType = if (even) Path.FillType.EVEN_ODD else Path.FillType.WINDING
                if (shrink > 0) {       // InnerShadowPainter's path with its spread taken off
                    val outline = shrunkOutline.apply { rewind() }
                    shrinkPaint.apply { strokeWidth = shrink * 2 }.getFillPath(path, outline)
                    path.op(outline, Path.Op.DIFFERENCE)
                }
                cv.translate(x, y); cv.drawPath(path, paint); cv.translate(-x, -y); paint.shader = null
            }
            18 -> { val diff = c[i + 1] != 0; i = readPath(i + 2); cv.save(); if (diff) cv.clipOutPath(path) else cv.clipPath(path) }
            20 -> {
                val shader = if (c[i + 1] == 3) imageShader(l0, i) else gradient(i)
                shaderMatrix?.let { m -> val own = Matrix(); shader.getLocalMatrix(own); own.postConcat(m); shader.setLocalMatrix(own); shaderMatrix = null }
                paint.shader = shader; i += 8 + (if (c[i + 1] and 16 != 0) 6 else 2) * c[i + 3]
            }
            41 -> {
                if (Build.VERSION.SDK_INT >= 26) wideColor = android.graphics.Color.pack(g(i + 1), g(i + 2), g(i + 3), g(i + 4).coerceIn(0f, 1f), android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.EXTENDED_SRGB))
                i += 5
            }
            // The next gradient's local matrix (ShaderBrush.transform): a b c d tx ty.
            40 -> { shaderMatrix = Matrix().apply { setValues(floatArrayOf(g(i + 1), g(i + 3), g(i + 5), g(i + 2), g(i + 4), g(i + 6), 0f, 0f, 1f)) }; i += 7 }
            21 -> { cv.save(); cv.translate(g(i + 6), g(i + 7)); ripples.draw(cv, c[i + 1], c[i + 2], c[i + 3], c[i + 4], c[i + 5]); cv.restore(); i += 8 }
            22 -> {
                paint.color = c[i + 1]; useWideColor(); val s = g(i + 2)
                paint.style = if (s >= 0) Paint.Style.STROKE else Paint.Style.FILL; if (s >= 0) paint.strokeWidth = s
                paint.strokeCap = when (c[i + 3]) { 1 -> Paint.Cap.ROUND; 2 -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
                cv.drawArc(g(i + 5), g(i + 6), g(i + 7), g(i + 8), g(i + 9), g(i + 10), c[i + 4] != 0, paint)
                paint.shader = null; i += 11
            }
            19 -> {
                val alpha = (g(i + 1) * 255).toInt()
                layerPaint.reset()
                if (c[i + 2] < 0) cv.saveLayerAlpha(null, alpha)
                else cv.saveLayer(null, layerPaint.apply { this.alpha = alpha; BlendModes.set(this, c[i + 2]) })          // recorded by value
                i += 3
            }
            31 -> {      // Canvas.drawVertices: mode, corners, indices, textured, paint alpha, x y, u v, colours, indices
                val n = c[i + 2]; val m = c[i + 3]
                var at = i + 6
                val positions = FloatArray(n * 2) { g(at + it) }; at += n * 2
                val textures = FloatArray(n * 2) { g(at + it) }; at += n * 2
                // Before Android Q the colours are read as far as the positions go (AndroidCanvas).
                val colors = IntArray(n * 2).also { a -> for (k in 0 until n) a[k] = c[at + k] }; at += n
                val indices = ShortArray(m) { c[at + it].toShort() }; at += m
                val mode = when (c[i + 1]) { 1 -> Canvas.VertexMode.TRIANGLE_STRIP; 2 -> Canvas.VertexMode.TRIANGLE_FAN; else -> Canvas.VertexMode.TRIANGLES }
                val shader = if (c[i + 4] != 0) paint.shader else null
                val vertexPaint = layerPaint.apply { reset(); this.shader = shader; alpha = (g(i + 5) * 255).toInt(); BlendModes.set(this, blend) }
                cv.drawVertices(mode, n * 2, positions, 0, if (shader != null) textures else null, 0, colors, 0,
                    if (m > 0) indices else null, 0, m, vertexPaint)
                paint.shader = null
                i = at
            }
            32 -> {      // the BlurFilter of a shadow, and how far a path is shrunk before it
                val r = g(i + 1)
                paint.maskFilter = if (r > 0) android.graphics.BlurMaskFilter(r, android.graphics.BlurMaskFilter.Blur.NORMAL) else null
                shrink = g(i + 2)
                i += 3
            }
            23 -> { picture(cv, l0, i); i += 11 + c[i + 10] }
            24 -> { image(cv, l0.images[c[i + 1]] ?: AndroidImageBitmaps[c[i + 1]]!!, i); i += 14 + c[i + 13] }
            28 -> i += 2          // see record
            29 -> {
                if (c[i + 1] == 0) { paint.strokeJoin = Paint.Join.MITER; paint.strokeMiter = 4f; paint.pathEffect = null } else {
                    paint.strokeJoin = when (c[i + 2]) { 1 -> Paint.Join.ROUND; 2 -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
                    paint.strokeMiter = g(i + 3)
                    effectAt = i + 4
                    paint.pathEffect = if (c[i + 1] > 2) readPathEffect() else null
                }
                i += 2 + c[i + 1]
            }
            47 -> { val smooth = c[i + 1] != 0; paint.isAntiAlias = smooth; imagePaint.isAntiAlias = smooth; i += 2 }      // Paint.isAntiAlias
            25 -> { blend = c[i + 1]; BlendModes.set(paint, blend); i += 2 }
            30 -> { textStroke = g(i + 1); textCap = c[i + 2]; textStyled = true; i += 3 }
            // A RuntimeShader for the next shape, or (not applied) for the text spans that name it.
            42 -> {
                val shader = Haze.shader(c, i)
                if (c[i + 3] != 0) paint.shader = shader
                i += 2 + c[i + 1]
            }
            else -> error("command $op at $i")
        }
    }

    private val motionEventAdapter = MotionEventAdapter().apply {
        if (Build.VERSION.SDK_INT >= 34) handwritingSlop = android.view.ViewConfiguration.get(context).scaledHandwritingSlop.toFloat()
    }
    // The focused Swift field, as Android's input method sees it.
    private val imm by lazy { context.getSystemService(InputMethodManager::class.java) }
    // Without the highlight Android would draw over all of it after a key press; what has the focus shows it itself (AndroidComposeView).
    init { isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false }
    internal val textOverlays = AndroidTextFieldOverlays(this)
    internal val magnifiers = dev.swiftmultiplatform.foundation.PlatformMagnifiers(this)
    private val autofillManager = AndroidAutofillManager(this)
    override fun onProvideAutofillVirtualStructure(structure: android.view.ViewStructure, flags: Int) {
        accessibility.populateViewStructure(structure)
    }
    override fun autofill(values: SparseArray<android.view.autofill.AutofillValue>) { mine { autofillManager?.performAutofill(values) } }
    /** As Compose's default ViewCompositionStrategy: the content ends with the window, unless a pooling container keeps the view. */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Content that stays (a pool, a fragment's view) goes on composing with the window's recomposer.
        if (started) mine { Bridge.detached(true) }
        windows.detach(); folds.stop(); textOverlays.hide(); magnifiers.hide(); if (started) mine { Bridge.backCancelled() }; updateBack(false); inputManager.unregisterInputDeviceListener(inputDevices); viewTreeObserver.removeOnTouchModeChangeListener(touchMode)
        context.contentResolver.unregisterContentObserver(showPassword)
        secrets?.run(); secrets = null
        context.unregisterReceiver(dockEvents)
        treeLifecycle.detach(); context.unregisterComponentCallbacks(trimmed)
        viewTreeObserver.removeOnGlobalLayoutListener(layoutWatch); viewTreeObserver.removeOnScrollChangedListener(scrollWatch)
    }
    private fun end() {
        if (!started) return
        contentCapture?.setStarted(false)
        // The view may stay attached: Back, the frame timings and a dialog's bar icons are given back.
        updateBack(false); watchFrames(false)
        if (Build.VERSION.SDK_INT >= 30 && iconsBefore >= 0) { windowInsetsController?.setSystemBarsAppearance(iconsBefore and LIGHT_BARS, LIGHT_BARS); iconsBefore = -1 }
        windows.dismissAll(); area.fill(0)
        mine { savedState = Bridge.save(); started = false; wraps = false; Bridge.stop() }
        treeState.dispose()
        Bridge.stopped(this)
        for (k in layers.size() - 1 downTo 0) if (layers.valueAt(k).owner === this) { layers.valueAt(k).node.discardDisplayList(); layers.removeAt(k) }
        // With the layers gone nothing else would drop these.
        if (Build.VERSION.SDK_INT >= 31) for (k in 0 until hazes.size()) hazes.valueAt(k).node.discardDisplayList()
        hazes.clear(); hazeOwners.clear(); viewLayers.clear(); animating.clear()
        for (k in 0 until holders.size()) holders.valueAt(k).node.discardDisplayList()
        roots = IntArray(0); holders.clear(); natives.removeAllViews(); requestLayout()     // text layouts stay: Swift keeps its texts and says when one is free
    }
    internal fun keyBeforeKeyboard(e: KeyEvent): Boolean =
        started && mine { Bridge.key(e.keyCode, e.metaState or 0x40000000, e.unicodeChar and android.view.KeyCharacterMap.COMBINING_ACCENT_MASK, e.action == KeyEvent.ACTION_DOWN) }
    /** Modifier.onInterceptKeyBeforeSoftKeyboard. The highest free bit of the meta state tells Swift that the keyboard hasn't seen the key. */
    override fun dispatchKeyEventPreIme(e: KeyEvent): Boolean =
        isFocused && keyBeforeKeyboard(e) || super.dispatchKeyEventPreIme(e)
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && !e.isCanceled && goBack()) return true
        return super.dispatchKeyEvent(e)
    }
    override fun onCheckIsTextEditor() = mine { Bridge.hasInput() }
    override fun onCreateInputConnection(info: EditorInfo): InputConnection? = mine {
        if (!Bridge.hasInput()) return@mine null
        info.update(Bridge.imeText(), Bridge.imeState(), Bridge.editorStrings())
        dev.swiftmultiplatform.ui.text.EmojiCompatStatus.updateEditorInfo(info)
        Bridge.requestConnection(info)
        // An app's own editor has no text before its connection is made.
        if (!Bridge.hasField() && Build.VERSION.SDK_INT >= 30) info.setInitialSurroundingText(Bridge.imeText())
        extractedTextMonitor = null; cursorAnchor.stop()
        StatelessInputConnection(this)
    }
    /** TextInputServiceAndroid: while another editor of the window has the focus, the keyboard is its. */
    private fun otherEditorFocused() = !inputView.isFocused && inputView.rootView.findFocus()?.onCheckIsTextEditor() == true
    /** The numbers are Swift's ImeCall. */
    fun ime(what: Int, a: Int, b: Int, c: Int, d: Int): Unit = mine {
        when (what) {
            0 -> { val v = inputView; if (!v.isFocused) v.requestFocus() else if (v === this) claimKeyboard(); imm.restartInput(v) }
            1 -> { wantsKeyboard = false; if (!otherEditorFocused()) { imm.hideSoftInputFromWindow(inputView.windowToken, 0); if (!Bridge.hasInput()) imm.restartInput(inputView) } }
            2 -> { imm.updateSelection(inputView, a, b, c, d); updateExtractedText() }
            26 -> updateExtractedText()
            27 -> if (Build.VERSION.SDK_INT >= 34) imm.prepareStylusHandwritingDelegation(inputView)
            // Posted: the field's input connection has to be there.
            28 -> if (Build.VERSION.SDK_INT >= 34) postOnAnimation { imm.acceptStylusHandwritingDelegation(inputView) }
            3 -> imm.restartInput(inputView)
            4 -> { wantsKeyboard = true; post { imm.showSoftInput(inputView, 0) } }
            5 -> performHapticFeedback(android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            6 -> performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            7 -> performHapticFeedback(feedbackConstantOrFallback(a))
            8 -> { wantsKeyboard = false; if (!otherEditorFocused()) imm.hideSoftInputFromWindow(inputView.windowToken, 0) }
            in 10..16, 61 -> autofillManager.call(what, a, b, c, d)
            62 -> requestRectangleOnScreen(android.graphics.Rect(a, b, c, d), false)
            // Sent after a frame, when the field's input connection is there.
            17 -> if (Build.VERSION.SDK_INT >= 34) postOnAnimation { imm.startStylusHandwriting(inputView) }
            9 -> { darkBarIcons = a != 0; applyBarIcons() }
            18 -> keepScreenOn = a != 0
            20 -> try { playSoundEffect(android.view.SoundEffectConstants.CLICK) } catch (_: android.os.DeadObjectException) {}
            // TimePicker.android.kt's TimeInputErrorHandlerImpl.
            64 -> try { playSoundEffect(android.view.SoundEffectConstants.getContantForFocusDirection(a)) } catch (_: android.os.DeadObjectException) {}
            31 -> context.getSystemService(android.media.AudioManager::class.java).playSoundEffect(android.media.AudioManager.FX_KEYPRESS_INVALID, 0.5f)
            // AndroidTextToolbar.android.swift: the place is in this view; a popup's window has its own coordinates.
            60 -> textToolbar.show(inputView, a, b - inputOrigin.first, c - inputOrigin.second, d)
            // RectListNode.swift: the system's own list, without what others have put there.
            21 -> if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = systemGestureExclusionRects + Rect(a, b, c, d)
            22 -> if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = systemGestureExclusionRects - Rect(a, b, c, d)
            23 -> if (Build.VERSION.SDK_INT >= 33) preferKeepClearRects = preferKeepClearRects + Rect(a, b, c, d)
            24 -> if (Build.VERSION.SDK_INT >= 33) preferKeepClearRects = preferKeepClearRects - Rect(a, b, c, d)
            29 -> requestLayout()
            30 -> if (!hasFocus()) takeFocus()
            // SecureFlagPolicy.swift. A window that the app made secure itself stays so.
            25 -> activity?.window?.let { w ->
                val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
                if (a != 0) { if (w.attributes.flags and flag == 0) { w.addFlags(flag); madeSecure = true } }
                else if (madeSecure) { w.clearFlags(flag); madeSecure = false }
            }
            19 -> if (Build.VERSION.SDK_INT >= 35) setContentSensitivity(if (a != 0) CONTENT_SENSITIVITY_SENSITIVE else CONTENT_SENSITIVITY_NOT_SENSITIVE)
        }
    }
    private val textToolbar = AndroidTextToolbar { item -> mine { Bridge.textToolbarAction(item) } }
    /** The connection whose keyboard watches the extracted text, and its token. */
    internal var extractedTextMonitor: Pair<StatelessInputConnection, Int>? = null
    private fun updateExtractedText() { extractedTextMonitor?.let { imm.updateExtractedText(inputView, it.second, it.first.extractedText()) } }
    internal val cursorAnchor = LegacyCursorAnchorInfoController(this)
    private var madeSecure = false
    /** What Swift cannot read off an event: 0x20000000, from a D-pad (interceptDPadAndMoveFocus's test); 0x10000000, from a soft keyboard; 0x08000000, from a physical keyboard. Bits 24 and 25 hold the repeat count, up to 3. */
    private fun sourceBits(e: KeyEvent): Int {
        val device = e.device
        val dpad = device != null && device.supportsSource(android.view.InputDevice.SOURCE_DPAD) &&
            (!device.isVirtual || e.source == android.view.InputDevice.SOURCE_HDMI) && e.source != android.view.InputDevice.SOURCE_KEYBOARD
        // KeyEvent.isFromHardwareSource: an alphabetic keyboard that is a device of its own.
        val physical = device != null && !device.isVirtual && device.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC && e.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0
        return (if (physical) 0x08000000 else 0) or (if (dpad) 0x20000000 else 0) or (if (e.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0) 0x10000000 else 0)
    }
    private val keysDown = HashSet<Int>()
    private val deadKeys = dev.swiftmultiplatform.foundation.text.DeadKeyCombiner()
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean = mine {
        if (!Bridge.key(code, e.metaState or sourceBits(e) or (minOf(e.repeatCount, 3) shl 24), deadKeys.consume(e), true)) return@mine super.onKeyDown(code, e)
        keysDown += code; true
    }
    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        // A click happens here; what was taken on the way down is taken on the way up too.
        val used = started && mine { Bridge.key(code, e.metaState, 0, false) }
        return keysDown.remove(code) || used || super.onKeyUp(code, e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true
    /** canScroll asks about where the finger last went down (AndroidComposeView.lastDownPointerPosition). */
    private var downX = Float.NaN; private var downY = Float.NaN
    override fun canScrollHorizontally(direction: Int) = !downX.isNaN() && mine { accessibility.canScroll(false, direction, downX, downY) }
    override fun canScrollVertically(direction: Int) = !downX.isNaN() && mine { accessibility.canScroll(true, direction, downX, downY) }
    // A window's finger goes to onTouchEvent directly; the view's own comes this way.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) touchedWindow = null
        return super.dispatchTouchEvent(e)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
        hoverExit?.let { if (e.actionMasked != MotionEvent.ACTION_DOWN || e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) sendHoverExit() else { removeCallbacks(it); hoverExit = null } }
        touching = e
        // AndroidComposeView.dispatchTouchEvent: a parent view may not take over what moves here, and a touch that nothing here
        // listens to is for the views behind.
        val result = if (started) mine { motionEventAdapter.send(e) } else 0
        touching = null
        if (result and 2 != 0) parent?.requestDisallowInterceptTouchEvent(true)
        return result and 1 != 0
    }
}

/** One view model store for each activity, as Compose's ViewModelStoreOwner, kept while Android makes the activity again. */
private object ActivityStores : android.app.Application.ActivityLifecycleCallbacks {
    private const val KEY = "dev.swiftmultiplatform.viewModels"
    private val numbers = java.util.WeakHashMap<android.app.Activity, Int>()
    private var next = java.util.Random().nextInt(1 shl 29) + 1
    private var registered = false
    fun of(a: android.app.Activity): Int {
        if (!registered) { registered = true; a.application.registerActivityLifecycleCallbacks(this) }
        return numbers.getOrPut(a) { next++ }
    }
    override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { val n = b?.getInt(KEY) ?: 0; if (n != 0) numbers[a] = n }
    override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) { numbers[a]?.let { b.putInt(KEY, it) } }
    override fun onActivityDestroyed(a: android.app.Activity) { val n = numbers.remove(a) ?: return; if (!a.isChangingConfigurations) Bridge.clearViewModels(n) }
    override fun onActivityStarted(a: android.app.Activity) {}
    override fun onActivityResumed(a: android.app.Activity) {}
    override fun onActivityPaused(a: android.app.Activity) {}
    override fun onActivityStopped(a: android.app.Activity) {}
}

private val LIGHT_BARS get() = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
/** Off only to measure what it does. */
var holdFirstFrame = true

/** Tells a view how its activity is doing, without keeping the view: one that is thrown away while its activity lives is freed. */
private class ActivityWatch(view: ComposeView) : android.app.Application.ActivityLifecycleCallbacks {
    private val ref = java.lang.ref.WeakReference(view)
    private fun tell(a: android.app.Activity, state: Int) {
        val v = ref.get()
        if (v == null) a.application.unregisterActivityLifecycleCallbacks(this) else v.activityState(a, state)
    }
    override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
    override fun onActivityStarted(a: android.app.Activity) = tell(a, 2)
    override fun onActivityResumed(a: android.app.Activity) = tell(a, 3)
    override fun onActivityPaused(a: android.app.Activity) = tell(a, 2)
    override fun onActivityStopped(a: android.app.Activity) = tell(a, 1)
    override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
    override fun onActivityDestroyed(a: android.app.Activity) {
        if (ref.get()?.livesIn(a) != false) a.application.unregisterActivityLifecycleCallbacks(this)
    }
}
