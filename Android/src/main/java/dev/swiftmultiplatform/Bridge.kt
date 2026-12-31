package dev.swiftmultiplatform

// The calls between Kotlin and Swift. Swift's half is ComposeView.jni.android.swift.

import dev.swiftmultiplatform.ui.text.android.style.*
import dev.swiftmultiplatform.ui.text.android.style.LineHeightSpan
import dev.swiftmultiplatform.ui.text.platform.style.*
import dev.swiftmultiplatform.foundation.text.selection.AndroidTextFieldOverlays
import dev.swiftmultiplatform.ui.graphics.AndroidImageBitmaps

import android.content.Context
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import android.os.Build
import android.graphics.*
import android.text.BoringLayout
import dev.swiftmultiplatform.ui.text.EmojiCompatStatus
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
import dev.swiftmultiplatform.foundation.text.input.internal.*
import dev.swiftmultiplatform.foundation.text.backgroundTextMeasurement
import dev.swiftmultiplatform.ui.text.android.selection.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil

object Bridge {
    /** The app's Swift code and the library, in one file. The build script puts it there. */
    init { System.loadLibrary("ComposeApp") }
    /** Loads it now, for an app that has its own calls into Swift. */
    fun load() {}
    /** The view that Swift's calls are about, and Kotlin's: see [on]. */
    @Volatile var host: ComposeView? = null
        private set
    /** The views with content, by their numbers. */
    private val views = SparseArray<ComposeView>()
    private var lastView = 0
    fun nextViewNumber() = ++lastView
    /**
     * Tells Swift where the app keeps its databases and what stays out of backups, in the environment variables
     * COMPOSE_DATABASE_DIR and COMPOSE_NOBACKUP_DIR. Every ComposeView does; code that opens a database without one
     * (a worker, a service) calls it first.
     */
    fun folders(context: android.content.Context) {
        if (foldersSet) return
        val app = context.applicationContext
        app.getDatabasePath("user.sqlite").parentFile?.let { android.system.Os.setenv("COMPOSE_DATABASE_DIR", it.path, true) }
        android.system.Os.setenv("COMPOSE_NOBACKUP_DIR", app.noBackupFilesDir.path, true)
        foldersSet = true
    }
    private var foldersSet = false
    fun select(v: ComposeView?) {
        if (host === v) return
        host = v
        if (v != null) { app = v.context.applicationContext; folders(v.context) }
        current(v?.number ?: 0)
    }
    /** Makes [v] the view of the calls in [block]: every entry from Android goes through this. */
    internal inline fun <T> on(v: ComposeView, block: () -> T): T {
        val was = host
        select(v)
        try { return block() } finally { if (was !== v && was != null && was.started) select(was) }
    }
    internal fun started(v: ComposeView) { views.put(v.number, v) }
    /** LocalContext, LocalSavedStateRegistryOwner and LocalWindow of view [number]. */
    @JvmStatic fun viewContext(number: Int): Context? = views[number]?.context
    @JvmStatic fun savedStateRegistryOwner(number: Int): Any? = views[number]?.let { it.composeViewContext?.savedStateRegistryOwner ?: it.findViewTreeSavedStateRegistryOwner() ?: it.context as? androidx.savedstate.SavedStateRegistryOwner }
    @JvmStatic fun viewWindow(number: Int): android.view.Window? = views[number]?.context?.let { c ->
        generateSequence(c) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull()?.window
    }
    internal fun stopped(v: ComposeView) { views.remove(v.number); if (host === v) select(null) }
    /** Swift's way to reach a view that isn't the current one; returns the one before. */
    @JvmStatic fun selectView(number: Int): Int { val was = host?.number ?: 0; select(views[number]); return was }
    @JvmStatic private external fun current(view: Int)
    @JvmStatic external fun clearViewModels(store: Int)
    val text: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
    internal val words = text.asIntBuffer()
    val pictures = SparseArray<android.graphics.Bitmap>()
    val layouts = SparseArray<Layout>()
    private var nextText = 1

    /**
     * Content for view [view]: the screen of that name (empty: the app's), the activity's view model store (0: none), the window's
     * words in [text], and what [save] returned before.
     */
    @JvmStatic external fun start(view: Int, screen: String, store: Int, text: ByteBuffer, saved: ByteArray?)
    @JvmStatic external fun stop()
    @JvmStatic external fun save(): ByteArray?
    @JvmStatic external fun update()
    /** The view got the focus by a direction key: what was focused before is at [l], [t], [r], [b] of it, if [hasRect]. */
    @JvmStatic external fun enterFocus(direction: Int, hasRect: Boolean, l: Int, t: Int, r: Int, b: Int)
    /** Focus search from an embedded view; true if something in the content took the focus. */
    /** What [moveFocusFromView] would do, and nothing moves: Swift's FoundFromView. */
    @JvmStatic external fun searchFocusFromView(direction: Int, hasOther: Boolean, fl: Int, ft: Int, fr: Int, fb: Int,
                                                ol: Int, ot: Int, or: Int, ob: Int): Int
    @JvmStatic external fun moveFocusFromView(direction: Int, hasOther: Boolean, fl: Int, ft: Int, fr: Int, fb: Int,
                                              ol: Int, ot: Int, or: Int, ob: Int): Boolean
    /** AndroidComposeView.onMeasure's constraints in pixels (-1: no bound); the root's size, width in the high half. */
    @JvmStatic external fun measure(minWidth: Int, maxWidth: Int, minHeight: Int, maxHeight: Int): Long
    /** Reads what [writeWords] left: InsetsListener's numbers. */
    @JvmStatic external fun insets()
    @JvmStatic external fun dialogInsets()
    fun writeWords(v: IntArray) { for (i in v.indices) words.put(i, v[i]) }
    @JvmStatic external fun lifecycle(to: Int)
    /** onTrimMemory: Swift drops what it can read again. */
    @JvmStatic external fun trimMemory()
    /** Where the view is in its window and on the screen, and the window's size, in pixels. */
    /** Where the windows of popups and dialogs go, in the ComposeView's pixels: ComposeView.updateArea. */
    @JvmStatic external fun overlayArea(x: Int, y: Int, width: Int, height: Int, visibleWidth: Int, visibleHeight: Int,
                                        left: Int, top: Int, right: Int, bottom: Int)
    @JvmStatic external fun touchedBeyondWindows()
    @JvmStatic external fun showLayoutBounds(on: Boolean)
    @JvmStatic fun view(number: Int): Any? = views[number]
    /** ui-test's captureToImage: ComposeView.captureRegion. */
    @JvmStatic fun captureRegion(number: Int, left: Int, top: Int, width: Int, height: Int, only: Int): Any? = views[number]?.captureRegion(left, top, width, height, only)
    /** What Swift recorded in frames of a test's own, which this side did not ask for; as frame(). */
    @JvmStatic external fun untold(buffer: ByteBuffer): Int
    @JvmStatic fun windowToken(number: Int, layer: Int, token: Any?) { (token as? android.os.IBinder)?.let { views[number]?.windowToken(layer, it) } }
    @JvmStatic external fun positionChanged(windowX: Int, windowY: Int, screenX: Int, screenY: Int, windowWidth: Int, windowHeight: Int, a: Float, b: Float, c: Float, d: Float)
    @JvmStatic fun recommendedTimeout(ms: Int, flags: Int) = if (android.os.Build.VERSION.SDK_INT >= 29) host?.accessibility?.manager?.getRecommendedTimeoutMillis(ms, flags) ?: ms else ms
    @JvmStatic external fun canGoBack(): Boolean
    @JvmStatic external fun goBack(): Boolean
    /** Android 14's back gesture; [goBack] ends it, or [backCancelled] when the finger lets it go. */
    @JvmStatic external fun backStarted(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int)
    @JvmStatic external fun backProgressed(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int)
    @JvmStatic external fun backCancelled()
    @JvmStatic external fun hasDialog(): Boolean
    /** Whether something opened it. */
    @JvmStatic fun openUri(uri: String): Boolean {
        val c = host?.context ?: return false
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
        if (c !is android.app.Activity) i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { c.startActivity(i) }.onFailure { android.util.Log.w("Compose", "Nothing opens $uri", it) }.isSuccess
    }
    @JvmStatic external fun rootLayer(): Int
    @JvmStatic private external fun sendOutputToLog()
    private var logging = false
    /** While developing, what Swift prints is in the log. */
    fun logIfDebuggable(c: Context) {
        val app = c.applicationInfo
        if (logging || app.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0 && (android.os.Build.VERSION.SDK_INT < 29 || !app.isProfileableByShell)) return
        logging = true; sendOutputToLog()
    }
    @JvmStatic external fun frame(buffer: ByteBuffer, nanos: Long): Int
    @JvmStatic external fun copy(buffer: ByteBuffer): Int
    @JvmStatic external fun indirect(action: Int, changed: Int, count: Int, uptime: Long, axis: Int): Boolean
    @JvmStatic external fun moveFocus(forward: Boolean)
    /** `phase`: PanStart, PanMove, PanEnd, ScaleStart, ScaleChange, ScaleEnd. Pixels. True if something used it. */
    @JvmStatic external fun trackpad(phase: Int, x: Float, y: Float, panX: Float, panY: Float, scale: Float, uptime: Long): Boolean
    /** Bit 0: something here takes the gesture. Bit 1: something here moved with a finger. */
    @JvmStatic external fun touch(action: Int, changed: Int, count: Int, uptime: Long): Int
    fun writeWindow(w: Int, h: Int, density: Float, fontScale: Float, flags: Int, dialogWidth: Int, folds: IntArray, touch: IntArray) {
        words.put(6, folds.size / 5); for (i in folds.indices) words.put(7 + i, folds[i])
        for (i in touch.indices) words.put(7 + folds.size + i, touch[i])
        words.put(0, w); words.put(1, h); words.put(2, density.toRawBits()); words.put(3, fontScale.toRawBits()); words.put(4, flags); words.put(5, dialogWidth)
    }
    @JvmStatic external fun stat(i: Int): Int
    @JvmStatic external fun semantics(buffer: ByteBuffer): Int
    @JvmStatic external fun semanticsOutline(id: Int): FloatArray?
    // Long screenshots (ComposeScrollCaptureCallback).
    @JvmStatic external fun scrollCaptureTarget(): IntArray?
    @JvmStatic external fun scrollCaptureSession(active: Boolean)
    @JvmStatic external fun scrollCaptureBy(delta: Float)
    @JvmStatic external fun scrollCaptureConsumed(): Float
    /** Swift's ContentCaptureManager.isEnabled. */
    @JvmStatic external fun contentCaptureEnabled(): Boolean
    /** Changes with every layout, moved layer and change of semantics. */
    @JvmStatic external fun contentVersion(): Int
    /** Another number after changed semantics. */
    @JvmStatic external fun semanticsVersion(): Int
    /** The node's credentialRequest: the request and its OutcomeReceiver. */
    @JvmStatic external fun credentialRequest(id: Int): Array<Any>?
    @JvmStatic external fun semanticsAction(id: Int, action: Int, x: Float, y: Float, text: String?): Boolean
    @JvmStatic external fun clearFocus()
    /** A mouse's wheel (0, with the turn and Android's pixels per notch) or where it hovers (1, and 2 when it leaves). */
    @JvmStatic external fun mouse(kind: Int, x: Float, y: Float, h: Float, v: Float, hf: Float, vf: Float): Boolean
    /** 1 text, 2 hand, 3 crosshair, 0 nothing special. */
    @JvmStatic external fun pointerIcon(x: Float, y: Float, stylus: Boolean): Int
    @JvmStatic external fun textToolbarAction(item: Int)
    /** The view about to start is inside the AndroidView `viewId`. */
    @JvmStatic external fun parentComposition(viewId: Int, owner: Int)
    @JvmStatic external fun treeComposition(number: Int)
    @JvmStatic external fun rejoin()
    @JvmStatic external fun detached(on: Boolean)
    // The window's recomposer (WindowRecomposer.android.kt).
    @JvmStatic external fun tick(number: Int, nanos: Long)
    @JvmStatic external fun pauseRecomposer(number: Int, paused: Boolean)
    @JvmStatic external fun cancelRecomposer(number: Int)
    @JvmStatic fun requestTick(number: Int) { WindowRecomposer.all[number]?.request() }
    @JvmStatic fun windowRootView(number: Int): android.view.View? = WindowRecomposer.all[number]?.root
    @JvmStatic fun compositionContextNumber(view: android.view.View): Int = view.compositionContext?.number?.takeIf { it < 0 } ?: 0
    @JvmStatic fun setCompositionContext(view: android.view.View, number: Int) { view.compositionContext = if (number == 0) null else CompositionContext(number) }
    @JvmStatic external fun imeEdit(op: Int, a: Int, b: Int, text: String?): Boolean
    /** A handwriting gesture on the focused field, its areas as floats in [words]; see Swift's HandwritingGestureData. */
    @JvmStatic private external fun handwriting(kind: Int, granularity: Int, count: Int, preview: Boolean, text: String, fallback: String?): Int
    fun handwritingGesture(kind: Int, granularity: Int, areas: FloatArray, preview: Boolean, text: String = "", fallback: String? = null): Int {
        for (i in areas.indices) words.put(i, areas[i].toRawBits())
        return handwriting(kind, granularity, areas.size, preview, text, fallback)
    }
    /** Leaves what a CursorAnchorInfo is built from in [words]; returns how many words. */
    @JvmStatic external fun cursorAnchor(): Int
    /** Content from the keyboard that is not text, as ClipDatas' string. */
    @JvmStatic external fun commitContent(clip: String, linkUri: String?, extras: String): Boolean
    @JvmStatic private external fun imeField(what: Int): String?
    @JvmStatic external fun key(code: Int, meta: Int, unicode: Int, down: Boolean): Boolean
    /** The focused field's text as shown, and its selection and options (null when no field is focused). */
    fun imeText() = imeField(0) ?: ""
    /** [imeText]'s characters from [from] up to [to], clipped to it. */
    @JvmStatic external fun imeSlice(from: Int, to: Int): String?
    /** The focused field's text itself, for autofill. */
    fun autofillText() = imeField(2)
    /** "min max\ttext" for the floating toolbar: the text as shown, nothing of a password; null without a field. */
    fun menuText() = imeField(6)
    fun imeState(): ImeState { imeField(1); return ImeState(words) }
    /** The app's own items for the menu over selected text. */
    fun textMenuItems(): List<String> = imeField(3)?.takeIf { it.isNotEmpty() }?.split('\n') ?: emptyList()
    /** EditorInfo's private options, hint locales and whether content is taken. */
    fun editorStrings(): List<String> = imeField(4)?.split('\u001F') ?: emptyList()
    fun hasField() = fieldId() != 0
    /** The languages of the text the classifier reads (PlatformSelectionBehaviors' localeList). */
    fun classifierLocales(): android.os.LocaleList = imeField(5)?.takeIf { it.isNotEmpty() }?.let { android.os.LocaleList.forLanguageTags(it) } ?: android.os.LocaleList.getDefault()
    /** Which text input session there is for the keyboard; 0 for none (no field, or an interceptor keeps the request). */
    @JvmStatic external fun inputSession(): Int
    fun hasInput() = inputSession() != 0
    @JvmStatic private external fun createInputConnection(privateImeOptions: String): String?
    /** The session's request has its say about [info] and makes the connection Swift answers the keyboard with. */
    fun requestConnection(info: android.view.inputmethod.EditorInfo) {
        words.put(0, info.inputType); words.put(1, info.imeOptions); words.put(2, info.initialSelStart); words.put(3, info.initialSelEnd)
        val options = createInputConnection(info.privateImeOptions ?: "") ?: return
        info.inputType = words.get(0); info.imeOptions = words.get(1); info.initialSelStart = words.get(2); info.initialSelEnd = words.get(3)
        info.privateImeOptions = options.ifEmpty { null }
    }
    /** Which field has the focus; 0 for none. */
    @JvmStatic external fun fieldId(): Int
    @JvmStatic fun ime(what: Int, a: Int, b: Int, c: Int, d: Int) { host?.ime(what, a, b, c, d) }
    /** Modifier.imeNestedScroll's calls about the keyboard's animation ([ImeInsetsControl.call]). */
    @JvmStatic fun imeControl(what: Int, value: Int): Int = host?.imeControl?.call(what, value) ?: 0
    /** The controller the scroll asked for is ready, or is gone. */
    @JvmStatic external fun imeControlChanged(view: Int, ready: Boolean)
    @JvmStatic external fun rippleChanged(id: Int)
    /** `what`: 0 press, 1 release, 2 the ripple is gone. */
    @JvmStatic fun ripple(what: Int, id: Int, x: Float, y: Float, w: Int, h: Int, radius: Int, color: Int, bounded: Boolean) { host?.ripples?.change(what, id, x, y, w, h, radius, color, bounded) }
    /** The edge effects of a scroll container; the numbers are Swift's EdgeCall. */
    @JvmStatic fun edge(id: Int, what: Int, side: Int, a: Float, b: Float): Float = host?.let { dev.swiftmultiplatform.foundation.OverscrollEffects.change(it.context, id, what, side, a, b) } ?: 0f
    @JvmStatic fun clipboard(set: String?): String? {
        val m = host?.context?.getSystemService(android.content.ClipboardManager::class.java) ?: return null
        if (set != null) { m.setPrimaryClip(android.content.ClipData.newPlainText("plain text", set)); return null }
        return m.primaryClip?.getItemAt(0)?.coerceToText(host!!.context)?.toString()
    }
    /** The whole clip, see ClipDatas. */
    @JvmStatic fun clip(set: String?): String? =
        host?.context?.getSystemService(android.content.ClipboardManager::class.java)?.let { dev.swiftmultiplatform.ui.platform.ClipDatas.clipboard(it, set) }
    /** Swift starts a drag, with the picture [shadow] under the finger. */
    @JvmStatic fun startDrag(shadow: Int, clip: String, flags: Int): Boolean =
        AndroidImageBitmaps[shadow]?.let { host?.startDrag(it, clip, flags) } ?: false
    /** `Modifier.magnifier`: shows number [id] with these values, or hides it without any. Its size, two ints. */
    @JvmStatic fun magnifier(id: Int, values: FloatArray?): Long = host?.magnifiers?.change(id, values) ?: 0L
    /** Where the view is on the screen, two ints. */
    @JvmStatic fun locationOnScreen(): Long { val at = IntArray(2); host?.getLocationOnScreen(at); return (at[0].toLong() shl 32) or (at[1].toLong() and 0xffffffffL) }
    /** What the views around this one take of a scroll or fling, see NestedScrollInteropConnection. */
    @JvmStatic fun nestedScroll(kind: Int, x: Float, y: Float, consumedX: Float, consumedY: Float, isTouch: Boolean): Long =
        host?.nestedScrollInterop?.ask(kind, x, y, consumedX, consumedY, isTouch) ?: 0L
    /** For the files of another app in the drop that is being handled. */
    @JvmStatic fun requestDragPermission() { host?.requestDragPermission() }
    /** A DragEvent of the view: its action, where, and the clip, which has items only when they are dropped. */
    @JvmStatic external fun drag(action: Int, x: Float, y: Float, clip: String?, local: Boolean): Boolean
    @JvmStatic external fun suggested(start: Int, end: Int)
    private val classifying by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    /** As Compose's PlatformSelectionBehaviorsImpl: TextClassifier may not run on the main thread. */
    @JvmStatic fun suggestSelection(text: String, start: Int, end: Int) {
        val h = host ?: return
        // PlatformSelectionBehaviorsImpl: text in a field or not; 300 ms to make the classifier and 200 for its answer.
        val type = if (hasField()) android.view.textclassifier.TextClassifier.WIDGET_TYPE_EDITTEXT else android.view.textclassifier.TextClassifier.WIDGET_TYPE_TEXTVIEW
        val locales = classifierLocales()
        classifying.execute {
            val r = runCatching {
                val m = h.context.getSystemService(android.view.textclassifier.TextClassificationManager::class.java)
                val began = android.os.SystemClock.uptimeMillis()
                val s = m.createTextClassificationSession(android.view.textclassifier.TextClassificationContext.Builder(h.context.packageName, type).build())
                val made = android.os.SystemClock.uptimeMillis()
                val answer = s.suggestSelection(android.view.textclassifier.TextSelection.Request.Builder(text, start, end).setDefaultLocales(locales).build())
                s.destroy()
                answer.takeIf { made - began <= 300 && android.os.SystemClock.uptimeMillis() - made <= 200 }
            }.getOrNull() ?: return@execute
            h.post { if (h.started) on(h) { suggested(r.selectionStartIndex, r.selectionEndIndex) } }
        }
    }
    private var wordsOf: Pair<Int, WordIterator>? = null
    /** Layout.getSelectionPath's rectangles, line by line, left in [words] as (line, left, right); returns how many. */
    @JvmStatic fun selectionRects(id: Int, start: Int, end: Int): Int {
        val l = layouts[id] ?: return 0
        val path = android.graphics.Path(); l.getSelectionPath(start, end, path)
        // Four times as wide, so that the Region's whole numbers keep the fractions of a pixel.
        path.transform(android.graphics.Matrix().apply { setScale(4f, 1f) })
        var n = 0
        val band = android.graphics.Region(); val r = android.graphics.Rect()
        for (line in l.getLineForOffset(start)..l.getLineForOffset(end)) {
            if (!band.setPath(path, android.graphics.Region(-32000, l.getLineTop(line), 32000, l.getLineBottom(line)))) continue
            val rects = android.graphics.RegionIterator(band)
            while (rects.next(r) && n * 3 + 3 <= words.capacity()) {
                words.put(n * 3, line); words.put(n * 3 + 1, (r.left / 4f).toRawBits()); words.put(n * 3 + 2, (r.right / 4f).toRawBits())
                n++
            }
        }
        return n
    }
    /** AndroidPath.op for Swift's Path: fill type and verbs in, fill type and (verb, x, y) lines out; null if Skia can't. */
    @JvmStatic fun pathOp(a: FloatArray, b: FloatArray, op: Int, tolerance: Float): FloatArray? {
        fun path(w: FloatArray) = android.graphics.Path().apply {
            fillType = if (w[0] == 1f) android.graphics.Path.FillType.EVEN_ODD else android.graphics.Path.FillType.WINDING
            var i = 1
            while (i < w.size) when (w[i++].toInt()) {
                0 -> { moveTo(w[i], w[i + 1]); i += 2 }
                1 -> { lineTo(w[i], w[i + 1]); i += 2 }
                2 -> { quadTo(w[i], w[i + 1], w[i + 2], w[i + 3]); i += 4 }
                3 -> { cubicTo(w[i], w[i + 1], w[i + 2], w[i + 3], w[i + 4], w[i + 5]); i += 6 }
                else -> close()
            }
        }
        val r = android.graphics.Path()
        if (!r.op(path(a), path(b), android.graphics.Path.Op.values()[op])) return null
        val even = r.fillType == android.graphics.Path.FillType.EVEN_ODD
        // (length fraction, x, y); two points at the same length are a move to the next contour.
        val p = r.approximate(tolerance)
        val out = FloatArray(1 + p.size)
        out[0] = if (even) 1f else 0f
        for (i in 0 until p.size / 3) {
            out[1 + i * 3] = if (i == 0 || p[i * 3] == p[i * 3 - 3]) 0f else 1f
            out[2 + i * 3] = p[i * 3 + 1]; out[3 + i * 3] = p[i * 3 + 2]
        }
        return out
    }
    /** Questions about a paragraph; the numbers are Swift's TextQuery. */
    @JvmStatic fun queryText(id: Int, what: Int, a: Int, x: Float): Float {
        val l = layouts[id] ?: return 0f
        return when (what) {
            0 -> if (x == 0f) l.getPrimaryHorizontal(a) else l.getSecondaryHorizontal(a)
            1 -> l.getOffsetForHorizontal(a, x).toFloat()
            4 -> l.width.toFloat()
            5 -> {      // TextLayoutResult.getHorizontalPosition: the side of the run that the selected character is in
                val o = if (x != 0f) maxOf(a - 1, 0) else a
                if (l.isRtlCharAt(o) == (l.getParagraphDirection(l.getLineForOffset(a)) < 0)) l.getPrimaryHorizontal(a) else l.getSecondaryHorizontal(a)
            }
            6 -> if (l.isRtlCharAt(a)) 1f else 0f
            7 -> boxSide(l, a, true)
            8 -> boxSide(l, a, false)
            9 -> longestWord(l)
            else -> {
                val i = wordsOf?.takeIf { it.first == id } ?: (id to WordIterator(l.text, 0, l.text.length, java.util.Locale.getDefault())).also { wordsOf = it }
                (if (what == 2) i.second.getWordStart(a) else i.second.getWordEnd(a)).toFloat()
            }
        }
    }

    /** LayoutIntrinsics.computeMinIntrinsicWidth: the ten longest pieces between line break opportunities, measured with their spans. */
    private fun longestWord(l: android.text.Layout): Float {
        val breaks = java.text.BreakIterator.getLineInstance(l.paint.textLocale)
        breaks.setText(l.text.toString())
        val longest = java.util.PriorityQueue<IntRange>(10, compareBy { it.last - it.first })
        var start = 0; var end = breaks.next()
        while (end != java.text.BreakIterator.DONE) {
            if (longest.size < 10) longest.add(start..end)
            else if (longest.peek()!!.let { it.last - it.first } < end - start) { longest.poll(); longest.add(start..end) }
            start = end; end = breaks.next()
        }
        return longest.maxOfOrNull { android.text.Layout.getDesiredWidth(l.text, it.first, it.last, l.paint) } ?: 0f
    }
    /** TextLayout.getBoundingBox's left or right side of the character at [offset]. */
    private fun boxSide(l: android.text.Layout, offset: Int, left: Boolean): Float {
        val o = minOf(offset, maxOf(l.text.length - 1, 0))
        val line = l.getLineForOffset(o)
        val ltrLine = l.getParagraphDirection(line) == android.text.Layout.DIR_LEFT_TO_RIGHT
        val rtlChar = l.text.isNotEmpty() && l.isRtlCharAt(o)
        val primary = ltrLine != rtlChar
        // The side the character starts on is the left one for a character that reads left to right.
        val start = left != rtlChar
        val at = if (start) o else minOf(o + 1, l.text.length)
        // Upstream where the next character stands on the next line.
        return if (!start && line + 1 < l.lineCount && at == l.getLineStart(line + 1)) lineEndHorizontal(l, line, at, primary)
        else if (primary) l.getPrimaryHorizontal(at) else l.getSecondaryHorizontal(at)
    }
    /** LayoutHelper.getHorizontalPosition with `upstream`: [offset] as the end of [line]. */
    private fun lineEndHorizontal(l: android.text.Layout, line: Int, offset: Int, primary: Boolean): Float {
        val start = l.getLineStart(line)
        var end = offset
        while (end > start && isLineEndSpace(l.text[end - 1])) end--
        val rtlParagraph = l.getParagraphDirection(line) == android.text.Layout.DIR_RIGHT_TO_LEFT
        val paragraphStart = android.text.TextUtils.lastIndexOf(l.text, '\n', start - 1) + 1
        val newline = android.text.TextUtils.indexOf(l.text, '\n', start)
        val chars = CharArray((if (newline < 0) l.text.length else newline + 1) - paragraphStart)
        android.text.TextUtils.getChars(l.text, paragraphStart, paragraphStart + chars.size, chars, 0)
        val bidi = if (end > start && java.text.Bidi.requiresBidi(chars, 0, chars.size)) java.text.Bidi(chars, 0, null, 0, chars.size,
            if (rtlParagraph) java.text.Bidi.DIRECTION_RIGHT_TO_LEFT else java.text.Bidi.DIRECTION_LEFT_TO_RIGHT).createLineBidi(start - paragraphStart, end - paragraphStart) else null
        if (bidi == null || bidi.runCount == 1) {
            val rtlRun = l.isRtlCharAt(start)
            val startsLeft = if (primary || rtlParagraph == rtlRun) !rtlParagraph else rtlParagraph
            return if (startsLeft) l.getLineRight(line) else l.getLineLeft(line)
        }
        val runs = Array(bidi.runCount) { Triple(start + bidi.getRunStart(it), start + bidi.getRunLimit(it), bidi.getRunLevel(it) % 2 == 1) }
        val levels = ByteArray(bidi.runCount) { bidi.getRunLevel(it).toByte() }
        java.text.Bidi.reorderVisually(levels, 0, runs, 0, runs.size)
        val index = runs.indexOfFirst { it.second == end }
        if (index < 0) return l.getPrimaryHorizontal(offset)
        val wantsLeft = if (primary || rtlParagraph == runs[index].third) rtlParagraph else !rtlParagraph
        return when {
            index == 0 && wantsLeft -> l.getLineLeft(line)
            index == runs.lastIndex && !wantsLeft -> l.getLineRight(line)
            else -> l.getPrimaryHorizontal(runs[if (wantsLeft) index - 1 else index + 1].second)
        }
    }
    private fun isLineEndSpace(c: Char) = c == ' ' || c == '\n' || c == '\u1680' || c in '\u2000'..'\u200A' && c != '\u2007' || c == '\u205F' || c == '\u3000'

    // Swift's ImageBitmap; these come from any thread.
    private var app: Context? = null
    private fun context() = host?.context ?: app!!
    @JvmStatic fun contextMenuColors(): String = dev.swiftmultiplatform.foundation.contextmenu.computeContextMenuColors(context())
    /** A label by its name in the string resources; null when there is none. */
    @JvmStatic fun string(name: String): String? {
        // "android:copy" is one of the system's own.
        val system = name.startsWith("android:")
        if (name == "locales:") return android.os.LocaleList.getDefault().toLanguageTags()
        if (name.startsWith("menu:")) return host?.textOverlays?.toolbar?.command(name.substring(5))
        if (name.startsWith("font:")) return dev.swiftmultiplatform.ui.text.font.AndroidFontLoader.command(context(), name.substring(5), ::face)
        if (name.startsWith("res:")) return dev.swiftmultiplatform.ui.res.answerResource(context(), name.substring(4))
        if (name.startsWith("calendar:")) return dev.swiftmultiplatform.material3.internal.CalendarModelImpl.answer(context(), name.substring(9))
        val c = context(); val id = c.resources.getIdentifier(if (system) name.substring(8) else name, "string", if (system) "android" else c.packageName)
        return if (id == 0) null else c.resources.getString(id)
    }
    @JvmStatic fun createImage(w: Int, h: Int, config: Int, hasAlpha: Boolean, pixels: IntArray?) = AndroidImageBitmaps.create(w, h, config, hasAlpha, pixels)
    @JvmStatic fun imageFromBytes(rgba: ByteBuffer, w: Int, h: Int, f16: Boolean, hasAlpha: Boolean, p3: Boolean) = AndroidImageBitmaps.fromBytes(rgba, w, h, f16, hasAlpha, p3)
    @JvmStatic fun readImage(id: Int, x: Int, y: Int, w: Int, h: Int) = AndroidImageBitmaps.readPixels(id, x, y, w, h)
    /** GraphicsLayer.toImageBitmap */
    @JvmStatic fun layerImage(id: Int, w: Int, h: Int): Int = host?.picture(id, w, h)?.let { AndroidImageBitmaps.keep(it) } ?: 0
    @JvmStatic fun freeImage(id: Int) = AndroidImageBitmaps.free(id)
    @JvmStatic fun prepareImage(id: Int) = AndroidImageBitmaps.prepareToDraw(id)
    /** `JavaObject.asImageBitmap`: the Bitmap under a number of its own, as `id width height look`; empty for anything else. */
    @JvmStatic fun keepImage(bitmap: Any?): String = AndroidImageBitmaps.keepForeign(bitmap)
    /** `ImageBitmap.asAndroidBitmap` */
    @JvmStatic fun imageObject(id: Int): android.graphics.Bitmap? = AndroidImageBitmaps[id]
    /** Swift's Canvas(image): commands of the frame list, drawn into the bitmap. */
    @JvmStatic fun drawImage(id: Int, commands: IntArray) { host?.drawInto(AndroidImageBitmaps[id] ?: return, commands) }
    @JvmStatic fun decodeImage(request: Int, bytes: ByteArray?, uri: String?, width: Int, height: Int, fit: Int) = AndroidImageBitmaps.decode(context(), request, bytes, uri, width, height, fit)
    @JvmStatic fun resource(name: String) = AndroidImageBitmaps.resource(context(), name)
    @JvmStatic fun decodeImageNow(bytes: ByteArray) = AndroidImageBitmaps.decodeNow(bytes)
    @JvmStatic external fun imageDecoded(request: Int, id: Int, w: Int, h: Int, look: Int)

    // Embedded views. Swift measures and places them, and hands touches on; see AndroidView.android.swift.
    @JvmStatic fun activity(): Context = context()
    /** Compose's ViewTreeHostDefaultProvider: a tag of the view or of a view above it. */
    @JvmStatic fun viewTreeHostDefault(view: Int, tagKey: Int): Any? {
        var current: View? = views[view]
        while (current != null) {
            current.getTag(tagKey)?.let { return it }
            current = current.parent as? View
        }
        return null
    }
    @JvmStatic fun addView(id: Int, v: View) { host?.host(id, v, nextLifecycle, nextSavedStateOwner); nextLifecycle = -1; nextSavedStateOwner = null }
    // For the view that [addView] adds next: the owners of its place in the content, which it has to find while it is attached.
    private var nextLifecycle = -1
    private var nextSavedStateOwner: androidx.savedstate.SavedStateRegistryOwner? = null
    @JvmStatic fun nextViewLifecycle(state: Int) { nextLifecycle = state }
    // rememberSaveable's Parcelables and a saveable page's SavedStateRegistryOwner (SaveableStateRegistryWrapper).
    @JvmStatic fun parcelText(value: Any?): String = dev.swiftmultiplatform.runtime.saveable.parcelText(value)
    @JvmStatic fun parcelValue(text: String): Any? = dev.swiftmultiplatform.runtime.saveable.parcelValue(text)
    @JvmStatic fun isParcelable(value: Any?): Boolean = value is android.os.Parcelable
    @JvmStatic fun saveablePageOwner(restored: String): Any = dev.swiftmultiplatform.runtime.saveable.SaveableStateRegistryWrapper(restored)
    @JvmStatic fun savePageOwner(owner: Any?): String = (owner as? dev.swiftmultiplatform.runtime.saveable.SaveableStateRegistryWrapper)?.save() ?: ""
    @JvmStatic fun nextViewSavedStateOwner(owner: Any?) { nextSavedStateOwner = owner as? androidx.savedstate.SavedStateRegistryOwner }
    @JvmStatic fun removeView(id: Int) { host?.unhost(id) }
    @JvmStatic fun measureView(id: Int, minW: Int, maxW: Int, minH: Int, maxH: Int): Long = host?.holders?.get(id)?.measureFor(minW, maxW, minH, maxH) ?: 0
    @JvmStatic fun touchView(id: Int, cancel: Boolean): Boolean = host?.touchView(id, cancel) ?: false
    @JvmStatic fun viewHasFocusable(id: Int): Boolean = host?.holders?.get(id)?.view?.hasFocusable() ?: false
    @JvmStatic fun viewRequestFocus(id: Int, direction: Int, hasRect: Boolean, l: Int, t: Int, r: Int, b: Int): Boolean =
        host?.holders?.get(id)?.requestInteropFocus(direction, if (hasRect) android.graphics.Rect(l, t, r, b) else null) ?: false
    /** The ComposeView takes the focus from the embedded view; cleared, it could go to any view of the window. */
    @JvmStatic fun viewClearFocus(id: Int) { val h = host ?: return; val v = h.holders.get(id)?.view ?: return; if ((v.hasFocus() || v.isFocused) && !h.takeFocus()) v.clearFocus() }
    /** Tab past the content's end: the next view outside [number] takes the focus. */
    @JvmStatic fun leaveView(number: Int, direction: Int): Boolean = views[number]?.leave(direction) ?: false
    @JvmStatic fun viewLifecycle(id: Int, state: Int) { host?.holders?.get(id)?.lifecycle(state) }
    /** isComposeRootInScrollableContainer: a press waits before it shows. */
    @JvmStatic fun delaysPressedState(): Boolean = generateSequence(host?.parent) { it.parent }.any { (it as? android.view.ViewGroup)?.shouldDelayChildPressedState() == true }
    /** The touch Swift is being told about, moved by [dx], [dy] (PointerInteropUtils); null once it is over. */
    @JvmStatic fun motionEvent(time: Long, dx: Float, dy: Float, cancel: Boolean): MotionEvent? = host?.motionEvent(time, dx, dy, cancel)
    @JvmStatic fun saveView(id: Int): ByteArray? {
        val v = host?.holders?.get(id)?.view ?: return null
        val all = SparseArray<android.os.Parcelable>(); v.saveHierarchyState(all)
        val p = android.os.Parcel.obtain()
        // A state that can't be written, with a file or a bitmap in the graphics memory for example, is left out.
        return try { p.writeSparseArray(all); p.marshall() } catch (e: RuntimeException) { null } finally { p.recycle() }
    }
    @JvmStatic fun restoreView(v: View, bytes: ByteArray) {
        val p = android.os.Parcel.obtain()
        try { p.unmarshall(bytes, 0, bytes.size); p.setDataPosition(0); @Suppress("DEPRECATION") p.readSparseArray<android.os.Parcelable>(v.context.classLoader)?.let { v.restoreHierarchyState(it) } }
        catch (e: RuntimeException) { android.util.Log.w("Compose", "Can't restore a view", e) } finally { p.recycle() }
    }
    @JvmStatic external fun viewWantsLayout(id: Int)
    @JvmStatic external fun viewDisallowsIntercept(id: Int, disallow: Boolean)
    @JvmStatic external fun viewIntoView(id: Int, left: Int, top: Int, right: Int, bottom: Int)
    /** Before or after the view scrolled. What Compose took, the x in the upper half. */
    @JvmStatic external fun viewScroll(id: Int, before: Boolean, usedX: Int, usedY: Int, dx: Int, dy: Int, touch: Boolean): Long
    @JvmStatic external fun viewFocus(id: Int, gained: Boolean)
    @JvmStatic external fun viewFling(id: Int, before: Boolean, consumed: Boolean, vx: Float, vy: Float)

    @JvmStatic fun requestFrame(view: Int) { views[view]?.swiftWantsFrame() }
    @JvmStatic fun watchFrames(view: Int, on: Boolean) { views[view]?.watchFrames(on) }
    /** `Modifier.preferredFrameRate`: a rate, a category (-3 normal, -4 high) or NaN for none. */
    @JvmStatic fun preferFrameRate(view: Int, rate: Float) { views[view]?.preferFrameRate(rate) }
    /** Android's times for a frame it has shown, in nanoseconds. */
    @JvmStatic external fun frameShown(vsync: Long, total: Long, gpu: Long, deadline: Long, hz: Float)
    @JvmStatic external fun handleTouch(which: Int, action: Int, x: Float, y: Float, slop: Float)
    @JvmStatic external fun menu(item: Int)
    @JvmStatic external fun magnifierWidth(px: Int)
    /** Swift wrote what to show around the focused field into the shared buffer. */
    @JvmStatic fun overlays() { host?.textOverlays?.update(words) }

    /** Text sizes follow the font size the user chose, by Android's own rule (from Android 14 large text grows less). */
    /** LocalDensity's font scale for the text being measured, or 0 for the user's setting. */
    private var textFontScale = 0f
    private val scaledMetrics = android.util.DisplayMetrics()
    @Suppress("DEPRECATION")
    private fun sp(px: Float): Float {
        var m = host?.resources?.displayMetrics ?: return px
        if (textFontScale > 0f) { scaledMetrics.setTo(m); scaledMetrics.scaledDensity = m.density * textFontScale; m = scaledMetrics }
        @Suppress("DEPRECATION") if (m.scaledDensity == m.density) return px
        @Suppress("DEPRECATION") if (android.os.Build.VERSION.SDK_INT < 34)
            return dev.swiftmultiplatform.ui.unit.FontScaling.spToDp(px / m.density, m.scaledDensity / m.density) * m.density
        return android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, px / m.density, m)
    }
    /** Where the next paragraph's words are: [words], or a buffer of its own when that is too small. */
    private var request = words
    @JvmStatic fun paragraphRoom(count: Int): ByteBuffer {
        val room = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
        request = room.asIntBuffer()
        return room
    }
    private fun requested(spans: Int): Extra { val from = request; request = words; return Extra(spans * 9, from) }
    /** droidExtra's words, after the span words: the paragraph's header, then records. */
    private class Extra(private val at: Int, val words: java.nio.IntBuffer) {
        val size = words.get(at)
        operator fun get(i: Int) = words.get(at + 1 + i)
        fun float(i: Int) = Float.fromBits(get(i))
        /** Where each record starts: kind, start, end, values. */
        val records: IntArray = run {
            val out = ArrayList<Int>()
            var i = HEADER
            while (i < size) {
                out.add(i)
                i += 3 + when (get(i)) { 1, 10 -> 2; 2, 6 -> 1; 3 -> 4; 4, 5, 8, 9, 11 -> 1 + get(i + 3); else -> 5 }
            }
            out.toIntArray()
        }
        fun string(i: Int) = String(CharArray(get(i)) { get(i + 1 + it).toChar() })
        val ellipsis: TextUtils.TruncateAt? get() = when (get(0)) { 1 -> TextUtils.TruncateAt.END; 2 -> TextUtils.TruncateAt.START; 3 -> TextUtils.TruncateAt.MIDDLE; else -> null }
        val direction get() = when (get(1)) {
            0 -> TextDirectionHeuristics.LTR; 1 -> TextDirectionHeuristics.RTL
            3 -> TextDirectionHeuristics.FIRSTSTRONG_RTL; else -> TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        val hyphenate get() = get(2) != 0
        val maxHeight get() = get(10)
        companion object { const val HEADER = 11 }
    }
    /** The base style's records that belong to the paint (their end is -1). */
    private fun applyToPaint(p: TextPaint, e: Extra) {
        for (r in e.records) {
            if (e[r + 2] >= 0) continue
            when (e[r]) {
                3 -> p.setShadowLayer(correctBlurRadius(e.float(r + 6)), e.float(r + 4), e.float(r + 5), e[r + 3])
                4 -> p.fontFeatureSettings = e.string(r + 3)
                5 -> p.textLocales = android.os.LocaleList.forLanguageTags(e.string(r + 3))
                10 -> { p.textScaleX *= e.float(r + 3); p.textSkewX += e.float(r + 4) }
            }
        }
    }
    /** A DrawStyleSpan's path effect (AndroidPathEffect.android.kt), from [at], which is left after it. */
    private fun spanEffect(e: Extra, at: IntArray): android.graphics.PathEffect {
        val i = at[0]
        return when (e[i]) {
            1 -> { val n = e[i + 1]; at[0] = i + 3 + n; android.graphics.DashPathEffect(FloatArray(n) { e.float(i + 3 + it) }, e.float(i + 2)) }
            2 -> { at[0] = i + 2; android.graphics.CornerPathEffect(e.float(i + 1)) }
            3 -> { at[0] = i + 1; val outer = spanEffect(e, at); android.graphics.ComposePathEffect(outer, spanEffect(e, at)) }
            else -> {
                at[0] = i + 5 + e[i + 4]
                android.graphics.PathDashPathEffect(spanPath(e, i + 5, at[0]), e.float(i + 1), e.float(i + 2), when (e[i + 3]) {
                    0 -> android.graphics.PathDashPathEffect.Style.TRANSLATE; 1 -> android.graphics.PathDashPathEffect.Style.ROTATE; else -> android.graphics.PathDashPathEffect.Style.MORPH })
            }
        }
    }
    /** A stamped effect's shape, from [from] to [end]. */
    private fun spanPath(e: Extra, from: Int, end: Int): android.graphics.Path {
        val path = android.graphics.Path(); var i = from
        fun g(k: Int) = e.float(k)
        while (i < end) when (e[i]) {
            0 -> { path.moveTo(g(i + 1), g(i + 2)); i += 3 }
            1 -> { path.lineTo(g(i + 1), g(i + 2)); i += 3 }
            2 -> { path.quadTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4)); i += 5 }
            3 -> { path.cubicTo(g(i + 1), g(i + 2), g(i + 3), g(i + 4), g(i + 5), g(i + 6)); i += 7 }
            else -> { path.close(); i += 1 }
        }
        return path
    }
    /** Same span classes as Compose: nine words for each span, and droidExtra's records. */
    private fun styled(text: CharSequence, count: Int, e: Extra): SpannableString {
        val s = SpannableString(text)
        val plain = text
        val words = e.words
        fun set(x: Any, a: Int, b: Int) { if (a >= 0 && a < b && b <= plain.length) s.setSpan(x, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        fun span(k: Int) {
            val o = k * 9; val a = words.get(o); val b = minOf(words.get(o + 1), plain.length); val has = words.get(o + 2)
            if (has and 1 != 0) set(ForegroundColorSpan(words.get(o + 3)), a, b)
            if (has and 2 != 0) set(BackgroundColorSpan(words.get(o + 4)), a, b)
            if (has and 4 != 0) set(AbsoluteSizeSpan(Math.round(sp(Float.fromBits(words.get(o + 5))))), a, b)
            if (has and 8 != 0) set(FaceSpan(typeface(words.get(o + 8), words.get(o + 6), words.get(o + 7) != 0)), a, b)
            if (has and 16 != 0) set(UnderlineSpan(), a, b)
            if (has and 32 != 0) set(StrikethroughSpan(), a, b)
        }
        // Typefaces first, then what reads their metrics (the baseline shift), then the rest; letter spacing needs the final sizes.
        for (k in 0 until count) if (words.get(k * 9 + 2) == 8) span(k)
        for (r in e.records) if (e[r] == 2) set(BaselineShiftSpan(e.float(r + 3)), e[r + 1], e[r + 2])
        for (k in 0 until count) if (words.get(k * 9 + 2) != 8) span(k)
        for (r in e.records) {
            val a = e[r + 1]; val b = e[r + 2]
            when (e[r]) {
                3 -> set(ShadowSpan(e[r + 3], e.float(r + 4), e.float(r + 5), e.float(r + 6)), a, b)
                4 -> set(FontFeatureSpan(e.string(r + 3)), a, b)
                5 -> set(LocaleSpan(android.os.LocaleList.forLanguageTags(e.string(r + 3))), a, b)
                6 -> set(RelativeSizeSpan(e.float(r + 3)), a, b)
                // Count, then kind, tile modes, alpha, four places, the number of stops, colours, stops.
                8 -> {
                    val n = e[r + 11]
                    set(ShaderBrushSpan(e[r + 4], e[r + 5], e.float(r + 6), FloatArray(4) { e.float(r + 7 + it) },
                        IntArray(n) { e[r + 12 + it] }, FloatArray(n) { e.float(r + 12 + n + it) },
                        if (e[r + 4] == 3) AndroidImageBitmaps[e[r + 12]] else null,
                        // Colours that sRGB doesn't hold come as parts after the stops.
                        if (e[r + 3] > 8 + 2 * n) dev.swiftmultiplatform.haze.wideColors(n) { e.float(r + 12 + 2 * n + it) } else null), a, b)
                }
                11 -> set(RuntimeShaderSpan(e[r + 4], e.float(r + 5)), a, b)
                9 -> set(DrawStyleSpan(e.float(r + 4), e[r + 5], e[r + 6], e.float(r + 7), if (e[r + 3] > 4) spanEffect(e, intArrayOf(r + 8)) else null), a, b)
                10 -> { set(ScaleXSpan(e.float(r + 3)), a, b); set(SkewXSpan(e.float(r + 4)), a, b) }
                7 -> EmojiCompatStatus.withoutEmoji(s, a, b).also { set(PlaceholderSpan(if (e[r + 4] != 0) e.float(r + 3) else sp(e.float(r + 3)), e[r + 4] != 0,
                    if (e[r + 6] != 0) e.float(r + 5) else sp(e.float(r + 5)), e[r + 6] != 0, e[r + 7]), a, b) }
            }
        }
        for (r in e.records) if (e[r] == 1) {
            set(if (e[r + 3] != 0) LetterSpacingSpanEm(e.float(r + 4)) else LetterSpacingSpanPx(sp(e.float(r + 4))), e[r + 1], e[r + 2])
        }
        return s
    }
    /** A typeface made in Kotlin, which Swift then names with `Typeface(name:)` or `Font(name)`. */
    @JvmStatic fun registerTypeface(name: String, typeface: Typeface) { dev.swiftmultiplatform.ui.text.font.AndroidFontLoader.kept[name] = typeface }
    /** Swift's `Typeface(javaObject)`: the typeface under a name, as `name weight italic`; empty for anything else. */
    @JvmStatic fun keepTypeface(typeface: Any?): String =
        if (typeface is Typeface) dev.swiftmultiplatform.ui.text.font.AndroidFontLoader.keep(typeface) else ""
    /** A font asked for by Swift has arrived, or [failure] says why not. */
    @JvmStatic external fun fontLoaded(id: Int, failure: String?)
    /** EmojiCompat is still loading, or [loaded] is done with it: text is laid out again (EmojiCompatStatus). */
    @JvmStatic external fun emojiState(loaded: Boolean)
    /** A face's name or file and variation settings; see FontFaces in Swift. */
    @JvmStatic private external fun fontFace(code: Int): String?
    private val faces = SparseArray<Typeface>()
    private fun typeface(code: Int, weight: Int, italic: Boolean): Typeface {
        val family = when (code) {
            0 -> Typeface.DEFAULT; 1 -> Typeface.MONOSPACE; 2 -> Typeface.SERIF
            else -> faces[code] ?: load(fontFace(code) ?: "").also { faces.put(code, it) }
        }
        return Typeface.create(family, weight, italic)
    }
    /** One face to a line, the first that loads; none: the default. */
    private fun load(spec: String): Typeface = spec.split('\n').firstNotNullOfOrNull { face(it) } ?: Typeface.DEFAULT
    /** A file, a font resource of the app, a file in its assets, or else a family Android knows (cursive, sans-serif-medium). */
    private fun face(spec: String): Typeface? {
        val (name, settings) = spec.split('\t', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val c = context()
        fun built(b: Typeface.Builder) = b.apply { if (settings.isNotEmpty()) setFontVariationSettings(settings) }.build()
        return runCatching {
            dev.swiftmultiplatform.ui.text.font.AndroidFontLoader.kept[name]?.let { return@runCatching it }
            if (name.startsWith("res:")) return@runCatching dev.swiftmultiplatform.ui.text.font.AndroidFontLoader.withSettings(c.resources.getFont(name.substring(4).toInt()), settings)
            if (name.startsWith("/")) return@runCatching built(Typeface.Builder(name))
            @Suppress("DiscouragedApi") val res = c.resources.getIdentifier(name.substringBeforeLast('.').lowercase(), "font", c.packageName)
            if (res != 0) return@runCatching c.resources.getFont(res)
            listOf(name, "fonts/$name", "$name.ttf", "fonts/$name.ttf", "$name.otf", "fonts/$name.otf").firstNotNullOfOrNull { path ->
                runCatching { c.assets.open(path).close(); built(Typeface.Builder(c.assets, path)) }.getOrNull()
            } ?: Typeface.create(name, Typeface.NORMAL).takeIf { it != Typeface.DEFAULT || name == "sans-serif" }
        }.getOrNull()
    }
    private class FaceSpan(val face: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(p: TextPaint) { p.typeface = face }
        override fun updateMeasureState(p: TextPaint) { p.typeface = face }
    }

    /** StaticLayoutFactory's settings, from the paragraph's header. */
    private fun builder(s: CharSequence, p: TextPaint, w: Int, maxLines: Int, e: Extra): StaticLayout.Builder {
        val b = StaticLayout.Builder.obtain(s, 0, s.length, p, w).setIncludePad(includePad).setUseLineSpacingFromFallbacks(true).setMaxLines(maxLines)
        b.setTextDirection(e.direction)
        b.setHyphenationFrequency(when {
            !e.hyphenate -> Layout.HYPHENATION_FREQUENCY_NONE
            Build.VERSION.SDK_INT >= 33 -> Layout.HYPHENATION_FREQUENCY_FULL_FAST
            else -> Layout.HYPHENATION_FREQUENCY_NORMAL
        })
        b.setBreakStrategy(e[3])     // LineBreaker.BREAK_STRATEGY_SIMPLE, HIGH_QUALITY, BALANCED are 0, 1, 2
        if (Build.VERSION.SDK_INT >= 33) {
            b.setLineBreakConfig(android.graphics.text.LineBreakConfig.Builder().setLineBreakStyle(e[4]).setLineBreakWordStyle(e[5]).build())
        }
        e.ellipsis?.let { b.setEllipsize(it) }
        return b
    }
    /** 2 left, 3 right, 4 centre, 5 justified, 6 end, else start: as wide as the text, within the limits, and aligned in that. */
    private fun aligned(s: CharSequence, p: TextPaint, least: Int, most: Int, maxLines: Int, e: Extra, align: Int): Layout {
        val wanted = maxOf(ceil(Layout.getDesiredWidth(s, p)).toInt() + spaced(s, p), least)
        val b = builder(s, p, if (most >= 0) minOf(wanted, most) else wanted, maxLines, e)
        fun named(n: String) = Layout.Alignment.entries.firstOrNull { it.name == n } ?: Layout.Alignment.ALIGN_NORMAL
        b.setAlignment(when (align) { 2 -> named("ALIGN_LEFT"); 3 -> named("ALIGN_RIGHT"); 4 -> Layout.Alignment.ALIGN_CENTER; 6 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL })
        if (align == 5) b.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        return b.build()
    }
    /** Compose gives letter-spaced text half a pixel more, which ends up as a whole one (LayoutIntrinsics' shouldIncreaseMaxIntrinsic). */
    private fun spaced(s: CharSequence, p: TextPaint) = if (p.letterSpacing != 0f && s.isNotEmpty()) 1 else 0
    /** The text as Android is given it, with its paint; the third is what still wants to hear of the layout's height. */
    private fun paragraph(plain: String, size: Float, weight: Int, italic: Boolean, face: Int, spans: Int, letterSpacing: Float, lineHeight: Float, look: Int, fontScale: Float, e: Extra, wait: Boolean): Triple<CharSequence, TextPaint, LineHeightStyleSpan?> {
        textFontScale = fontScale
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = sp(size)
        p.typeface = typeface(face, weight, italic)
        // Letter spacing is a part of the font size; `look` has the rest of the paragraph's style, see paragraphLook in Swift.
        includePad = look and (1 shl 27) != 0
        // TextPaintExtensions.setTextMotion: an animated text moves by parts of a pixel.
        if (look and (1 shl 26) != 0) { p.flags = p.flags or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG; p.hinting = Paint.HINTING_OFF }
        if (letterSpacing != 0f) p.letterSpacing = if (look and 16 != 0) letterSpacing else sp(letterSpacing) / p.textSize
        p.isUnderlineText = look and 32 != 0; p.isStrikeThruText = look and 64 != 0
        applyToPaint(p, e)
        // TextIndent: both given and not both zero.
        val em = e[8]
        fun indent(i: Int, bit: Int) = e.float(i).let { if (it == 0f) 0f else if (em and bit != 0) it * p.textSize else sp(it) }
        val first = indent(6, 1); val rest = indent(7, 2)
        val styles = spans != 0 || lineHeight != 0f || first != 0f || rest != 0f || e.records.any { e[it + 2] >= 0 }
        var span: LineHeightStyleSpan? = null
        // AndroidParagraphHelper: emoji the phone's font lacks are drawn by EmojiCompat's spans (bit 29: EmojiSupportMatch.None, 30: All).
        val text = if (look and (1 shl 29) != 0) plain else EmojiCompatStatus.process(plain, look and (1 shl 30) != 0, wait)
        var s: CharSequence = if (!styles) text else styled(text, spans, e).also {
            if (first != 0f || rest != 0f) it.setSpan(LeadingMarginSpan.Standard(ceil(first).toInt(), ceil(rest).toInt()), 0, plain.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (lineHeight == 0f) return@also
            val h = if (p.textSize == size) lineHeight else lineHeight / size * p.textSize        // in proportion, as resolveLineHeightInPx
            val end = if (plain.isEmpty() || plain.last() == '\n') plain.length + 1 else plain.length
            // Font padding without a line height style: Compose's plain span, which scales the font's own metrics.
            if (look and (1 shl 28) != 0) { it.setSpan(LineHeightSpan(h), 0, plain.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return@also }
            if (look and 128 != 0) return@also        // one line: its height comes after the layout
            span = LineHeightStyleSpan(h, 0, end, look and 1 != 0, look and 2 != 0, topRatio(look), e[9])
            it.setSpan(span, 0, plain.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // AndroidParagraph.shouldAttachIndentationFixSpan: letter spacing, an end ellipsis and an alignment of its own.
        if (e[0] == 1 && letterSpacing != 0f && (look shr 8 and 7).let { it in 2..4 || it == 6 } && plain.isNotEmpty()) {
            s = (s as? SpannableString ?: SpannableString(s)).also { it.setSpan(IndentationFixSpan(), plain.length - 1, plain.length - 1, 0) }
        }
        return Triple(s, p, span)
    }
    /**
     * BackgroundTextMeasurement: the same text and paint as [measureText] would make, measured on [executor] only for Android
     * to keep the shapes of its words. Both are new here and never touched by this thread again.
     */
    @JvmStatic fun measureTextInBackground(executor: java.util.concurrent.Executor, plain: String, size: Float, weight: Int, italic: Boolean, face: Int, spans: Int, letterSpacing: Float, lineHeight: Float, look: Int, fontScale: Float) {
        val e = requested(spans)
        val (s, p, _) = paragraph(plain, size, weight, italic, face, spans, letterSpacing, lineHeight, look, fontScale, e, false)
        backgroundTextMeasurement(executor, s, p, e.direction)
    }
    /** Swift asks for a paragraph; Android shapes and measures it. The result goes back through [text]. */
    @JvmStatic fun measureText(plain: String, size: Float, weight: Int, italic: Boolean, width: Int, maxLines: Int, ellipsis: Boolean, face: Int, spans: Int, minWidth: Int, letterSpacing: Float, lineHeight: Float, look: Int, fontScale: Float): Int {
        val e = requested(spans)
        val (s, p, span) = paragraph(plain, size, weight, italic, face, spans, letterSpacing, lineHeight, look, fontScale, e, true)
        var laid = lay(s, p, width, maxLines, minWidth, look, e)
        var text: CharSequence = s
        // Before Android 15 the letter spacing stays on the characters that start and middle ellipsis leave out.
        if (Build.VERSION.SDK_INT < 35 && p.letterSpacing != 0f && e[0] >= 2 && laid.first.getEllipsisCount(0) > 0) {
            val before = laid.first.getEllipsisStart(0); val after = before + laid.first.getEllipsisCount(0)
            text = TextUtils.concat(s.subSequence(0, before), "\u2026", s.subSequence(after, s.length))
            laid = lay(text, p, width, maxLines, minWidth, look, e)
        }
        // An end ellipsis also cuts where the height does.
        val most = e.maxHeight
        if (most >= 0 && maxLines > 1 && laid.first.height > most) {
            var fit = 0
            while (fit < laid.first.lineCount && laid.first.getLineBottom(fit) <= most) fit++
            if (fit != maxLines) {
                val l = lay(text, p, width, maxOf(fit, 1), minWidth, look, e)
                return keep(l.first, text, p, width, l.second, span, maxOf(fit, 1), oneLine(l.first, look, lineHeight, size, p, e))
            }
        }
        return keep(laid.first, text, p, width, laid.second, span, maxLines, oneLine(laid.first, look, lineHeight, size, p, e))
    }
    /** The layout, and whether it is as wide as it was made (aligned in that width). */
    private fun lay(s: CharSequence, p: TextPaint, width: Int, maxLines: Int, minWidth: Int, look: Int, e: Extra): Pair<Layout, Boolean> {
        val align = look shr 8 and 7
        val direction = e.direction
        // A right-to-left paragraph starts at the right: it needs the width the text will have.
        val rightToLeft = e[1] != 0 && (direction.isRtl(s, 0, s.length) || TextDirectionHeuristics.ANYRTL_LTR.isRtl(s, 0, s.length))
        if (align > 1 || rightToLeft) return aligned(s, p, minWidth, width, maxLines, e, align) to true
        // As Compose's TextLayout: text that is one simple line gets a BoringLayout, whose line is a whole number of pixels wide.
        // A baseline shift needs StaticLayout, and right-to-left text is never simple.
        val shifted = s is Spanned && s.nextSpanTransition(-1, s.length, BaselineShiftSpan::class.java) < s.length
        val indented = s is Spanned && s.getSpans(0, s.length, LeadingMarginSpan::class.java).isNotEmpty()
        val boring = if (shifted || indented) null
            else if (Build.VERSION.SDK_INT >= 33) BoringLayout.isBoring(s, p, direction, true, null)
            else if (direction.isRtl(s, 0, s.length)) null else BoringLayout.isBoring(s, p)
        val w = if (width >= 0) width else boring?.width ?: (ceil(Layout.getDesiredWidth(s, p)).toInt() + 1)
        val l = if (boring != null && boring.width <= w) {
            val cut = e.ellipsis
            if (Build.VERSION.SDK_INT >= 33) BoringLayout(s, p, w, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, boring, includePad, cut, w, true)
            else BoringLayout(s, p, w, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, boring, includePad, cut, w)
        } else builder(s, p, w, maxLines, e).build()
        return l to false
    }
    /** How far down a text starts, where that isn't 0. */
    val tops = android.util.SparseIntArray()
    /** The height that shows of a text with more lines than it may have (AndroidParagraph.paint clips those). */
    val cuts = android.util.SparseIntArray()
    /** Tells Swift about the lines and keeps the layout for drawing. */
    private fun keep(l: Layout, s: CharSequence, p: TextPaint, width: Int, whole: Boolean, span: LineHeightStyleSpan?, maxLines: Int,
                     single: Pair<Int, Int>?): Int {
        val n = minOf(l.lineCount, maxLines); val top = single?.first ?: span?.topPadding ?: 0
        // TextLayout.getLastLineMetrics: StaticLayout gives an empty last line no line height, so it is measured with a character.
        var extra = 0
        if (span != null && n > 0 && n == l.lineCount && l.getLineStart(n - 1) == l.getLineEnd(n - 1)) {
            val empty = SpannableString("\u200B")
            empty.setSpan(span.copy(0, empty.length, if (n != 1 && span.trimLastLineBottom) false else span.trimLastLineBottom), 0, empty.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val t = StaticLayout.Builder.obtain(empty, 0, empty.length, p, Int.MAX_VALUE).setIncludePad(includePad).setUseLineSpacingFromFallbacks(true).build()
            extra = t.getLineBottom(0) - (l.getLineBottom(n - 1) - l.getLineTop(n - 1))
        }
        // TextLayout's left and right padding: an ellipsized last line that Android placed outside the width.
        val pad = if (n > 0) l.getEllipsizedLeftPadding(n - 1, p) + l.getEllipsizedRightPadding(n - 1, p) else 0f
        if (top != 0) tops.put(nextText, top)
        if (n < l.lineCount) cuts.put(nextText, l.getLineBottom(n - 1))
        var max = 0f
        val shown = placeholderSpans(l)
        // More lines than the shared buffer holds go to an array of their own, which Swift asks for in pieces (`measuredPart`).
        val need = 3 + n * 8 + 1 + shown.size * 5
        val out = if (need <= words.capacity()) words else java.nio.IntBuffer.allocate(need)
        out.put(0, n); out.put(2, if (n < l.lineCount || n > 0 && l.getEllipsisCount(n - 1) > 0) 1 else 0)
        for (i in 0 until n) {
            val o = 3 + i * 8; val lw = l.getLineWidth(i); max = maxOf(max, lw)
            out.put(o, (l.getLineLeft(i) + if (i == n - 1) pad else 0f).toRawBits()); out.put(o + 1, lw.toRawBits()); out.put(o + 2, (if (single != null) 0f else (l.getLineTop(i) + if (i == 0) 0 else top).toFloat()).toRawBits())
            out.put(o + 3, (l.getLineBaseline(i) + top).toFloat().toRawBits()); out.put(o + 4, (single?.second ?: (l.getLineBottom(i) + top + if (i == n - 1) (span?.bottomPadding ?: 0) + extra else 0)).toFloat().toRawBits())
            out.put(o + 5, l.getLineStart(i)); out.put(o + 6, l.getLineEnd(i))
            out.put(o + 7, (if (l.getEllipsisCount(i) > 0) 1 else 0) or (if (l.getParagraphDirection(i) < 0) 2 else 0))
        }
        placeholders(l, n, top, 3 + n * 8, shown, out)
        // As wide as Compose makes it: text that had to wrap, or was cut, takes the width it was given.
        if (whole) max = l.width.toFloat() else if (width >= 0 && n > 0) {
            val wrapped = (0 until l.lineCount - 1).any { val e = l.getLineEnd(it); e > 0 && s[e - 1] != '\n' }
            if (wrapped) max = l.width.toFloat() else if (l.getEllipsisCount(n - 1) > 0) max = minOf(l.width.toFloat(), ceil(Layout.getDesiredWidth(s, p)))
        }
        if (!whole && spaced(s, p) > 0 && max > 0f) { max = ceil(max) + 1; if (width >= 0) max = minOf(max, width.toFloat()) }
        out.put(1, max.toRawBits())
        long = null
        if (out !== words) { long = out.array(); words.put(2, 2); words.put(3, need) }
        // A span's gradient spans the whole paragraph (ShaderBrushSpan.size).
        if (s is Spanned && n > 0) for (b in s.getSpans(0, s.length, ShaderBrushSpan::class.java)) b.setSize(l.width.toFloat(), l.getLineBottom(n - 1).toFloat())
        layouts.put(nextText, l)
        return nextText++
    }
    private var includePad = false
    private fun topRatio(look: Int) = (look shr 12 and 0x3fff).let { if (it == 0) -1f else (it - 1) / 10000f }
    /**
     * AndroidParagraph.calculateLineHeight, for text that is one line for sure (bit 128 of [look]): where the text starts in its
     * line and how high the line is.
     */
    private fun oneLine(l: Layout, look: Int, lineHeight: Float, size: Float, p: TextPaint, e: Extra): Pair<Int, Int>? {
        if (look and 128 == 0 || lineHeight == 0f) return null
        val height = if (p.textSize == size) lineHeight else lineHeight / size * p.textSize
        val diff = height - l.height
        val mode = e[9]
        val trimTop = look and 1 != 0
        val trimBottom = look and 2 != 0 && !(l.lineCount > 1 || l.getEllipsisCount(0) > 0)
        val topRatio = topRatio(look)
        val ascentRatio = if (topRatio != -1f) topRatio else if (l.height != 0) abs(l.getLineAscent(0)) / l.height.toFloat() else 0.5f
        val ceiled = ceil(diff)
        val below = if (diff <= 0) ceil(ceiled * ascentRatio) else ceil(ceiled * (1f - ascentRatio))
        return when {
            (trimTop && trimBottom && mode != 2) || (mode == 1 && diff <= 0) || (mode != 2 && diff < 0) -> 0 to l.height
            diff < 0 -> {
                val above = if (trimTop) ceiled - below else 0f
                val under = if (l.getEllipsisCount(0) == 0 && look and 2 == 0) 0f else below
                above.toInt() to (l.height + above + under).toInt()
            }
            else -> {
                val above = if (trimTop) 0f else ceiled - below
                above.toInt() to (l.height + above + if (trimBottom) 0f else below).toInt()
            }
        }
    }
    private fun placeholderSpans(l: Layout): List<PlaceholderSpan> {
        val s = l.text as? Spanned ?: return emptyList()
        return s.getSpans(0, s.length, PlaceholderSpan::class.java).sortedBy { s.getSpanStart(it) }
    }
    /** What [keep] found for a text too long for [words]. */
    private var long: IntArray? = null
    /** The part of it from [from] on, as much as fits, left in [words]. */
    @JvmStatic fun measuredPart(from: Int) {
        val all = long ?: return
        val count = minOf(words.capacity(), all.size - from)
        for (i in 0 until count) words.put(i, all[from + i])
        if (from + count >= all.size) long = null
    }
    /** AndroidParagraph.placeholderRects, left in [out] from [at]: how many, then (shown, left, top, right, bottom) each. */
    private fun placeholders(l: Layout, lines: Int, top: Int, at: Int, all: List<PlaceholderSpan>, out: java.nio.IntBuffer) {
        val s = l.text as? Spanned
        out.put(at, all.size)
        for (i in all.indices) {
            val span = all[i]; val o = at + 1 + i * 5
            val start = s!!.getSpanStart(span); val end = s.getSpanEnd(span)
            val line = l.getLineForOffset(start)
            val cut = line >= lines || l.getEllipsisCount(line) > 0 && end > l.getLineStart(line) + l.getEllipsisStart(line) || end > l.getLineEnd(line)
            out.put(o, if (cut) 0 else 1)
            if (cut) continue
            val ltrLine = l.getParagraphDirection(line) == Layout.DIR_LEFT_TO_RIGHT
            val rtlChar = l.isRtlCharAt(start)
            val x = if (ltrLine != rtlChar) l.getPrimaryHorizontal(start) else l.getSecondaryHorizontal(start)
            val left = if (rtlChar) x - span.widthPx else x
            val lineTop = l.getLineTop(line) + if (line == 0) 0 else top
            val lineBottom = l.getLineBottom(line) + top
            val baseline = l.getLineBaseline(line) + top
            val m = span.fontMetrics
            val y: Int = when (span.verticalAlign) {
                PlaceholderSpan.ALIGN_ABOVE_BASELINE -> baseline - span.heightPx
                PlaceholderSpan.ALIGN_TOP -> lineTop
                PlaceholderSpan.ALIGN_BOTTOM -> lineBottom - span.heightPx
                PlaceholderSpan.ALIGN_CENTER -> (lineTop + lineBottom - span.heightPx) / 2
                PlaceholderSpan.ALIGN_TEXT_TOP -> m.ascent + baseline
                PlaceholderSpan.ALIGN_TEXT_BOTTOM -> m.descent + baseline - span.heightPx
                else -> (m.ascent + m.descent - span.heightPx) / 2 + baseline
            }
            out.put(o + 1, left.toRawBits()); out.put(o + 2, y.toFloat().toRawBits())
            out.put(o + 3, (left + span.widthPx).toRawBits()); out.put(o + 4, (y + span.heightPx).toFloat().toRawBits())
        }
    }
}
