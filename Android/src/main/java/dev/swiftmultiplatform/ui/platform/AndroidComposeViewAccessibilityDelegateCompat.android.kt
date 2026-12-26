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
// Modified for SwiftMultiplatform: reads the semantics tree Swift writes (droid/SemanticsSnapshot.swift), uses the framework
// classes instead of androidx.core, and covers SemanticsOwner.kt, SemanticsSort.kt and CollectionInfo.android.kt too.
package dev.swiftmultiplatform

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

private const val InvalidId = Int.MIN_VALUE
private const val Undefined = -1
private const val ClassName = "android.view.View"
private const val ContentDescriptionFakeNodeIdOffset = 2_000_000_000
private const val RoleFakeNodeIdOffset = 1_000_000_000
private const val SendRecurringAccessibilityEventsIntervalMillis = 100L
private const val AccessibilitySliderStepsCount = 20
private const val TextTraversedEventTimeoutMillis = 1000L
private const val ParcelSafeTextLength = 100000
private const val ExtraDataTestTagKey = "androidx.compose.ui.semantics.testTag"
private const val ExtraDataIdKey = "androidx.compose.ui.semantics.id"
private const val ExtraDataShapeTypeKey = "androidx.compose.ui.semantics.shapeType"
private const val ExtraDataShapeRectKey = "androidx.compose.ui.semantics.shapeRect"
private const val ExtraDataShapeRectCornersKey = "androidx.compose.ui.semantics.shapeCorners"
private const val ExtraDataShapeRegionKey = "androidx.compose.ui.semantics.shapeRegion"
private const val ExtraDataTraversalBeforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
private const val ExtraDataTraversalAfterKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALAFTER_VAL"

/** A custom property with an accessibility extra key: 0 text, 1 whole, 2 fraction, 3 yes or no. */
internal class Extra(val key: String, val kind: Int, val value: String)
/** One SpanStyle of a text, as AnnotatedString.toAccessibilitySpannableString reads it. */
internal class TextLook(val start: Int, val end: Int, val color: Int?, val background: Int?, val weight: Int, val italic: Int, val size: Float, val decoration: Int, val locale: String?, val family: String?)

internal enum class Role { Button, Checkbox, Switch, RadioButton, Tab, Image, DropdownList, ValuePicker, Carousel }
/** Same numbers as SemanticsBit in Swift. */
private const val Click = 1; private const val LongClick = 2; private const val Expand = 4; private const val Collapse = 8; private const val Dismiss = 16
private const val ImeEnter = 1024; private const val Copy = 2048; private const val Cut = 4096; private const val Paste = 8192
private const val FillData = 262144
private const val PageUp = 16384; private const val PageDown = 32768; private const val PageLeft = 65536; private const val PageRight = 131072
private const val SetText = 32; private const val SetProgress = 64; private const val ScrollBy = 128; private const val SetSelection = 256; private const val RequestFocus = 512

/** Compose's labels, translated (swiftmultiplatform_strings.xml). */
private object Strings {
    private fun of(name: String, english: String) = dev.swiftmultiplatform.Bridge.string(name) ?: english
    val on get() = of("state_on", "On"); val off get() = of("state_off", "Off"); val indeterminate get() = of("indeterminate", "Partially checked")
    val selected get() = of("selected", "Selected"); val notSelected get() = of("not_selected", "Not selected")
    val inProgress get() = of("in_progress", "In progress"); val tab get() = of("tab", "Tab"); val switchRole get() = of("switch_role", "Switch"); val empty get() = of("state_empty", "Empty")
    fun percent(n: Int) = String.format(of("template_percent", "%1\$d percent."), n)
}

internal data class AxisRange(val value: Float, val maxValue: Float, val reverseScrolling: Boolean) {
    fun canScrollForward() = value < maxValue && !reverseScrolling || value > 0f && reverseScrolling
    fun canScrollBackward() = value > 0f && !reverseScrolling || value < maxValue && reverseScrolling
    fun canScroll(amount: Float) = amount < 0 && value > 0 || amount > 0 && value < maxValue
}
internal data class Progress(val current: Float, val start: Float, val end: Float, val steps: Int) { val indeterminate get() = start == 0f && end == 0f }

/** A link in a text: a URL, or one that Swift handles. */
internal data class Link(val start: Int, val end: Int, val url: String?)
internal data class Speech(val start: Int, val end: Int, val verbatim: String)

/** SemanticsNode of the unmerged tree. */
internal class Node(val id: Int, var parent: Node?) {
    /** IsShowingTextSubstitution: -1 no substitution, 0 the text itself, 1 the substitution. */
    var substitution = -1
    var isFake = false; var order = 0; var placeOrder = 0
    var merging = false; var clearing = false; var hasShape = false; var heading = false; var disabled = false; var password = false
    var hidden = false; var selectableGroup = false; var important = false
    /** The semantics bounds: touch area cut by ancestors, the same uncut, the visible part, and the whole. Pixels in the host. */
    val touch = Rect(); val unclipped = Rect(); val visible = Rect(); val whole = Rect()
    var role: Role? = null; var toggle = -1; var selected = -1; var focused = -1; var live = 0; var traversalIndex = 0f; var isTraversalGroup = false
    var progress: Progress? = null; var collection: IntArray? = null; var item: IntArray? = null
    var horizontal: AxisRange? = null; var vertical: AxisRange? = null; var viewport = -1f
    var selectionStart = -1; var selectionEnd = -1; var layout = -1; var nativeView = -1
    var contentDescription: String? = null; var text: String? = null; var stateDescription: String? = null; var paneTitle: String? = null
    var testTag: String? = null; var error: String? = null; var editableText: String? = null
    var testTagAsResourceId = false; var accessibilityClassName: String? = null
    var contentHints: String? = null; var dataType = -1; var fillText: String? = null
    var links: List<Link> = emptyList()
    var speech: List<Speech> = emptyList(); var textChange = 0; var outlined = false; var credential = false
    var hintText: String? = null; var maxTextLength = -1; var textX = 0; var textY = 0; var fillKind = 1
    var editable = false; var textEntryKey = false; var passwordShown = false; var sensitive = false; var notSensitive = false; var rtl = false
    var extras: List<Extra> = emptyList(); var looks: List<TextLook> = emptyList()
    var textColor: Int? = null; var linkColor: Int? = null; var backgroundColor: Int? = null
    /** IsSensitiveData of the merged configuration. */
    val obfuscated: Boolean get() = password && !passwordShown
    val sensitiveData: Boolean get() = sensitive || merging && !clearing && children.any { !it.isFake && !it.merging && it.sensitiveData }
    var actions = 0; val labels = SparseArray<String>(); var customActions: List<String> = emptyList()
    var children: List<Node> = emptyList()

    fun has(action: Int) = actions and action != 0
    val enabled get() = !disabled
    val isImportant get() = !hidden && (merging || important)
    val infoText get() = editableText ?: text
    /** What the text actions move through. */
    val iterableText get() = contentDescription ?: editableText ?: text
    val hasTextLayout get() = layout >= 0
    val hasMergingParent: Boolean get() { var p = parent; while (p != null) { if (p.merging) return true; p = p.parent }; return false }
    val isUnmergedLeafNode get() = !isFake && children.isEmpty() && !hasMergingParent
    val isCheckable get() = toggle >= 0 || selected >= 0 && role != Role.Tab
    val stateText: String? get() {
        var s = stateDescription
        if (s == null) s = when (toggle) { 1 -> if (role == Role.Switch) Strings.on else null; 0 -> if (role == Role.Switch) Strings.off else null; 2 -> Strings.indeterminate; else -> null }
        if (s == null && selected >= 0 && role != Role.Tab) s = if (selected == 1) Strings.selected else Strings.notSelected
        progress?.let {
            if (s == null) s = if (it.indeterminate) Strings.inProgress else {
                val p = (if (it.end - it.start == 0f) 0f else (it.current - it.start) / (it.end - it.start)).coerceIn(0f, 1f)
                Strings.percent(when (p) { 0f -> 0; 1f -> 100; else -> (p * 100).roundToInt().coerceIn(1, 99) })
            }
        }
        if (editableText != null) s = if (contentDescription.isNullOrEmpty() && editableText.isNullOrEmpty() && !anyText(this)) Strings.empty else null
        return s
    }
    private fun anyText(n: Node): Boolean = !n.text.isNullOrEmpty() || !n.hintText.isNullOrEmpty() || n.children.any { !it.merging && (!it.contentDescription.isNullOrEmpty() || anyText(it)) }
    val isScreenReaderFocusable: Boolean get() = when {
        hidden -> false
        merging -> true
        else -> (contentDescription != null || infoText != null || stateText != null || isCheckable) && isUnmergedLeafNode
    }
    val excludeLineAndPage: Boolean get() {
        if (editableText != null && focused != 1) return true
        var p = parent; while (p != null && !(p.merging && p.editableText != null)) p = p.parent
        return p != null && p.focused != 1
    }
    /** Everything that is compared by value when deciding whether something changed. */
    fun rest(): List<Any?> = listOf(merging, clearing, heading, disabled, password, hidden, selectableGroup, role, live, traversalIndex, isTraversalGroup,
        collection?.toList(), item?.toList(), testTag, text, focused < 0, actions, (0 until labels.size()).map { labels.valueAt(it) }, customActions.toSet(), error == null, stateDescription == null, accessibilityClassName, links,
        hintText, maxTextLength, editable, textEntryKey, sensitive, extras.map { it.key to it.value })
}

internal fun legacyClassName(r: Role) = when (r) {
    Role.Button -> "android.widget.Button"; Role.Checkbox -> "android.widget.CheckBox"; Role.RadioButton -> "android.widget.RadioButton"
    Role.Image -> "android.widget.ImageView"; Role.DropdownList -> "android.widget.Spinner"; Role.ValuePicker -> "android.widget.NumberPicker"
    else -> null
}

/** [owner]: the view the nodes are told of by: the ComposeView, or the window of a popup or dialog, whose node is [top]. */
internal class AndroidComposeViewAccessibilityDelegateCompat(private val view: ComposeView, private val owner: android.view.View = view, var top: Int = 0) : AccessibilityNodeProvider() {
    internal val manager = view.context.getSystemService(AccessibilityManager::class.java)
    private var services: List<AccessibilityServiceInfo>? = null
    private val enabledServices get() = services ?: manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).also { services = it }
    /** A real service is on. UiAutomation doesn't count: it isn't in the list. Looking at the tree works without this. */
    val isEnabled get() = forceServicesForTesting || manager.isEnabled && enabledServices.isNotEmpty()
    var forceServicesForTesting = false
    private val stateListener = AccessibilityManager.AccessibilityStateChangeListener { services = null; view.accessibilityChanged(); if (it) owner.invalidate() }
    private val touchListener = AccessibilityManager.TouchExplorationStateChangeListener { services = null; view.accessibilityChanged() }
    /** Android 13 also says when one service takes another's place; the object is made only there. */
    private val servicesListener: Any? = if (android.os.Build.VERSION.SDK_INT >= 33) AccessibilityManager.AccessibilityServicesStateChangeListener { services = null; view.accessibilityChanged() } else null
    init {
        owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { services = null; manager.addAccessibilityStateChangeListener(stateListener); manager.addTouchExplorationStateChangeListener(touchListener)
                if (android.os.Build.VERSION.SDK_INT >= 33) manager.addAccessibilityServicesStateChangeListener(servicesListener as AccessibilityManager.AccessibilityServicesStateChangeListener)
            }
            override fun onViewDetachedFromWindow(v: View) {
                owner.removeCallbacks(checker); checking = false
                manager.removeAccessibilityStateChangeListener(stateListener); manager.removeTouchExplorationStateChangeListener(touchListener)
                if (android.os.Build.VERSION.SDK_INT >= 33) manager.removeAccessibilityServicesStateChangeListener(servicesListener as AccessibilityManager.AccessibilityServicesStateChangeListener)
            }
        })
    }
    private val isTouchExplorationEnabled get() = forceServicesForTesting || manager.isEnabled && manager.isTouchExplorationEnabled

    private var root: Node? = null
    private var stale = true
    private var current = SparseArray<Pair<Node, Rect>>(); private var previous = SparseArray<Pair<Node, Rect>>(); private var previousRoot: Node? = null
    private val before = HashMap<Int, Int>(); private val after = HashMap<Int, Int>()
    private var accessibilityFocused = InvalidId; private var hovered = InvalidId
    private var cursor = Undefined; private var previousTraversed = InvalidId
    private class Traversed(val node: Int, val action: Int, val granularity: Int, val from: Int, val to: Int, val time: Long)
    private var pendingTraversed: Traversed? = null
    private var checking = false
    private val panes = HashSet<Int>()

    /** Called after every frame. Does nothing but set a flag unless a service is running. */
    fun onFrame() {
        stale = true
        if (!isEnabled) return
        val version = view.mine { Bridge.semanticsVersion() }
        val changed = version != semanticsSeen; semanticsSeen = version
        // onSemanticsChange checks on the next turn of the looper, also in place of a check that waits.
        if (checking && !changed) return
        if (checking) owner.removeCallbacks(checker)
        checking = true
        // boundsUpdatesEventLoop: layout alone is told of at once after a quiet time, then at most once in the interval.
        owner.postDelayed(checker, if (changed) 0L else max(0L, lastCheck + SendRecurringAccessibilityEventsIntervalMillis - SystemClock.uptimeMillis()))
    }
    private var lastCheck = 0L
    private var semanticsSeen = 0
    private val checker = Runnable { checking = false; lastCheck = SystemClock.uptimeMillis(); if (isEnabled) checkForSemanticsChanges() }

    // region The tree

    private fun update() {
        if (!stale && root != null) return
        stale = false
        val w = view.readSemantics() ?: return
        root = Parser(w).read(top, if (owner === view) view.windowNodes else emptyList())
        spreadHidden(root!!, false)
        current = uncovered(root!!)
        // Sorted only for a service, as Compose's: a parent view asks canScroll on touch moves.
        if (isEnabled) setTraversalValues() else { before.clear(); after.clear() }
    }

    /** What is under a merging node that is hidden is hidden too (getAllUncoveredSemanticsNodesToIntObjectMap). */
    private fun spreadHidden(n: Node, inHidden: Boolean) {
        val hide = inHidden || n.merging && n.hidden
        if (inHidden) n.hidden = true
        for (c in n.children) spreadHidden(c, hide)
    }

    private class Parser(private val w: java.nio.IntBuffer) {
        private var i = 0; private val end = w.limit(); private val all = HashMap<Int, Node>()
        private val kids = HashMap<Int, ArrayList<Node>>()
        private fun n() = w.get(i++)
        private fun f() = Float.fromBits(w.get(i++))
        private fun b() = w.get(i++) != 0
        private fun s(): String? { val c = n(); if (c < 0) return null; val a = CharArray(c) { w.get(i + it).toChar() }; i += c; return String(a) }
        private fun r(o: Rect) { o.set(n(), n(), n(), n()) }
        private fun axis(): AxisRange? { val has = b(); val a = AxisRange(f(), f(), b()); return if (has) a else null }
        /** [top]: only that node and what is in it, as the root; [apart]: nodes that are told of elsewhere. */
        fun read(top: Int, apart: List<Int>): Node {
            var root: Node? = null; var k = 0
            while (i < end) { val x = node(); x.order = k++; if (x.parent == null) root = x }
            for (id in apart) all[id]?.let { x -> x.parent?.let { kids[it.id]?.remove(x) } }
            all[top]?.let { x -> x.parent = null; root = x }
            for (x in all.values) x.children = withFakes(x, kids[x.id] ?: emptyList())
            return root!!
        }
        private fun node(): Node {
            val id = n(); val x = Node(id, all[n()]); all[id] = x; x.parent?.let { kids.getOrPut(it.id) { ArrayList() } += x }
            val f = n(); fun bit(v: Int) = f and v != 0
            x.merging = bit(1); x.clearing = bit(2); x.hasShape = bit(4); x.heading = bit(8); x.disabled = bit(16); x.password = bit(32); x.hidden = bit(64); x.selectableGroup = bit(128); x.important = bit(256); x.testTagAsResourceId = bit(512)
            x.editable = bit(1024); x.textEntryKey = bit(2048); x.passwordShown = bit(4096); x.sensitive = bit(8192); x.rtl = bit(16384); x.notSensitive = bit(32768); x.outlined = bit(65536); x.credential = bit(131072)
            r(x.touch); r(x.unclipped); r(x.visible); r(x.whole)
            x.role = n().let { if (it < 0) null else Role.entries[it] }; x.toggle = n(); x.selected = n(); x.focused = n(); x.live = n(); x.traversalIndex = f(); x.isTraversalGroup = b()
            val hasProgress = b(); val p = Progress(f(), f(), f(), n()); if (hasProgress) x.progress = p
            val hasCollection = b(); val c = intArrayOf(n(), n()); if (hasCollection) x.collection = c
            val hasItem = b(); val it = intArrayOf(n(), n(), n(), n()); if (hasItem) x.item = it
            x.placeOrder = n(); x.textChange = n(); x.substitution = n()
            x.horizontal = axis(); x.vertical = axis(); x.viewport = f(); x.selectionStart = n(); x.selectionEnd = n(); x.layout = n(); x.nativeView = n()
            x.contentDescription = s(); x.text = s(); x.stateDescription = s(); x.paneTitle = s(); x.testTag = s(); x.error = s(); x.editableText = s(); x.accessibilityClassName = s(); x.contentHints = s(); x.dataType = n(); x.fillText = s(); x.fillKind = n()
            x.hintText = s(); x.maxTextLength = n(); x.textX = n(); x.textY = n()
            x.extras = List(n()) { Extra(s() ?: "", n(), s() ?: "") }
            fun color(): Int? { val has = n() != 0; val v = n(); return if (has) v else null }
            x.textColor = color(); x.linkColor = color(); x.backgroundColor = color()
            x.looks = List(n()) { TextLook(n(), n(), color(), color(), n(), n(), f(), n(), s(), s()) }
            x.speech = List(n()) { Speech(n(), n(), s() ?: "") }
            x.actions = n(); for (k in 0 until 19) if (x.actions and (1 shl k) != 0) s()?.let { l -> x.labels.put(1 shl k, l) }
            x.customActions = List(n()) { s() ?: "" }
            x.links = List(n()) { Link(n(), n(), s()) }
            return x
        }
        /** SemanticsNode.emitFakeNodes: the role, and the description, of a merging node become children of their own. */
        private fun withFakes(x: Node, real: List<Node>): List<Node> {
            if (real.isEmpty() || !x.merging) return real
            val out = ArrayList(real)
            x.role?.let { r -> out += Node(x.id + RoleFakeNodeIdOffset, x).apply { isFake = true; role = r; important = true; order = x.order } }
            x.contentDescription?.let { d -> out.add(0, Node(x.id + ContentDescriptionFakeNodeIdOffset, x).apply { isFake = true; contentDescription = d; important = true; order = x.order }) }
            return out
        }
    }

    private fun virtualId(n: Node) = if (n.parent == null) HOST_VIEW_ID else n.id

    /** getAllUncoveredSemanticsNodesToIntObjectMap: front to back, leaving out what others cover. */
    private fun uncovered(root: Node): SparseArray<Pair<Node, Rect>> {
        val nodes = SparseArray<Pair<Node, Rect>>()
        fun fake(n: Node) { nodes.put(n.id, n to Rect(n.parent!!.visible)) }
        fun partly(n: Node, region: Region, space: Region) {
            if (n.isFake || space.isEmpty) { if (n.isFake) fake(n); return }
            val b = if (n.touch.isEmpty) n.unclipped else n.touch
            region.set(b)
            if (region.op(space, Region.Op.INTERSECT)) {
                nodes.put(n.id, n to region.bounds)
                for (c in n.children.asReversed()) partly(c, region, space)
                if (n.isImportant) space.op(b, Region.Op.DIFFERENCE)
            }
        }
        fun visit(n: Node, region: Region, space: Region) {
            if (space.isEmpty && n !== root) return
            region.set(n.touch)
            if (!n.isFake && region.op(space, Region.Op.INTERSECT)) {
                nodes.put(virtualId(n), n to region.bounds)
                if (n.merging && partlyOffscreen(n)) {
                    val own = Region(n.unclipped)
                    for (c in n.children.asReversed()) partly(c, Region(), own)
                } else for (c in n.children.asReversed()) visit(c, region, space)
                if (n.isImportant) space.op(n.touch, Region.Op.DIFFERENCE)
            } else if (n.isFake) fake(n) else if (n === root) nodes.put(HOST_VIEW_ID, n to region.bounds)
        }
        visit(root, Region(), Region(root.visible))
        return nodes
    }
    private fun partlyOffscreen(n: Node): Boolean {
        var p = n.parent; while (p != null && p.vertical == null && p.horizontal == null) p = p.parent
        return p != null && !p.whole.contains(n.whole)
    }

    // Traversal order (SemanticsSort.kt).
    private fun setTraversalValues() {
        before.clear(); after.clear()
        val r = root ?: return
        val order = sorted(listOf(r), r.rtl)
        for (i in 1..order.lastIndex) { before[virtualId(order[i - 1])] = order[i].id; after[order[i].id] = virtualId(order[i - 1]) }
    }
    private fun sorted(list: List<Node>, rtl: Boolean): List<Node> {
        val inContainers = HashMap<Node, List<Node>>(); val geometry = ArrayList<Node>()
        fun search(n: Node) {
            if ((n.isTraversalGroup || n.isScreenReaderFocusable) && current.indexOfKey(virtualId(n)) >= 0) geometry += n
            if (n.isTraversalGroup) inContainers[n] = sorted(realChildren(n), n.rtl) else realChildren(n).forEach(::search)
        }
        list.forEach(::search)
        class Row(var top: Int, var bottom: Int, val nodes: MutableList<Node>)
        val rows = ArrayList<Row>()
        for (n in geometry) {
            val t = n.visible.top; val b = n.visible.bottom
            val row = if (t >= b) null else rows.firstOrNull { it.top < it.bottom && max(t, it.top) < min(b, it.bottom) }
            if (row != null) { row.top = max(row.top, t); row.bottom = min(row.bottom, b); row.nodes += n } else rows += Row(t, b, mutableListOf(n))
        }
        rows.sortWith(compareBy({ it.top }, { it.bottom }))
        val across = compareBy<Node>({ if (rtl) -it.visible.right else it.visible.left }, { it.visible.top }, { it.visible.bottom }, { if (rtl) -it.visible.left else it.visible.right }, { it.order })
        val out = ArrayList<Node>()
        for (r in rows) { r.nodes.sortWith(across); out += r.nodes }
        out.sortBy { it.traversalIndex }
        var i = 0
        while (i < out.size) {
            val inner = inContainers[out[i]]
            if (inner == null) { i++; continue }
            if (out[i].isScreenReaderFocusable) i++ else out.removeAt(i)
            out.addAll(i, inner); i += inner.size
        }
        return out
    }
    private fun realChildren(n: Node) = if (n.children.any { it.isFake }) n.children.filter { !it.isFake } else n.children
    // endregion

    // region Autofill (PopulateViewStructure.android.kt)

    private fun related(n: Node) = n.has(FillData) || n.contentHints != null || n.dataType >= 0 || n.credential

    fun populateViewStructure(root: android.view.ViewStructure) {
        stale = true; update()
        val tree = this.root ?: return
        // A popup's or dialog's window: its own id, and places seen from its corner.
        val window = owner as? dev.swiftmultiplatform.ui.window.PopupLayout
        val dx = window?.entry?.x ?: 0; val dy = window?.entry?.y ?: 0
        val rootId = owner.autofillId
        fun text(n: Node, out: StringBuilder) { n.text?.let { out.append(it).append('\n') }; n.children.forEach { if (!it.isFake && !it.merging) text(it, out) } }
        fun fill(s: android.view.ViewStructure, n: Node) {
            val id = virtualId(n)
            s.setAutofillId(rootId, id); s.setId(id, view.context.packageName, null, null)
            n.contentDescription?.let { s.setContentDescription(it) }
            if (n.focused >= 0) { s.setFocusable(true); s.setFocused(n.focused == 1) }
            if (n.has(Click)) s.setClickable(true)
            if (n.has(LongClick)) s.setLongClickable(true)
            if (n.disabled) s.setEnabled(false)
            val type = if (n.dataType >= 0) n.dataType else if (n.has(SetText)) View.AUTOFILL_TYPE_TEXT else if (n.toggle >= 0) View.AUTOFILL_TYPE_TOGGLE else -1
            if (type >= 0) s.setAutofillType(type)
            // SemanticsPropertiesAndroid.CredentialRequest: the Credential Manager answers with the field's suggestions.
            if (Build.VERSION.SDK_INT >= 35 && n.credential) view.mine { Bridge.credentialRequest(n.id) }?.let {
                @Suppress("UNCHECKED_CAST")
                s.setPendingCredentialRequest(it[0] as android.credentials.GetCredentialRequest, it[1] as android.os.OutcomeReceiver<android.credentials.GetCredentialResponse, android.credentials.GetCredentialException>)
            }
            n.editableText?.let { s.setAutofillValue(android.view.autofill.AutofillValue.forText(dev.swiftmultiplatform.ui.autofill.trimToSafeLength(it))) }
            n.fillText?.let { s.setAutofillValue(when (n.fillKind) {
                2 -> android.view.autofill.AutofillValue.forToggle(it == "true"); 3 -> android.view.autofill.AutofillValue.forList(it.toInt())
                4 -> android.view.autofill.AutofillValue.forDate(it.toLong()); else -> android.view.autofill.AutofillValue.forText(it)
            }) }
            val hints = n.contentHints?.split('\n')
            hints?.let { s.setAutofillHints(it.toTypedArray()) }
            s.setDimens(n.whole.left - dx, n.whole.top - dy, 0, 0, n.whole.width(), n.whole.height())
            if (n.selected >= 0) s.setSelected(n.selected == 1)
            if (n.toggle >= 0) { s.setCheckable(true); s.setChecked(n.toggle == 1) }
            else if (n.selected >= 0 && n.role != Role.Tab) { s.setCheckable(true); s.setChecked(n.selected == 1) }
            val password = n.password || hints?.contains(View.AUTOFILL_HINT_PASSWORD) == true
            s.setDataIsSensitive(password || !n.notSensitive)
            s.setVisibility(if (n.hidden) View.INVISIBLE else View.VISIBLE)
            val t = StringBuilder().also { text(n, it) }
            if (t.isNotEmpty()) { s.setText(t); s.setClassName("android.widget.TextView") }
            if (n.children.none { !it.isFake }) n.role?.let { r -> legacyClassName(r)?.let { s.setClassName(it) } }
            if (n.has(SetText)) {
                s.setClassName("android.widget.EditText")
                if (n.maxTextLength >= 0) s.setMaxTextLength(n.maxTextLength)
                if (password) s.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
            }
        }
        fun children(n: Node, parent: android.view.ViewStructure) {
            for (c in n.children) {
                if (c.isFake) continue
                if (!related(c)) { children(c, parent); continue }
                val child = parent.newChild(parent.addChildCount(1))
                fill(child, c); children(c, child)
            }
        }
        children(tree, root)
    }
    // endregion

    /** The uncovered nodes in tree order with their parents, for content capture. */
    fun captureNodes(): List<Pair<Node, Node?>> {
        update()
        val out = ArrayList<Pair<Node, Node?>>()
        fun visit(n: Node, parent: Node?) {
            val shown = !n.isFake && current.indexOfKey(virtualId(n)) >= 0
            if (shown) out += n to parent
            for (c in n.children) visit(c, if (shown) n else parent)
        }
        root?.let { visit(it, null) }
        return out
    }

    // region AccessibilityNodeProvider

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        update()
        val (node, bounds) = current[virtualViewId] ?: return null
        if (node.sensitiveData && !isRequestFromTool) return null
        val info = AccessibilityNodeInfo.obtain()
        if (virtualViewId == HOST_VIEW_ID) info.setParent(owner.parentForAccessibility as? View) else info.setParent(owner, virtualId(node.parent!!))
        info.setSource(owner, virtualViewId)
        info.setBoundsInScreen(Rect().also { toScreen(RectF(bounds)).round(it) })
        if (Build.VERSION.SDK_INT >= 34) info.isAccessibilityDataSensitive = node.sensitiveData
        populate(virtualViewId, info, node)
        return info
    }
    private val at = IntArray(2)
    /** AndroidComposeView.localToScreen: a scaled or turned view, or parent, moves and sizes what is in it. */
    private fun toScreen(r: RectF): RectF {
        var v: View? = view; var transformed = false
        while (v != null && !transformed) { transformed = !v.matrix.isIdentity; v = v.parent as? View }
        if (transformed) android.graphics.Matrix().also { if (Build.VERSION.SDK_INT >= 29) view.transformMatrixToGlobal(it) else transformMatrixToScreen(view, it) }.mapRect(r)
        else { view.getLocationOnScreen(at); r.offset(at[0].toFloat(), at[1].toFloat()) }
        return r
    }
    /** AndroidComposeView's CalculateMatrixToWindowApi21, to the screen. */
    private fun transformMatrixToScreen(v: View, m: android.graphics.Matrix) {
        val parent = v.parent
        if (parent is View) {
            transformMatrixToScreen(parent, m)
            m.preTranslate(-parent.scrollX.toFloat(), -parent.scrollY.toFloat()); m.preTranslate(v.left.toFloat(), v.top.toFloat())
        } else { v.getLocationOnScreen(at); m.preTranslate(at[0].toFloat(), at[1].toFloat()) }
        if (!v.matrix.isIdentity) m.preConcat(v.matrix)
    }
    private val isRequestFromTool get() = Build.VERSION.SDK_INT < 34 || manager.isRequestFromAccessibilityTool

    /** AndroidComposeViewAccessibilityDelegateCompat.canScroll, at where the finger went down. */
    fun canScroll(vertical: Boolean, direction: Int, x: Float, y: Float): Boolean {
        if (android.os.Looper.getMainLooper().thread != Thread.currentThread()) return false
        update()
        for (i in 0 until current.size()) {
            val (n, b) = current.valueAt(i)
            if (!b.contains(x.toInt(), y.toInt())) continue
            val range = (if (vertical) n.vertical else n.horizontal) ?: continue
            var d = if (range.reverseScrolling) -direction else direction
            if (direction == 0 && range.reverseScrolling) d = -1
            if (if (d < 0) range.value > 0 else range.value < range.maxValue) return true
        }
        return false
    }

    private fun AccessibilityNodeInfo.add(id: Int, label: String?) = addAction(AccessibilityAction(id, label))

    private fun populate(id: Int, info: AccessibilityNodeInfo, n: Node) {
        info.className = ClassName
        if (n.editableText != null) info.className = "android.widget.EditText"
        if (n.text != null) info.className = "android.widget.TextView"
        val role = n.role
        if (role != null && (n.isFake || n.children.isEmpty())) when (role) {
            Role.Tab -> info.extras.putCharSequence("AccessibilityNodeInfo.roleDescription", Strings.tab)
            Role.Switch -> info.extras.putCharSequence("AccessibilityNodeInfo.roleDescription", Strings.switchRole)
            else -> if (role != Role.Image || n.isUnmergedLeafNode || n.merging) info.className = when (role) {
                Role.Button -> "android.widget.Button"; Role.Checkbox -> "android.widget.CheckBox"; Role.RadioButton -> "android.widget.RadioButton"
                Role.Image -> "android.widget.ImageView"; Role.DropdownList -> "android.widget.Spinner"; Role.ValuePicker -> "android.widget.NumberPicker"
                else -> ClassName
            }
        }
        info.packageName = view.context.packageName
        info.isImportantForAccessibility = n.isImportant
        var order = 0
        // getSortedChildren: a merging traversal group gives them in their own order.
        val kids = if (n.isTraversalGroup && n.merging && n.children.size > 1) n.children.sortedBy { it.traversalIndex } else n.children
        for (c in kids) if (current.indexOfKey(c.id) >= 0) {
            val holder = if (c.nativeView >= 0) view.holders[c.nativeView] else null
            if (holder != null) info.addChild(holder) else if (isRequestFromTool || !c.sensitiveData) info.addChild(owner, c.id)
            drawingOrder[c.id] = order++
        }
        if (id == accessibilityFocused) { info.isAccessibilityFocused = true; info.addAction(AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS) }
        else info.addAction(AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        info.text = linked(n)
        if (n.testTagAsResourceId) info.viewIdResourceName = n.testTag
        n.error?.let { info.isContentInvalid = true; info.error = it }
        if (Build.VERSION.SDK_INT >= 30) info.stateDescription = n.stateText
        else info.extras.putCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.STATE_DESCRIPTION_KEY", n.stateText)     // where TalkBack looks on Android 10
        info.isCheckable = n.isCheckable
        if (n.toggle >= 0) info.isChecked = n.toggle == 1
        if (n.selected >= 0) { if (role == Role.Tab) info.isSelected = n.selected == 1 else info.isChecked = n.selected == 1 }
        if (!n.merging || n.children.isEmpty()) info.contentDescription = n.contentDescription
        info.isHeading = n.heading
        if (id != HOST_VIEW_ID) drawingOrder[n.id]?.let { info.drawingOrder = it }
        info.isPassword = n.obfuscated; info.isEditable = n.editable; info.maxTextLength = n.maxTextLength; info.isEnabled = n.enabled
        n.hintText?.let { info.hintText = it }
        if (n.textEntryKey && Build.VERSION.SDK_INT >= 29) info.isTextEntryKey = true
        info.isFocusable = n.focused >= 0
        if (info.isFocusable) { info.isFocused = n.focused == 1; info.addAction(if (info.isFocused) AccessibilityAction.ACTION_CLEAR_FOCUS else AccessibilityAction.ACTION_FOCUS) }
        info.isVisibleToUser = !n.hidden && !(if (n.isFake) n.parent!! else n).touch.isEmpty
        info.liveRegion = n.live
        if (n.has(Click)) {
            info.isClickable = !((role == Role.Tab || role == Role.RadioButton) && n.selected == 1)
            if (n.enabled && info.isClickable) info.add(AccessibilityNodeInfo.ACTION_CLICK, n.labels[Click])
        }
        if (n.has(LongClick)) { info.isLongClickable = true; if (n.enabled) info.add(AccessibilityNodeInfo.ACTION_LONG_CLICK, n.labels[LongClick]) }
        if (n.has(Copy)) info.add(AccessibilityNodeInfo.ACTION_COPY, n.labels[Copy])
        if (n.enabled) {
            if (n.has(SetText)) info.add(AccessibilityNodeInfo.ACTION_SET_TEXT, n.labels[SetText])
            if (n.has(ImeEnter)) info.add(android.R.id.accessibilityActionImeEnter, n.labels[ImeEnter])
            if (n.has(Cut)) info.add(AccessibilityNodeInfo.ACTION_CUT, n.labels[Cut])
            if (n.has(Paste) && info.isFocused && view.context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClipDescription?.hasMimeType("text/*") == true)
                info.add(AccessibilityNodeInfo.ACTION_PASTE, n.labels[Paste])
        }
        if (!n.iterableText.isNullOrEmpty()) {
            info.setTextSelection(selectionStart(n), selectionEnd(n))
            info.add(AccessibilityNodeInfo.ACTION_SET_SELECTION, n.labels[SetSelection])
            info.addAction(AccessibilityAction.ACTION_NEXT_AT_MOVEMENT_GRANULARITY); info.addAction(AccessibilityAction.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY)
            info.movementGranularities = AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH
            if (n.contentDescription.isNullOrEmpty() && n.hasTextLayout && !n.excludeLineAndPage)
                info.movementGranularities = info.movementGranularities or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PAGE
        }
        info.availableExtraData = buildList {
            add(ExtraDataIdKey)
            if (!info.text.isNullOrEmpty() && n.hasTextLayout) add(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
            if (Build.VERSION.SDK_INT >= 37 && hasRenderingInfo(info, n)) add(AccessibilityNodeInfo.EXTRA_DATA_RENDERING_INFO_KEY)
            if (n.testTag != null) add(ExtraDataTestTagKey)
            if (n.outlined) { add(ExtraDataShapeTypeKey); add(ExtraDataShapeRectKey); add(ExtraDataShapeRectCornersKey); add(ExtraDataShapeRegionKey) }
            for (e in n.extras) add(e.key)
        }
        n.progress?.let {
            info.className = if (n.has(SetProgress)) "android.widget.SeekBar" else "android.widget.ProgressBar"
            if (!it.indeterminate) info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, it.start, it.end, it.current)
            if (n.has(SetProgress) && n.enabled) {
                if (it.current < max(it.start, it.end)) info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
                if (it.current > min(it.start, it.end)) info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }
        }
        if (n.enabled && n.has(SetProgress)) info.add(android.R.id.accessibilityActionSetProgress, n.labels[SetProgress])
        setCollectionInfo(n, info); setCollectionItemInfo(n, info)
        val rtl = n.rtl
        if (n.has(ScrollBy)) for (x in arrayOf(n.horizontal, n.vertical)) if (x != null) {
            val across = x === n.horizontal
            if (n.collection == null && !n.selectableGroup) info.className = if (across) "android.widget.HorizontalScrollView" else "android.widget.ScrollView"
            if (x.maxValue > 0f) info.isScrollable = true
            if (!n.enabled) continue
            if (x.canScrollForward()) { info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(if (!across) AccessibilityAction.ACTION_SCROLL_DOWN else if (rtl) AccessibilityAction.ACTION_SCROLL_LEFT else AccessibilityAction.ACTION_SCROLL_RIGHT) }
            if (x.canScrollBackward()) { info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD); info.addAction(if (!across) AccessibilityAction.ACTION_SCROLL_UP else if (rtl) AccessibilityAction.ACTION_SCROLL_RIGHT else AccessibilityAction.ACTION_SCROLL_LEFT) }
        }
        // Api29Impl.addPageActions; a carousel doesn't offer them.
        if (Build.VERSION.SDK_INT >= 29 && n.enabled && role != Role.Carousel) {
            if (n.has(PageUp)) info.add(android.R.id.accessibilityActionPageUp, n.labels[PageUp])
            if (n.has(PageDown)) info.add(android.R.id.accessibilityActionPageDown, n.labels[PageDown])
            if (n.has(PageLeft)) info.add(android.R.id.accessibilityActionPageLeft, n.labels[PageLeft])
            if (n.has(PageRight)) info.add(android.R.id.accessibilityActionPageRight, n.labels[PageRight])
        }
        info.paneTitle = n.paneTitle
        if (n.enabled) {
            if (n.has(Expand)) info.add(AccessibilityNodeInfo.ACTION_EXPAND, n.labels[Expand])
            if (n.has(Collapse)) info.add(AccessibilityNodeInfo.ACTION_COLLAPSE, n.labels[Collapse])
            if (n.has(Dismiss)) info.add(AccessibilityNodeInfo.ACTION_DISMISS, n.labels[Dismiss])
            // As many as Compose has ids for (AccessibilityActionsResourceIds).
            check(n.customActions.size < 32) { "Can't have more than 32 custom actions for one widget" }
            val ids = customActionIds(n)
            for (l in n.customActions) info.add(ids[l]!!, l)
        }
        info.isScreenReaderFocusable = n.isScreenReaderFocusable
        before[id]?.let { b -> val h = holderOf(b); if (h != null) info.setTraversalBefore(h) else info.setTraversalBefore(owner, b) }
        after[id]?.let { a -> holderOf(a)?.let { info.setTraversalAfter(it) } }
        n.accessibilityClassName?.let { info.className = it }
    }
    private fun linked(n: Node): CharSequence? {
        val text = n.infoText ?: return null
        if (n.links.isEmpty() && n.looks.isEmpty() && n.speech.isEmpty() || n.editableText != null) return trim(text)
        val out = SpannableString(text)
        fun span(what: Any, start: Int, end: Int) { if (start >= 0 && end <= text.length && start < end) out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        for (l in n.looks) {
            l.color?.let { span(android.text.style.ForegroundColorSpan(it), l.start, l.end) }
            l.background?.let { span(android.text.style.BackgroundColorSpan(it), l.start, l.end) }
            if (l.size >= 0) span(android.text.style.AbsoluteSizeSpan(l.size.roundToInt()), l.start, l.end)
            if (l.weight >= 0 || l.italic >= 0) span(android.text.style.StyleSpan((if (l.weight >= 600) android.graphics.Typeface.BOLD else 0) or (if (l.italic == 1) android.graphics.Typeface.ITALIC else 0)), l.start, l.end)
            if (l.decoration and 1 != 0) span(android.text.style.UnderlineSpan(), l.start, l.end)
            if (l.decoration and 2 != 0) span(android.text.style.StrikethroughSpan(), l.start, l.end)
            l.family?.let { span(android.text.style.TypefaceSpan(it), l.start, l.end) }
            l.locale?.let { span(android.text.style.LocaleSpan(java.util.Locale.forLanguageTag(it)), l.start, l.end) }
        }
        for (t in n.speech) span(android.text.style.TtsSpan.VerbatimBuilder(t.verbatim).build(), t.start, t.end)
        n.links.forEachIndexed { i, l ->
            span(l.url?.let { URLSpan(it) } ?: object : ClickableSpan() {
                override fun onClick(widget: View) { view.mine { Bridge.semanticsAction(n.id, 2000 + i, 0f, 0f, null) } }
            }, l.start, l.end)
        }
        return trim(out)
    }
    /** trimToSize: a longer text would not pass the binder. */
    private fun trim(text: CharSequence): CharSequence {
        if (text.length <= ParcelSafeTextLength) return text
        var size = ParcelSafeTextLength
        if (Character.isHighSurrogate(text[size - 1]) && Character.isLowSurrogate(text[size])) size--
        return text.subSequence(0, size)
    }
    private fun hasRenderingInfo(info: AccessibilityNodeInfo, n: Node) =
        !info.text.isNullOrEmpty() || n.editableText != null || n.hasTextLayout || n.backgroundColor != null
    /** A native view's holder is a child of the node before it in the tree (AndroidComposeView.addAndroidView). */
    fun describeHolder(holder: View, info: AccessibilityNodeInfo) {
        update()
        for (i in 0 until current.size()) {
            val n = current.valueAt(i).first
            if (n.nativeView < 0 || view.holders[n.nativeView] !== holder) continue
            if (isEnabled) info.isVisibleToUser = false       // so that TalkBack goes to the view inside; UIAutomator still finds it
            info.setParent(owner, virtualId(n.parent!!))
            before[n.id]?.let { b -> val h = holderOf(b); if (h != null) info.setTraversalBefore(h) else info.setTraversalBefore(owner, b) }
            after[n.id]?.let { a -> val h = holderOf(a); if (h != null) info.setTraversalAfter(h) else info.setTraversalAfter(owner, a) }
        }
    }
    private val drawingOrder = HashMap<Int, Int>()
    private fun holderOf(id: Int) = current[id]?.first?.nativeView?.takeIf { it >= 0 }?.let { view.holders[it] }

    /** A custom action keeps its number for as long as the node has one with that label. */
    private val customIds = HashMap<Int, Map<String, Int>>()
    private fun customActionIds(n: Node): Map<String, Int> {
        if (n.customActions.isEmpty()) { customIds.remove(n.id); return emptyMap() }
        val old = customIds[n.id] ?: emptyMap(); val now = HashMap<String, Int>()
        for (l in n.customActions) old[l]?.let { now[l] = it }
        var next = CustomActionBase
        for (l in n.customActions) if (l !in now) { while (next in now.values) next++; now[l] = next }
        customIds[n.id] = now
        return now
    }

    private fun setCollectionInfo(n: Node, info: AccessibilityNodeInfo) {
        n.collection?.let { info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(it[0], it[1], false, 0); return }
        if (!n.selectableGroup) return
        val g = n.children.filter { it.selected >= 0 }; if (g.isEmpty()) return
        val h = isHorizontal(g)
        info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(if (h) 1 else g.size, if (h) g.size else 1, false, 0)
    }
    private fun setCollectionItemInfo(n: Node, info: AccessibilityNodeInfo) {
        n.item?.let { info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(it[0], it[1], it[2], it[3], false, n.selected == 1) }
        val p = n.parent ?: return
        if (!p.selectableGroup || p.collection?.let { it[0] < 0 || it[1] < 0 } == true || n.selected < 0) return
        val g = p.children.filter { it.selected >= 0 }; val index = g.count { it.placeOrder < n.placeOrder }; val h = isHorizontal(g)
        info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(if (h) 0 else index, 1, if (h) index else 0, 1, false, n.selected == 1)
    }
    private fun isHorizontal(g: List<Node>): Boolean {
        if (g.size < 2) return true
        var x = 0f; var y = 0f
        for (i in 1 until g.size) { x += abs(g[i].visible.exactCenterX() - g[i - 1].visible.exactCenterX()); y += abs(g[i].visible.exactCenterY() - g[i - 1].visible.exactCenterY()) }
        return y < x
    }

    override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfo, key: String, arguments: Bundle?) {
        val n = current[virtualViewId]?.first ?: return
        when (key) {
            ExtraDataTraversalBeforeKey -> { before[virtualViewId]?.let { info.extras.putInt(key, it) }; return }
            ExtraDataTraversalAfterKey -> { after[virtualViewId]?.let { info.extras.putInt(key, it) }; return }
            ExtraDataIdKey -> { info.extras.putInt(key, n.id); return }
            ExtraDataTestTagKey -> { n.testTag?.let { info.extras.putCharSequence(key, it) }; return }
            ExtraDataShapeTypeKey, ExtraDataShapeRectKey, ExtraDataShapeRectCornersKey, ExtraDataShapeRegionKey -> { addShape(virtualViewId, info, key); return }
        }
        if (Build.VERSION.SDK_INT >= 37 && key == AccessibilityNodeInfo.EXTRA_DATA_RENDERING_INFO_KEY) {
            val b = AccessibilityNodeInfo.ExtraRenderingInfo.Builder()
            n.textColor?.let { b.setTextColor(it) }; n.linkColor?.let { b.setLinkTextColor(it) }; n.backgroundColor?.let { b.setBackgroundColor(it) }
            info.extraRenderingInfo = b.build()
            return
        }
        n.extras.firstOrNull { it.key == key }?.let { e ->
            when (e.kind) { 1 -> info.extras.putInt(key, e.value.toInt()); 2 -> info.extras.putFloat(key, e.value.toFloat()); 3 -> info.extras.putBoolean(key, e.value == "true"); else -> info.extras.putString(key, e.value) }
            return
        }
        if (key != AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY || arguments == null) return
        val start = arguments.getInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, -1)
        val length = arguments.getInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, -1)
        val l = Bridge.layouts[n.layout] ?: return; val size = n.iterableText?.length ?: return
        if (length <= 0 || start < 0 || start >= size) return
        info.extras.putParcelableArray(key, Array<Parcelable?>(length) { k ->
            val o = start + k
            if (o >= l.text.length) null else {
                val line = l.getLineForOffset(o); val a = l.getPrimaryHorizontal(o); val edge = if (l.getParagraphDirection(line) == android.text.Layout.DIR_RIGHT_TO_LEFT) l.getLineLeft(line) else l.getLineRight(line)
                val b = if (o + 1 < l.getLineEnd(line)) l.getPrimaryHorizontal(o + 1) else edge
                val r = RectF(min(a, b), l.getLineTop(line).toFloat(), max(a, b), l.getLineBottom(line).toFloat()).apply { offset(n.textX.toFloat(), n.textY.toFloat()) }
                if (!r.intersect(RectF(n.visible))) null else toScreen(r)
            }
        })
    }

    /** The shape of the `shape` semantics, relative to the node's bounds. The type comes with what that type has. */
    private fun addShape(virtualViewId: Int, info: AccessibilityNodeInfo, key: String) {
        val bounds = current[virtualViewId]?.second ?: return
        val w = view.mine { Bridge.semanticsOutline(current[virtualViewId]!!.first.id) } ?: return
        val kind = w[0].toInt(); val dx = bounds.left.toFloat(); val dy = bounds.top.toFloat()
        val rect = Rect((w[1] - dx).toInt(), (w[2] - dy).toInt(), (w[3] - dx).toInt(), (w[4] - dy).toInt())
        fun region(): Region {
            val path = android.graphics.Path(); var i = 5
            fun x() = w[i++] - dx
            fun y() = w[i++] - dy
            while (i < w.size) when (w[i++].toInt()) {
                0 -> path.moveTo(x(), y()); 1 -> path.lineTo(x(), y()); 2 -> path.quadTo(x(), y(), x(), y())
                3 -> path.cubicTo(x(), y(), x(), y(), x(), y()); else -> path.close()
            }
            return Region().apply { setPath(path, Region(rect)) }
        }
        val all = key == ExtraDataShapeTypeKey
        if (all) info.extras.putInt(key, kind)
        if (kind != 2 && (all || key == ExtraDataShapeRectKey)) info.extras.putParcelable(ExtraDataShapeRectKey, rect)
        if (kind == 1 && (all || key == ExtraDataShapeRectCornersKey)) info.extras.putFloatArray(ExtraDataShapeRectCornersKey, w.copyOfRange(5, 13))
        if (kind == 2 && (all || key == ExtraDataShapeRegionKey)) info.extras.putParcelable(ExtraDataShapeRegionKey, region())
    }

    override fun findFocus(focus: Int): AccessibilityNodeInfo? {
        update()
        return when (focus) {
            AccessibilityNodeInfo.FOCUS_ACCESSIBILITY -> if (accessibilityFocused == InvalidId) null else createAccessibilityNodeInfo(accessibilityFocused)
            AccessibilityNodeInfo.FOCUS_INPUT -> (0 until current.size()).firstOrNull { current.valueAt(it).first.focused == 1 }?.let { createAccessibilityNodeInfo(current.keyAt(it)) }
            else -> null
        }
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        if (current[virtualViewId]?.first?.sensitiveData == true && !isRequestFromTool) return false
        update()
        val n = current[virtualViewId]?.first ?: return false
        fun run(bit: Int, x: Float = 0f, y: Float = 0f, text: String? = null) = n.has(bit) && view.mine { Bridge.semanticsAction(n.id, bit, x, y, text) }
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> return requestAccessibilityFocus(virtualViewId)
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> return clearAccessibilityFocus(virtualViewId)
            AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY ->
                return arguments != null && traverse(n, arguments.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT),
                    action == AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, arguments.getBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN))
            AccessibilityNodeInfo.ACTION_SET_SELECTION -> {
                val ok = setSelection(n, arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, -1) ?: -1, arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, -1) ?: -1, false)
                if (ok) send(virtualViewId, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0)
                return ok
            }
        }
        if (action == AccessibilityNodeInfo.ACTION_COPY) return run(Copy)
        if (!n.enabled) return false
        return when (action) {
            android.R.id.accessibilityActionImeEnter -> run(ImeEnter)
            AccessibilityNodeInfo.ACTION_CUT -> run(Cut)
            AccessibilityNodeInfo.ACTION_PASTE -> run(Paste)
            AccessibilityNodeInfo.ACTION_CLICK -> { val ok = run(Click); send(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED); ok }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> run(LongClick)
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollDown,
            android.R.id.accessibilityActionScrollUp, android.R.id.accessibilityActionScrollRight, android.R.id.accessibilityActionScrollLeft -> scroll(n, action)
            android.R.id.accessibilityActionSetProgress -> arguments != null && arguments.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) &&
                run(SetProgress, arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE))
            AccessibilityNodeInfo.ACTION_FOCUS -> { if (view.isInTouchMode) owner.requestFocusFromTouch(); run(RequestFocus) }
            AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> if (n.focused == 1) { view.mine { Bridge.clearFocus() }; true } else false
            AccessibilityNodeInfo.ACTION_SET_TEXT -> run(SetText, text = arguments?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString() ?: "")
            AccessibilityNodeInfo.ACTION_EXPAND -> run(Expand)
            AccessibilityNodeInfo.ACTION_COLLAPSE -> run(Collapse)
            AccessibilityNodeInfo.ACTION_DISMISS -> run(Dismiss)
            android.R.id.accessibilityActionPageUp -> run(PageUp)
            android.R.id.accessibilityActionPageDown -> run(PageDown)
            android.R.id.accessibilityActionPageLeft -> run(PageLeft)
            android.R.id.accessibilityActionPageRight -> run(PageRight)
            android.R.id.accessibilityActionShowOnScreen -> scrollOntoScreen(n)
            else -> {
                val label = customIds[n.id]?.entries?.firstOrNull { it.value == action }?.key ?: return false
                val k = n.customActions.indexOf(label)
                k >= 0 && view.mine { Bridge.semanticsAction(n.id, 1000 + k, 0f, 0f, null) }
            }
        }
    }

    private fun scroll(n: Node, action: Int): Boolean {
        val forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD; val backward = action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val left = action == android.R.id.accessibilityActionScrollLeft; val right = action == android.R.id.accessibilityActionScrollRight
        val up = action == android.R.id.accessibilityActionScrollUp; val down = action == android.R.id.accessibilityActionScrollDown
        val p = n.progress
        if ((forward || backward) && p != null && n.has(SetProgress)) {
            val hi = max(p.start, p.end); val lo = min(p.start, p.end)
            val step = if (p.steps > 0) (hi - lo) / (p.steps + 1) else (hi - lo) / AccessibilitySliderStepsCount
            return view.mine { Bridge.semanticsAction(n.id, SetProgress, p.current + if (backward) -step else step, 0f, null) }
        }
        if (!n.has(ScrollBy)) return false
        n.horizontal?.let { x ->
            if (!(left || right || forward || backward)) return@let
            var d = if (n.viewport >= 0) n.viewport else n.whole.width().toFloat()
            if (left || backward) d = -d
            if (x.reverseScrolling) d = -d
            if (n.rtl && (left || right)) d = -d
            if (x.canScroll(d)) return if (n.has(PageLeft) || n.has(PageRight)) run(n, if (d > 0) PageRight else PageLeft)
                else view.mine { Bridge.semanticsAction(n.id, ScrollBy, d, 0f, null) }
        }
        n.vertical?.let { y ->
            if (!(up || down || forward || backward)) return@let
            var d = if (n.viewport >= 0) n.viewport else n.whole.height().toFloat()
            if (up || backward) d = -d
            if (y.reverseScrolling) d = -d
            if (y.canScroll(d)) return if (n.has(PageUp) || n.has(PageDown)) run(n, if (d > 0) PageDown else PageUp)
                else view.mine { Bridge.semanticsAction(n.id, ScrollBy, 0f, d, null) }
        }
        return false
    }
    private fun run(n: Node, action: Int) = n.has(action) && view.mine { Bridge.semanticsAction(n.id, action, 0f, 0f, null) }

    /** Scrolls each scrolling ancestor the least that shows the whole node. TalkBack asks for this as it moves. */
    private fun scrollOntoScreen(n: Node): Boolean {
        var p = n.parent
        while (p != null && !p.has(ScrollBy)) p = p.parent
        if (p == null) return view.requestRectangleOnScreen(Rect(n.whole))
        var done = false; var movedX = 0; var movedY = 0
        fun delta(a: Int, b: Int) = if (a.sign == b.sign) { if (abs(a) < abs(b)) a else b } else 0
        while (p != null) {
            if (p.has(ScrollBy)) {
                val dx = delta(n.whole.left - movedX - p.whole.left, n.whole.right - movedX - p.whole.right)
                val dy = delta(n.whole.top - movedY - p.whole.top, n.whole.bottom - movedY - p.whole.bottom)
                var x = dx; var y = dy
                if (p.horizontal?.reverseScrolling == true) x = -x
                if (p.rtl) x = -x
                if (p.vertical?.reverseScrolling == true) y = -y
                if (x != 0 || y != 0) done = view.mine { Bridge.semanticsAction(p.id, ScrollBy, x.toFloat(), y.toFloat(), null) } || done
                movedX += dx; movedY += dy
            }
            p = p.parent
        }
        return done
    }
    // endregion

    // region Accessibility focus and touch exploration

    private fun requestAccessibilityFocus(id: Int): Boolean {
        if (!isTouchExplorationEnabled || accessibilityFocused == id) return false
        if (accessibilityFocused != InvalidId) send(accessibilityFocused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        accessibilityFocused = id; owner.invalidate()
        send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
        return true
    }
    private fun clearAccessibilityFocus(id: Int): Boolean {
        if (accessibilityFocused != id) return false
        accessibilityFocused = InvalidId; owner.invalidate()
        send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        return true
    }
    fun dispatchHoverEvent(e: MotionEvent): Boolean {
        if (!isTouchExplorationEnabled) return false
        when (e.action) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> {
                hoveredInterop = false
                val id = hitTest(e.x.toInt(), e.y.toInt())
                // An embedded view the finger left hears of it (dispatchSynthesizedHoverExitToInterop).
                if (hoveredInterop) isHoveringInteropView = true
                else if (id != InvalidId && isHoveringInteropView) {
                    isHoveringInteropView = false
                    val exit = MotionEvent.obtainNoHistory(e); exit.action = MotionEvent.ACTION_HOVER_EXIT
                    view.natives.dispatchGenericMotionEvent(exit); exit.recycle()
                }
                hover(id); return id != InvalidId
            }
            MotionEvent.ACTION_HOVER_EXIT -> { isHoveringInteropView = false; if (hovered != InvalidId) { hover(InvalidId); return true } }
        }
        return false
    }
    /** The last hit test landed on an embedded view; the finger is over one. */
    private var hoveredInterop = false; private var isHoveringInteropView = false
    private fun hitTest(x: Int, y: Int): Int {
        update()
        fun find(n: Node): Int? {
            if (n.isFake) return null
            // Children first: they may be drawn outside their parent's box.
            for (c in n.children.asReversed()) find(c)?.let { return it }
            if (!n.touch.contains(x, y)) return null
            if (n.nativeView >= 0) { hoveredInterop = true; return InvalidId }
            return if (n.isImportant) virtualId(n) else null
        }
        return root?.let(::find) ?: InvalidId
    }
    private fun hover(id: Int) {
        if (hovered == id) return
        val old = hovered; hovered = id
        send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER); send(old, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
    }
    // endregion

    // region Moving through text

    private fun selectionStart(n: Node) = if (n.contentDescription == null && n.selectionStart >= 0) n.selectionStart else cursor
    private fun selectionEnd(n: Node) = if (n.contentDescription == null && n.selectionEnd >= 0) n.selectionEnd else cursor

    private fun traverse(n: Node, granularity: Int, forward: Boolean, extend: Boolean): Boolean {
        if (n.id != previousTraversed) { cursor = Undefined; previousTraversed = n.id }
        val text = n.iterableText; if (text.isNullOrEmpty()) return false
        val it = iterator(n, text, granularity) ?: return false
        var at = selectionEnd(n); if (at == Undefined) at = if (forward) 0 else text.length
        val range = (if (forward) it.following(at) else it.preceding(at)) ?: return false
        val end = if (forward) range[1] else range[0]; var start = end
        if (extend && n.contentDescription == null && n.editableText != null) { start = selectionStart(n); if (start == Undefined) start = if (forward) range[0] else range[1] }
        pendingTraversed = Traversed(n.id, if (forward) AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY else AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, granularity, range[0], range[1], SystemClock.uptimeMillis())
        setSelection(n, start, end, true)
        return true
    }
    private fun iterator(n: Node, text: String, granularity: Int): AccessibilityIterators.TextSegmentIterator? {
        val locale = view.resources.configuration.locales[0]
        val it: AccessibilityIterators.AbstractTextSegmentIterator = when (granularity) {
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER -> AccessibilityIterators.CharacterTextSegmentIterator.getInstance(locale)
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD -> AccessibilityIterators.WordTextSegmentIterator.getInstance(locale)
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH -> AccessibilityIterators.ParagraphTextSegmentIterator.getInstance()
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PAGE -> {
                val l = Bridge.layouts[n.layout] ?: return null
                LineTextSegmentIterator(l, if (granularity == AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PAGE) n.visible.height() else 0)
            }
            else -> return null
        }
        it.initialize(text)
        return it
    }
    /** [traversal]: moving by granularity, whose offsets are the untransformed text's; a service's own are the shown text's. */
    private fun setSelection(n: Node, start: Int, end: Int, traversal: Boolean): Boolean {
        if (n.has(SetSelection) && n.enabled) return view.mine { Bridge.semanticsAction(n.id, SetSelection, start.toFloat(), end.toFloat(), if (traversal) "t" else null) }
        if (start == end && end == cursor) return false
        val text = n.iterableText ?: return false
        cursor = if (start >= 0 && start == end && end <= text.length) start else Undefined
        val e = event(virtualId(n), AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        if (text.isNotEmpty()) { e.fromIndex = cursor; e.toIndex = cursor; e.itemCount = text.length }
        e.text.add(text); send(e)
        sendTraversed(n)
        return true
    }
    private fun sendTraversed(n: Node) {
        val t = pendingTraversed ?: return
        if (t.node != n.id) return
        pendingTraversed = null
        if (SystemClock.uptimeMillis() - t.time > TextTraversedEventTimeoutMillis) return
        val e = event(virtualId(n), AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY)
        e.fromIndex = t.from; e.toIndex = t.to; e.action = t.action; e.movementGranularity = t.granularity; e.text.add(n.iterableText); send(e)
    }
    // endregion

    // region Events

    private fun event(id: Int, type: Int): AccessibilityEvent {
        val e = AccessibilityEvent.obtain(type)
        e.isEnabled = true; e.className = ClassName; e.packageName = view.context.packageName; e.setSource(owner, id)
        current[id]?.let { e.isPassword = it.first.obfuscated; if (Build.VERSION.SDK_INT >= 34) e.isAccessibilityDataSensitive = it.first.sensitiveData }
        return e
    }
    private fun send(e: AccessibilityEvent) { if (isEnabled) owner.parent?.requestSendAccessibilityEvent(owner, e) }
    private fun send(id: Int, type: Int, change: Int? = null, description: String? = null) {
        if (id == InvalidId || !isEnabled) return
        val e = event(id, type); change?.let { e.contentChangeTypes = it }; description?.let { e.contentDescription = it }; send(e)
    }

    private fun checkForSemanticsChanges() {
        val oldNodes = previous; val oldRoot = previousRoot
        update()
        val now = root ?: return
        if (oldRoot != null) {
            val subtree = LinkedHashSet<Int>()
            fun changed(n: Node) { var m = n; if (!m.merging) { var p = m.parent; while (p != null && !p.merging) p = p.parent; if (p != null) m = p }; subtree += virtualId(m) }
            fun structure(n: Node, old: Node) {
                val a = n.children.filter { current.indexOfKey(it.id) >= 0 }.map { it.id }.toSet(); val b = old.children.filter { oldNodes.indexOfKey(it.id) >= 0 }.map { it.id }.toSet()
                if (a != b) { changed(n); return }
                for (c in n.children) if (c.id in a) oldNodes[c.id]?.let { structure(c, it.first) }
            }
            structure(now, oldRoot)
            // Compose hears of each layout node that moved or changed size; here the outermost one is named.
            fun moved(n: Node) { val o = oldNodes[virtualId(n)]?.first; if (o != null && o.whole != n.whole) changed(n) else n.children.forEach(::moved) }
            moved(now)
            for (id in subtree) send(id, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
            for (i in 0 until current.size()) { val id = current.keyAt(i); oldNodes[id]?.let { properties(id, current.valueAt(i).first, it.first) } }
        }
        updatePanes(oldNodes)
        previous = current; previousRoot = now
    }

    private fun properties(id: Int, n: Node, o: Node) {
        fun content(change: Int, description: String? = null) = send(id, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, change, description)
        val state = AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION     // on every version, as Compose's
        if (n.paneTitle != null && o.paneTitle != null && n.paneTitle != o.paneTitle) pane(id, AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE, n.paneTitle)
        if (n.stateDescription != null && n.stateDescription != o.stateDescription) { content(state); content(0) }
        if (n.toggle >= 0 && n.toggle != o.toggle) { content(if (Build.VERSION.SDK_INT >= 36) 0x2000 else state); content(0) }
        if (n.error != null && n.error != o.error) content(if (Build.VERSION.SDK_INT >= 30) AccessibilityEvent.CONTENT_CHANGE_TYPE_ERROR or AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_INVALID else 0)
        if (n.progress != null && n.progress != o.progress) { content(state); content(0) }
        if (n.selected >= 0 && n.selected != o.selected) {
            if (n.role != Role.Tab) { content(state); content(0) }
            else if (n.selected == 1) {
                val e = event(id, AccessibilityEvent.TYPE_VIEW_SELECTED); val d = ArrayList<String>(); val t = ArrayList<String>()
                fun merge(x: Node) { if (!x.isFake) { x.contentDescription?.let { d += it }; x.text?.let { t += it }; x.children.forEach { if (!it.merging) merge(it) } } }
                merge(n); if (d.isNotEmpty()) e.contentDescription = d.joinToString(","); if (t.isNotEmpty()) e.text.add(t.joinToString(",")); send(e)
            } else content(0)
        }
        if (n.contentDescription != null && n.contentDescription != o.contentDescription) content(AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION, n.contentDescription)
        if (n.editableText != null && n.editableText != o.editableText) { if (n.has(SetText)) textChanged(id, n, o) else content(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT) }
        if (n.selectionStart >= 0 && (n.selectionStart != o.selectionStart || n.selectionEnd != o.selectionEnd)) {
            val text = n.editableText ?: ""; val e = event(id, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
            e.fromIndex = n.selectionStart; e.toIndex = n.selectionEnd; e.itemCount = text.length; e.text.add(text.take(ParcelSafeTextLength)); send(e); sendTraversed(n)
        }
        // scheduleScrollEventIfNeeded: a new maximum or direction alone is no scroll.
        if (n.horizontal != null && o.horizontal != null && n.horizontal!!.value != o.horizontal!!.value || n.vertical != null && o.vertical != null && n.vertical!!.value != o.vertical!!.value) {
            content(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
            val e = event(id, AccessibilityEvent.TYPE_VIEW_SCROLLED)
            n.horizontal?.let { e.scrollX = it.value.toInt(); e.maxScrollX = it.maxValue.toInt() }; n.vertical?.let { e.scrollY = it.value.toInt(); e.maxScrollY = it.maxValue.toInt() }
            send(e)
            // isScrollAccessibilityFocusEventEnabled: with a keyboard or D-pad the reader's focus follows the focused element.
            if (!view.isInTouchMode) (0 until current.size()).firstOrNull { current.valueAt(it).first.focused == 1 }?.let { send(current.keyAt(it), AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) }
        }
        if (n.focused >= 0 && n.focused != o.focused) { if (n.focused == 1) send(id, AccessibilityEvent.TYPE_VIEW_FOCUSED); content(0) }
        if (n.rest() != o.rest()) content(0)
    }

    private fun textChanged(id: Int, n: Node, o: Node) {
        val old = o.editableText ?: ""; val new = n.editableText ?: ""; val m = min(old.length, new.length); val shown = new.take(ParcelSafeTextLength)
        var a = 0; while (a < m && old[a] == new[a]) a++
        var b = 0; while (b < m - a && old[old.length - 1 - b] == new[new.length - 1 - b]) b++
        val switched = o.editableText != null && n.obfuscated != o.obfuscated
        val e = event(id, if (switched) AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED else AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        if (switched) { e.fromIndex = 0; e.toIndex = 0; e.itemCount = new.length }
        else { e.fromIndex = a; e.removedCount = old.length - b - a; e.addedCount = new.length - b - a; e.beforeText = old }
        e.text.add(shown); e.className = "android.widget.EditText"
        if (Build.VERSION.SDK_INT >= 37) {
            var types = 0
            if (n.textChange and 1 != 0) types = types or AccessibilityEvent.TEXT_CHANGE_TYPE_IN_COMPOSITION
            if (n.textChange and 2 != 0) types = types or AccessibilityEvent.TEXT_CHANGE_TYPE_CONVERSION_SUGGESTION_SELECTED_BY_IME
            if (n.textChange and 4 != 0) types = types or AccessibilityEvent.TEXT_CHANGE_TYPE_COMMITTED_BY_IME
            e.textChangeTypes = e.textChangeTypes or types
        }
        send(e)
        if (switched) { e.fromIndex = n.selectionStart; e.toIndex = n.selectionEnd; send(e) }
    }

    private fun pane(id: Int, change: Int, title: String?) {
        val e = event(id, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED); e.contentChangeTypes = change; title?.let { e.text.add(it) }; send(e)
    }
    private fun updatePanes(old: SparseArray<Pair<Node, Rect>>) {
        for (id in panes.toList()) if (current[id]?.first?.paneTitle == null) { panes -= id; pane(id, AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED, old[id]?.first?.paneTitle) }
        for (i in 0 until current.size()) { val n = current.valueAt(i).first; if (n.paneTitle != null && panes.add(current.keyAt(i))) pane(current.keyAt(i), AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED, n.paneTitle) }
    }
    // endregion

    private companion object { const val CustomActionBase = 0x7f0a0000 }
}

/** AccessibilityIterators.LineTextSegmentIterator and, with a page height, PageTextSegmentIterator, on Android's own layout. */
private class LineTextSegmentIterator(private val layout: android.text.Layout, private val pageHeight: Int) : AccessibilityIterators.AbstractTextSegmentIterator() {
    private fun visibleEnd(line: Int) = layout.getLineEnd(line)          // Compose's iterators count the space or newline
    override fun following(current: Int): IntArray? {
        if (text.isEmpty() || current >= text.length) return null
        val start = max(current, 0); val line = layout.getLineForOffset(start)
        if (pageHeight > 0) { val y = layout.getLineTop(line) + pageHeight; val last = if (y < layout.getLineTop(layout.lineCount - 1)) layout.getLineForVertical(y) - 1 else layout.lineCount - 1; return getRange(start, visibleEnd(max(last, line))) }
        val next = if (layout.getLineStart(line) == start) line else line + 1
        return if (next >= layout.lineCount) null else getRange(layout.getLineStart(next), visibleEnd(next))
    }
    override fun preceding(current: Int): IntArray? {
        if (text.isEmpty() || current <= 0) return null
        val end = min(current, text.length); val line = layout.getLineForOffset(end)
        if (pageHeight > 0) { val y = layout.getLineTop(line) - pageHeight; val first = if (y > 0) layout.getLineForVertical(y) else 0; return getRange(layout.getLineStart(if (end == text.length && first < line) first + 1 else first), end) }
        val prev = if (visibleEnd(line) == end) line else line - 1
        return if (prev < 0) null else getRange(layout.getLineStart(prev), visibleEnd(prev))
    }
}
