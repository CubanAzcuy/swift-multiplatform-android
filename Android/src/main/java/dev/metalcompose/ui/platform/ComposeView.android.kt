package dev.metalcompose

// Android's side of the library: a View that replays what Swift drew, and the calls between Swift and Android.

import dev.metalcompose.foundation.text.selection.AndroidTextFieldOverlays

import android.content.Context
import android.os.Build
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
import dev.metalcompose.foundation.text.input.internal.*
import dev.metalcompose.ui.text.android.selection.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

object Bridge {
    /** The app's Swift code and the library, in one file. The build script puts it there. */
    init { System.loadLibrary("ComposeApp") }
    /** Loads it now, for an app that has its own calls into Swift. */
    fun load() {}
    var host: ComposeView? = null
    val text: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
    private val words = text.asIntBuffer()
    val layouts = SparseArray<Layout>()
    private var nextText = 1

    @JvmStatic external fun start(text: ByteBuffer, w: Int, h: Int, density: Float)
    @JvmStatic external fun rootLayer(): Int
    @JvmStatic private external fun sendOutputToLog()
    private var logging = false
    /** While developing, what Swift prints is in the log. */
    fun logIfDebuggable(c: Context) {
        if (logging || c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        logging = true; sendOutputToLog()
    }
    @JvmStatic external fun frame(buffer: ByteBuffer, nanos: Long): Int
    @JvmStatic external fun copy(buffer: ByteBuffer): Int
    @JvmStatic external fun touch(action: Int, x: Float, y: Float, uptime: Long)
    @JvmStatic external fun stat(i: Int): Int
    @JvmStatic external fun semantics(buffer: ByteBuffer): Int
    @JvmStatic external fun semanticsAction(id: Int, action: Int, x: Float, y: Float, text: String?): Boolean
    @JvmStatic external fun clearFocus()
    @JvmStatic external fun imeEdit(op: Int, a: Int, b: Int, text: String?): Boolean
    @JvmStatic private external fun imeField(what: Int): String?
    @JvmStatic external fun key(code: Int, meta: Int, unicode: Int): Boolean
    /** The focused field's text as shown, and its selection and options (null when no field is focused). */
    fun imeText() = imeField(0) ?: ""
    fun imeState(): ImeState { imeField(1); return ImeState(words) }
    fun hasField() = fieldId() != 0
    /** Which field has the focus; 0 for none. */
    @JvmStatic external fun fieldId(): Int
    @JvmStatic fun ime(what: Int, a: Int, b: Int, c: Int, d: Int) { host?.ime(what, a, b, c, d) }
    @JvmStatic fun clipboard(set: String?): String? {
        val m = host?.context?.getSystemService(android.content.ClipboardManager::class.java) ?: return null
        if (set != null) { m.setPrimaryClip(android.content.ClipData.newPlainText("plain text", set)); return null }
        return m.primaryClip?.getItemAt(0)?.coerceToText(host!!.context)?.toString()
    }
    @JvmStatic external fun suggested(start: Int, end: Int)
    private val classifying by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    /** As Compose's PlatformSelectionBehaviorsImpl: TextClassifier may not run on the main thread. */
    @JvmStatic fun suggestSelection(text: String, start: Int, end: Int) {
        val h = host ?: return
        classifying.execute {
            val r = runCatching {
                val m = h.context.getSystemService(android.view.textclassifier.TextClassificationManager::class.java)
                val s = m.createTextClassificationSession(android.view.textclassifier.TextClassificationContext.Builder(h.context.packageName, android.view.textclassifier.TextClassifier.WIDGET_TYPE_EDITTEXT).build())
                s.suggestSelection(android.view.textclassifier.TextSelection.Request.Builder(text, start, end).setDefaultLocales(android.os.LocaleList.getDefault()).build()).also { s.destroy() }
            }.getOrNull() ?: return@execute
            h.post { suggested(r.selectionStartIndex, r.selectionEndIndex) }
        }
    }
    private var wordsOf: Pair<Int, WordIterator>? = null
    /** Questions about a paragraph; the numbers are Swift's TextQuery. */
    @JvmStatic fun queryText(id: Int, what: Int, a: Int, x: Float): Float {
        val l = layouts[id] ?: return 0f
        return when (what) {
            0 -> l.getPrimaryHorizontal(a)
            1 -> l.getOffsetForHorizontal(a, x).toFloat()
            4 -> l.width.toFloat()
            5 -> {      // TextLayoutResult.getHorizontalPosition: the side of the run that the selected character is in
                val o = if (x != 0f) maxOf(a - 1, 0) else a
                if (l.isRtlCharAt(o) == (l.getParagraphDirection(l.getLineForOffset(a)) < 0)) l.getPrimaryHorizontal(a) else l.getSecondaryHorizontal(a)
            }
            6 -> if (l.isRtlCharAt(a)) 1f else 0f
            else -> {
                val i = wordsOf?.takeIf { it.first == id } ?: (id to WordIterator(l.text, 0, l.text.length, java.util.Locale.getDefault())).also { wordsOf = it }
                (if (what == 2) i.second.getWordStart(a) else i.second.getWordEnd(a)).toFloat()
            }
        }
    }

    @JvmStatic fun requestFrame() { host?.swiftWantsFrame() }
    @JvmStatic external fun handleTouch(which: Int, action: Int, x: Float, y: Float, slop: Float)
    @JvmStatic external fun menu(item: Int)
    @JvmStatic external fun magnifierWidth(px: Int)
    /** Swift wrote what to show around the focused field into the shared buffer. */
    @JvmStatic fun overlays() { host?.textOverlays?.update(words) }

    /** Same span classes as Compose. Swift wrote nine words for each span into [text]. */
    private fun styled(plain: String, count: Int): CharSequence {
        val s = SpannableString(plain)
        for (k in 0 until count) {
            val o = k * 9; val a = words.get(o); val b = minOf(words.get(o + 1), plain.length); val has = words.get(o + 2)
            if (a >= b) continue
            fun set(x: Any) = s.setSpan(x, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (has and 1 != 0) set(ForegroundColorSpan(words.get(o + 3)))
            if (has and 2 != 0) set(BackgroundColorSpan(words.get(o + 4)))
            if (has and 4 != 0) set(AbsoluteSizeSpan(Math.round(Float.fromBits(words.get(o + 5)))))
            if (has and 8 != 0) set(FaceSpan(Typeface.create(if (words.get(o + 8) != 0) Typeface.MONOSPACE else Typeface.DEFAULT, words.get(o + 6), words.get(o + 7) != 0)))
            if (has and 16 != 0) set(UnderlineSpan())
            if (has and 32 != 0) set(StrikethroughSpan())
        }
        return s
    }
    private class FaceSpan(val face: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(p: TextPaint) { p.typeface = face }
        override fun updateMeasureState(p: TextPaint) { p.typeface = face }
    }

    private fun staticLayout(s: CharSequence, p: TextPaint, w: Int, maxLines: Int, ellipsis: Boolean): Layout {
        val b = StaticLayout.Builder.obtain(s, 0, s.length, p, w).setIncludePad(false).setUseLineSpacingFromFallbacks(true).setMaxLines(maxLines)
        if (ellipsis) b.setEllipsize(TextUtils.TruncateAt.END)
        return b.build()
    }
    /** Swift asks for a paragraph; Android shapes and measures it. The result goes back through [text]. */
    @JvmStatic fun measureText(plain: String, size: Float, weight: Int, italic: Boolean, width: Int, maxLines: Int, ellipsis: Boolean, mono: Boolean, spans: Int): Int {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = size
        p.typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.DEFAULT, weight, italic)
        val s = if (spans == 0) plain else styled(plain, spans)
        // As Compose's TextLayout: text that is one simple line gets a BoringLayout, whose line is a whole number of pixels wide.
        val boring = if (android.os.Build.VERSION.SDK_INT >= 33) BoringLayout.isBoring(s, p, TextDirectionHeuristics.FIRSTSTRONG_LTR, true, null) else BoringLayout.isBoring(s, p)
        val w = if (width >= 0) width else boring?.width ?: (ceil(Layout.getDesiredWidth(s, p)).toInt() + 1)
        val l = if (boring != null && boring.width <= w) {
            val cut = if (ellipsis) TextUtils.TruncateAt.END else null
            if (android.os.Build.VERSION.SDK_INT >= 33) BoringLayout(s, p, w, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, boring, false, cut, w, true)
            else BoringLayout(s, p, w, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, boring, false, cut, w)
        } else staticLayout(s, p, w, maxLines, ellipsis)
        val n = l.lineCount
        var max = 0f
        words.put(0, n); words.put(2, if (n > 0 && l.getEllipsisCount(n - 1) > 0) 1 else 0)
        for (i in 0 until n) {
            val o = 3 + i * 7; val lw = l.getLineWidth(i); max = maxOf(max, lw)
            words.put(o, l.getLineLeft(i).toRawBits()); words.put(o + 1, lw.toRawBits()); words.put(o + 2, l.getLineTop(i).toFloat().toRawBits())
            words.put(o + 3, l.getLineBaseline(i).toFloat().toRawBits()); words.put(o + 4, l.getLineBottom(i).toFloat().toRawBits())
            words.put(o + 5, l.getLineStart(i)); words.put(o + 6, l.getLineEnd(i))
        }
        // As wide as Compose makes it: text that had to wrap, or was cut, takes the width it was given.
        if (width >= 0 && n > 0) {
            val wrapped = (0 until n - 1).any { val e = l.getLineEnd(it); e > 0 && s[e - 1] != '\n' }
            if (wrapped) max = w.toFloat() else if (l.getEllipsisCount(n - 1) > 0) max = minOf(w.toFloat(), ceil(Layout.getDesiredWidth(s, p)))
        }
        words.put(1, max.toRawBits())
        layouts.put(nextText, l)
        return nextText++
    }
}

class ViewHolder(context: Context, val view: View, private val host: ComposeView) : ViewGroup(context) {
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(info); host.accessibility.describeHolder(this, info) }
    val node = RenderNode("view")
    var dirty = true
    private var drawing = false
    init { clipChildren = false; addView(view); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    fun recordIfNeeded() {
        if (!dirty && node.hasDisplayList()) return
        dirty = false
        node.setPosition(0, 0, width, height)
        val c = node.beginRecording()
        drawing = true
        try { draw(c) } finally { drawing = false; node.endRecording() }
    }
    override fun onMeasure(w: Int, h: Int) { view.measure(w, h); setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h)) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = view.layout(0, 0, r - l, b - t)
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (drawing) postOnAnimation { dirty = true; host.invalidate() } else { dirty = true; host.invalidate() }
    }
}

class NativeViews(context: Context) : ViewGroup(context) {
    init { clipChildren = false }
    override fun dispatchDraw(canvas: Canvas) {}
    override fun onDescendantInvalidated(child: View, target: View) {}
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
    override fun requestLayout() {}
}

/** Android's side of Compose's AndroidComposeView: hosts, replays the list, forwards touch. No UI logic. */
class ComposeView(context: Context) : ViewGroup(context) {
    private class Layer(id: Int) {
        var parent: Layer? = null; var raised = false; var queued = false
        val node = RenderNode("l$id"); val outline = Outline().apply { alpha = 1f }     // starts at 0, which casts no shadow
        /** Kept because Android discards a RenderNode's drawing once it leaves the tree; a reused row must be recorded again. */
        var commands = IntArray(0); val texts = SparseArray<Layout>(); val children = ArrayList<Layer>()
    }
    private var buffer = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder())
    private var w = buffer.asIntBuffer()
    private val layers = SparseArray<Layer>()
    val holders = SparseArray<ViewHolder>()
    private val natives = NativeViews(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val matrix = Matrix(); private val m9 = FloatArray(9)
    private var wanted = true
    private var started = false
    /**
     * The first frame is late while Android sets up the GPU. Asking for the second before the first is handed over
     * leaves the app one buffer ahead of the screen for as long as something animates ("buffer stuffing").
     */
    private var holding = false
    // For the checks.
    val swiftNs = ArrayList<Long>(); val replayNs = ArrayList<Long>(); val recorded = ArrayList<Int>(); val propsChanged = ArrayList<Int>()
    val stages = ArrayList<IntArray>()

    init { setWillNotDraw(false); clipChildren = false; addView(natives); Bridge.host = this; Bridge.logIfDebuggable(context); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    internal val accessibility = AndroidComposeViewAccessibilityDelegateCompat(this)
    /** Accessibility on without an accessibility service, for tests. */
    var forceAccessibilityForTesting by accessibility::forceServicesForTesting
    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = accessibility
    override fun dispatchHoverEvent(e: MotionEvent) = accessibility.dispatchHoverEvent(e) || super.dispatchHoverEvent(e)
    private var semanticsBuffer: ByteBuffer? = null
    /** Swift's current semantics tree, or null before the first frame. */
    fun readSemantics(): java.nio.IntBuffer? {
        if (!started) return null
        var b = semanticsBuffer ?: ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
        var n = Bridge.semantics(b)
        if (n < 0) { b = ByteBuffer.allocateDirect(-n * 8).order(ByteOrder.nativeOrder()); n = Bridge.copy(b) }
        semanticsBuffer = b
        return b.asIntBuffer().apply { limit(n) }
    }

    fun host(id: Int, v: View) { val h = ViewHolder(context, v, this); holders.put(id, h); natives.addView(h) }
    fun swiftWantsFrame() { if (!wanted) { wanted = true; if (!holding) postInvalidateOnAnimation() } }

    override fun onMeasure(ws: Int, hs: Int) { setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs)); natives.measure(ws, hs) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        natives.layout(0, 0, r - l, b - t)
        if (!started && r > l) { started = true; Bridge.start(Bridge.text, r - l, b - t, resources.displayMetrics.density); holdUntilCommitted(); invalidate() }
    }

    private fun holdUntilCommitted() {
        if (!holdFirstFrame || Build.VERSION.SDK_INT < 29) return
        holding = true
        viewTreeObserver.registerFrameCommitCallback { post { holding = false; if (wanted) postInvalidateOnAnimation() } }
    }

    private fun f(i: Int) = Float.fromBits(w.get(i))
    private fun layer(id: Int) = layers[id] ?: Layer(id).also { layers.put(id, it) }

    override fun dispatchDraw(canvas: Canvas) {
        if (!started) return
        if (wanted) {
            wanted = false
            val t0 = System.nanoTime()
            var n = Bridge.frame(buffer, t0)
            if (n < 0) { buffer = ByteBuffer.allocateDirect(-n * 8).order(ByteOrder.nativeOrder()); w = buffer.asIntBuffer(); n = Bridge.copy(buffer) }
            val t1 = System.nanoTime()
            anyRecorded = false
            if (n > 0) replay(n)
            if (anyRecorded) restore(layer(Bridge.rootLayer()))
            val t2 = System.nanoTime()
            accessibility.onFrame(); textOverlays.onFrame()
            swiftNs += t1 - t0; replayNs += t2 - t1; recorded += if (n > 0) Bridge.stat(2) else 0; propsChanged += if (n > 0) Bridge.stat(3) else 0
            stages += intArrayOf(Bridge.stat(4), Bridge.stat(5), Bridge.stat(6))
            if (wanted && !holding) { postInvalidateOnAnimation() }
        }
        if (returned) { returned = false; restore(layer(Bridge.rootLayer())) }
        for (i in 0 until holders.size()) holders.valueAt(i).recordIfNeeded()
        canvas.drawRenderNode(layer(Bridge.rootLayer()).node)
        drawChild(canvas, natives, drawingTime)
    }

    /** Android throws away every RenderNode's drawing while the window is hidden, and Swift has nothing new to send on return. */
    private var returned = false
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); if (visibility == VISIBLE) { returned = true; invalidate() } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); returned = true; invalidate() }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); if (isVisible) { returned = true; invalidate() } }

    private var anyRecorded = false
    var restored = 0
    /** Records again whatever is back in the tree without its drawing (Compose does this in drawLayer). */
    private fun restore(l: Layer) {
        if (!l.node.hasDisplayList()) { record(l); restored++ }
        for (i in l.children.indices) restore(l.children[i])
    }
    private var c = IntArray(0)
    private fun g(i: Int) = Float.fromBits(c[i])
    private fun collect(l: Layer) {
        l.texts.clear(); l.children.clear(); c = l.commands
        var i = 0
        while (i < c.size) when (c[i]) {
            10 -> i += 9
            11 -> { val k = layer(c[i + 1]); k.parent = l; l.children += k; i += 2 }
            12 -> i += 4
            13 -> { l.texts.put(c[i + 1], Bridge.layouts[c[i + 1]] ?: error("no text ${c[i + 1]}")); i += 5 }
            14 -> i += 12
            15 -> i += 1
            17 -> i += 6 + c[i + 5]
            18 -> i += 3 + c[i + 2]
            19 -> i += 2
            20 -> i += 8 + 2 * c[i + 3]
            else -> error("command ${c[i]}")
        }
    }

    private fun replay(count: Int) {
        var i = 0
        while (i < count) when (val op = w.get(i)) {
            1 -> {
                val l = layer(w.get(i + 1)); val n = l.node
                val x = f(i + 2).toInt(); val y = f(i + 3).toInt(); val ww = f(i + 4).toInt(); val hh = f(i + 5).toInt()
                n.setPosition(x, y, x + ww, y + hh)
                n.translationX = f(i + 6); n.translationY = f(i + 7); n.scaleX = f(i + 8); n.scaleY = f(i + 9); n.rotationZ = f(i + 10)
                n.pivotX = f(i + 11); n.pivotY = f(i + 12); n.alpha = f(i + 13); n.elevation = f(i + 15)
                val clip = f(i + 14)
                n.clipToBounds = clip == 0f
                if (clip <= -2f) {     // a scroll container: room for shadows across the scroll axis
                    val o = Math.round(30 * resources.displayMetrics.density); val ox = if (clip == -2f) o else 0; val oy = o - ox
                    side.set(-ox, -oy, ww + ox, hh + oy); n.setClipRect(side)
                }
                if (clip > 0) { l.outline.setRoundRect(0, 0, ww, hh, clip); n.setOutline(l.outline) }
                n.clipToOutline = clip > 0
                // A shadow is only drawn where the parent asked for it, so gaining or losing one records the parent again.
                if (l.raised != n.elevation > 0) l.parent?.let { if (!it.queued) { it.queued = true; toRecord += it } }
                i += 16
            }
            2 -> { val n = w.get(i + 2); val l = layer(w.get(i + 1)); val from = i + 3; l.commands = IntArray(n) { w.get(from + it) }; collect(l); if (!l.queued) { l.queued = true; toRecord += l }; anyRecorded = true; i += 3 + n }
            3 -> {
                holders[w.get(i + 1)]?.let { h ->
                    val x = f(i + 2).toInt(); val y = f(i + 3).toInt(); val ww = f(i + 4).toInt(); val hh = f(i + 5).toInt()
                    if (h.width != ww || h.height != hh) {
                        h.measure(MeasureSpec.makeMeasureSpec(ww, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY))
                        h.layout(x, y, x + ww, y + hh); h.dirty = true
                    } else { h.offsetLeftAndRight(x - h.left); h.offsetTopAndBottom(y - h.top) }
                }
                i += 6
            }
            4 -> { layers[w.get(i + 1)]?.node?.discardDisplayList(); layers.remove(w.get(i + 1)); i += 2 }
            5 -> { Bridge.layouts.remove(w.get(i + 1)); i += 2 }
            else -> error("op $op at $i of $count")
        }
        // After every property is in place: whether a child has a shadow decides how its parent draws it.
        for (k in toRecord.indices) { toRecord[k].queued = false; record(toRecord[k]) }
        toRecord.clear()
    }
    private val toRecord = ArrayList<Layer>()
    private val side = Rect()

    private fun readPath(at: Int): Int {
        path.rewind()
        val end = at + 1 + c[at]; var i = at + 1
        while (i < end) when (c[i]) {
            0 -> { path.moveTo(g(i + 1), g(i + 2)); i += 3 }
            1 -> { path.lineTo(g(i + 1), g(i + 2)); i += 3 }
            2 -> { path.quadTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4)); i += 5 }
            3 -> { path.cubicTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4), g(i + 5), g(i + 6)); i += 7 }
            else -> { path.close(); i += 1 }
        }
        return end
    }

    private fun gradient(i: Int): Shader {
        val n = c[i + 3]; val colors = IntArray(n) { c[i + 8 + it] }; val stops = FloatArray(n) { g(i + 8 + n + it) }
        val tile = when (c[i + 2]) { 1 -> Shader.TileMode.REPEAT; 2 -> Shader.TileMode.MIRROR; 3 -> if (Build.VERSION.SDK_INT >= 31) Shader.TileMode.DECAL else Shader.TileMode.CLAMP; else -> Shader.TileMode.CLAMP }
        val x = g(i + 4); val y = g(i + 5)
        return when (c[i + 1]) {
            0 -> LinearGradient(x, y, g(i + 6), g(i + 7), colors, stops, tile)
            1 -> RadialGradient(x, y, maxOf(g(i + 6), 0.01f), colors, stops, tile)
            else -> SweepGradient(x, y, colors, stops)
        }
    }

    private fun record(l0: Layer) {
        val cv = l0.node.beginRecording(); c = l0.commands
        var i = 0
        while (i < c.size) when (val op = c[i]) {
            10 -> {
                val r = g(i + 5); val stroke = g(i + 6)
                paint.color = c[i + 8]
                var l = g(i + 1); var t = g(i + 2); var rr = g(i + 3); var b = g(i + 4)
                if (stroke > 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke; l += stroke / 2; t += stroke / 2; rr -= stroke / 2; b -= stroke / 2 } else paint.style = Paint.Style.FILL
                val rad = if (stroke > 0) maxOf(r - stroke / 2, 0f) else r
                if (r > 0) cv.drawRoundRect(l, t, rr, b, rad, rad, paint) else cv.drawRect(l, t, rr, b, paint)
                paint.shader = null
                i += 9
            }
            11 -> {
                val k = layer(c[i + 1]); k.raised = k.node.elevation > 0
                if (k.raised) { cv.enableZ(); cv.drawRenderNode(k.node); cv.disableZ() } else cv.drawRenderNode(k.node)
                i += 2
            }
            12 -> {
                cv.save(); cv.translate(g(i + 2), g(i + 3)); holders[c[i + 1]]?.let { it.recordIfNeeded(); cv.drawRenderNode(it.node) }; cv.restore(); i += 4
            }
            13 -> {
                val l = l0.texts[c[i + 1]]
                l.paint.color = c[i + 4]
                cv.save(); cv.translate(g(i + 2), g(i + 3)); l.draw(cv); cv.restore(); i += 5
            }
            14 -> {
                cv.save()
                m9[0] = g(i + 1); m9[3] = g(i + 2); m9[1] = g(i + 3); m9[4] = g(i + 4); m9[2] = g(i + 5); m9[5] = g(i + 6); m9[8] = 1f
                if (c[i + 7] != 0) cv.clipRect(g(i + 8), g(i + 9), g(i + 10), g(i + 11))
                matrix.setValues(m9); cv.concat(matrix); i += 12
            }
            15 -> { cv.restore(); i += 1 }
            17 -> {
                paint.color = c[i + 1]; val s = g(i + 2)
                paint.style = if (s >= 0) Paint.Style.STROKE else Paint.Style.FILL; if (s >= 0) paint.strokeWidth = s
                paint.strokeCap = if (c[i + 4] != 0) Paint.Cap.ROUND else Paint.Cap.BUTT
                val even = c[i + 3] != 0; i = readPath(i + 5)
                path.fillType = if (even) Path.FillType.EVEN_ODD else Path.FillType.WINDING
                cv.drawPath(path, paint)
            }
            18 -> { val diff = c[i + 1] != 0; i = readPath(i + 2); cv.save(); if (diff) cv.clipOutPath(path) else cv.clipPath(path) }
            20 -> { paint.shader = gradient(i); i += 8 + 2 * c[i + 3] }
            19 -> { cv.saveLayerAlpha(null, (g(i + 1) * 255).toInt()); i += 2 }
            else -> error("command $op at $i")
        }
        l0.node.endRecording()
    }

    private var native: ViewHolder? = null
    // The focused Swift field, as Android's input method sees it.
    private val imm by lazy { context.getSystemService(InputMethodManager::class.java) }
    init { isFocusable = true; isFocusableInTouchMode = true }
    internal val textOverlays = AndroidTextFieldOverlays(this)
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); textOverlays.hide() }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && Bridge.key(e.keyCode, 0, 0)) return true     // back drops the selection first
        return super.dispatchKeyEvent(e)
    }
    override fun onCheckIsTextEditor() = Bridge.hasField()
    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        if (!Bridge.hasField()) return null
        info.update(Bridge.imeText(), Bridge.imeState())
        return StatelessInputConnection(this)
    }
    /** The numbers are Swift's ImeCall. */
    fun ime(what: Int, a: Int, b: Int, c: Int, d: Int) {
        when (what) {
            0 -> { if (!isFocused) requestFocus(); imm.restartInput(this) }
            1 -> { imm.hideSoftInputFromWindow(windowToken, 0); if (!Bridge.hasField()) imm.restartInput(this) }
            2 -> imm.updateSelection(this, a, b, c, d)
            3 -> imm.restartInput(this)
            4 -> post { imm.showSoftInput(this, 0) }
            5 -> performHapticFeedback(android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            6 -> performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }
    private val keysDown = HashSet<Int>()
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (!Bridge.key(code, e.metaState, e.unicodeChar and android.view.KeyCharacterMap.COMBINING_ACCENT_MASK)) return super.onKeyDown(code, e)
        keysDown += code; return true
    }
    override fun onKeyUp(code: Int, e: KeyEvent) = keysDown.remove(code) || super.onKeyUp(code, e)

    override fun onInterceptTouchEvent(e: MotionEvent) = true
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            native = null
            for (i in 0 until holders.size()) { val h = holders.valueAt(i); if (h.isShown && e.x >= h.left && e.x < h.right && e.y >= h.top && e.y < h.bottom && h.width > 0) native = h }
        }
        native?.let { h -> val c = MotionEvent.obtain(e); c.offsetLocation(-h.left.toFloat(), -h.top.toFloat()); h.dispatchTouchEvent(c); c.recycle() }
        val action = e.actionMasked
        if (action <= MotionEvent.ACTION_CANCEL) Bridge.touch(action, e.x, e.y, e.eventTime)
        return true
    }
}

/** Off only to measure what it does. */
var holdFirstFrame = true
