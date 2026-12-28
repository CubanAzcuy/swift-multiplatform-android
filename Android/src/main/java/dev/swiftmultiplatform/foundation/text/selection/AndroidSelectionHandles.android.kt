/*
 * Copyright 2021 The Android Open Source Project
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
// From androidx.compose.foundation 1.12.1 (AndroidSelectionHandles, AndroidCursorHandle) and ui 1.12.1 (AndroidPopup).
// Changed here: the window holds one plain View instead of a composition; where it is and what a finger does is up to Swift.
package dev.swiftmultiplatform.foundation.text.selection

import android.content.Context
import android.graphics.*
import android.os.Build
import android.view.*
import android.widget.Magnifier
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView
import dev.swiftmultiplatform.foundation.text.contextmenu.internal.AndroidTextContextMenuToolbarProvider
import java.nio.IntBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Alpha mask of a handle: a circle with a rectangle over its top left. Kept for the largest size asked for. */
private object HandleImageCache {
    private var image: Bitmap? = null
    fun get(radius: Float): Bitmap {
        val edge = ceil(radius).toInt() * 2
        val b = image?.takeIf { edge <= it.width } ?: Bitmap.createBitmap(edge, edge, Bitmap.Config.ALPHA_8).also { image = it }
        b.eraseColor(0)
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        c.drawRect(0f, 0f, radius, radius, p); c.drawCircle(radius, radius, radius, p)
        return b
    }
}

/** One handle in a window of its own, so that it may hang out of the field and over other views. [kind]: 0 cursor, 1 start, 2 end. */
private class HandleView(private val host: ComposeView, private val kind: Int) : View(host.context) {
    private val density = resources.displayMetrics.density
    private val target = (40 * density).roundToInt()
    private val w = ((if (kind == 0) 25 * 2 / (1 + 1.41421356f) else 25f) * density).roundToInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val windows = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val at = IntArray(2)
    private var left = false; private var tint = 0
    private val params = WindowManager.LayoutParams().apply {
        gravity = Gravity.START or Gravity.TOP
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        type = WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
        width = target; height = target; format = PixelFormat.TRANSLUCENT; title = "Pop-Up Window"
    }
    /** [x], [y]: the bottom of the cursor or of the selection's end, in the host view. */
    fun show(x: Int, y: Int, isLeft: Boolean, color: Int) {
        host.getLocationInWindow(at)
        params.x = at[0] + x - (if (kind == 0) target / 2 else if (isLeft) target else 0); params.y = at[1] + y
        if (left != isLeft || tint != color) { left = isLeft; tint = color; paint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN); invalidate() }
        if (isAttachedToWindow) windows.updateViewLayout(this, params)
        else if (host.isAttachedToWindow) {
            params.token = host.inputView.applicationWindowToken     // above a dialog that has the field
            val secure = (host.rootView.layoutParams as? WindowManager.LayoutParams)?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) ?: 0
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_SECURE.inv() or secure
            windows.addView(this, params)
        }
        excludeGestures()
    }
    /** A handle at the end of a field is where the Back swipe starts. Told again with every place, as PopupLayout does. */
    private fun excludeGestures() {
        if (Build.VERSION.SDK_INT >= 29 && isAttachedToWindow) systemGestureExclusionRects = listOf(Rect(0, 0, target, target))
    }
    /** Its window is there only now: what [show] says right after adding it does not reach the system. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); excludeGestures() }
    fun hide() { if (isAttachedToWindow) windows.removeViewImmediate(this) }

    override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(target, target)
    override fun onDraw(c: Canvas) {
        val image = HandleImageCache.get(w / 2f)
        if (kind == 0) { c.translate(((target - w) / 2f).roundToInt() + w / 2f, 0f); c.rotate(45f) }
        else if (left) { c.translate(target.toFloat(), 0f); c.scale(-1f, 1f) }
        c.drawBitmap(image, 0f, 0f, paint)
    }
    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked <= MotionEvent.ACTION_CANCEL) host.mine { Bridge.handleTouch(kind, e.actionMasked, e.rawX, e.rawY, slop) }
        return true
    }
}

/** Everything around the focused field that is not drawn in it: handles, menu, magnifier. Swift's TextFieldOverlays says what to show. */
class AndroidTextFieldOverlays(private val host: ComposeView) {
    private val handles by lazy { List(3) { HandleView(host, it) } }
    internal val toolbar = AndroidTextContextMenuToolbarProvider(host)
    private var magnifier: Magnifier? = null
    private var magnified: PointF? = null
    private var magnifiedView: View? = null
    private var shown = false

    fun update(w: IntBuffer) {
        shown = true
        val v = IntArray(22) { w.get(it) }          // showing something may ask Swift, which uses the buffer
        for (i in 0..2) { val o = 1 + i * 4; if (v[o] != 0) handles[i].show(v[o + 1], v[o + 2], v[o + 3] != 0, v[0]) else handles[i].hide() }
        fun f(i: Int) = Float.fromBits(v[i])
        if (v[13] != 0) toolbar.show(RectF(f(14), f(15), f(16), f(17)), v[18]) else toolbar.hide()
        if (Build.VERSION.SDK_INT < 28) return
        if (v[19] != 0) {
            @Suppress("DEPRECATION")
            // It magnifies what is in the window of the field.
            val on = host.inputView
            if (on !== magnifiedView) { magnifier?.dismiss(); magnifier = null; magnifiedView = on }
            val m = magnifier ?: Magnifier(on).also { magnifier = it; host.mine { Bridge.magnifierWidth(it.width) } }
            val (x, y) = host.inputOrigin
            magnified = PointF(f(20), f(21)); m.show(f(20) - x, f(21) - y)
        } else if (magnified != null) { magnified = null; magnifier?.dismiss(); magnifier = null; magnifiedView = null }
    }
    /** The magnifier copies the screen: once more when what was just drawn is there. */
    fun onFrame() { if (Build.VERSION.SDK_INT >= 28 && magnified != null) host.postOnAnimation { if (magnified != null) magnifier?.update() } }
    fun hide() {
        if (!shown) return
        handles.forEach { it.hide() }; toolbar.hide()
        if (Build.VERSION.SDK_INT >= 28) magnifier?.dismiss()
        magnifier = null; magnified = null; magnifiedView = null          // a closed window's views are let go
    }
}
