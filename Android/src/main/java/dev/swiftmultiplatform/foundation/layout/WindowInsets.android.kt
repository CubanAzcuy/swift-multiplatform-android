/*
 * Copyright 2022 The Android Open Source Project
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

// Modified for SwiftMultiplatform: InsetsListener on Android's own classes instead of androidx.core; the values go to Swift's WindowInsetsHolder.
package dev.swiftmultiplatform

import android.graphics.Insets
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation

/** Before Android 11 there are no kinds and no animation; those come from the older calls, as in WindowInsetsCompat. */
internal class InsetsListener(private val view: ComposeView, private val on: View = view) : View.OnApplyWindowInsetsListener, Runnable {
    /**
     * `true` between onPrepare and onStart: onApplyWindowInsets then brings the target size, which isn't reported because we
     * always want the current one. On R a cancelled animation makes no further call, so there [run] is posted to find out.
     */
    var prepared = false
    /** `true` if there is an animation in progress. */
    var runningAnimation = false
    var savedInsets: WindowInsets? = null

    init {
        on.setOnApplyWindowInsetsListener(this)
        if (Build.VERSION.SDK_INT >= 30) on.setWindowInsetsAnimationCallback(Animation())
    }

    private inner class Animation : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        override fun onPrepare(animation: WindowInsetsAnimation) { prepared = true; runningAnimation = true }
        override fun onStart(animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds): WindowInsetsAnimation.Bounds { prepared = false; return bounds }
        override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets { update(insets); return insets }
        override fun onEnd(animation: WindowInsetsAnimation) {
            prepared = false
            runningAnimation = false
            val insets = savedInsets
            if (animation.durationMillis > 0L && insets != null) { updateImeAnimationSource(insets); updateImeAnimationTarget(insets); update(insets) }
            savedInsets = null
        }
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsets): WindowInsets {
        // The latest we have seen, so that onEnd uses it.
        savedInsets = insets
        updateImeAnimationTarget(insets)
        if (prepared) {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) view.post(this)
        } else if (!runningAnimation) {
            // While an animation runs, onProgress updates the insets.
            updateImeAnimationSource(insets)
            update(insets)
        }
        send()
        return insets
    }
    override fun run() {
        if (!prepared) return
        prepared = false
        runningAnimation = false
        savedInsets?.let { updateImeAnimationSource(it); update(it); savedInsets = null }
    }

    // Four numbers for each kind in Swift's order (WindowInsetsHolder.Kind), then which of the first nine are visible.
    private val values = IntArray(17 * 4 + 1)
    private fun put(kind: Int, i: Insets) { val o = kind * 4; values[o] = i.left; values[o + 1] = i.top; values[o + 2] = i.right; values[o + 3] = i.bottom }
    fun send() { view.sendInsets(values, on) }
    private fun updateImeAnimationSource(i: WindowInsets) = put(10, ime(i))
    private fun updateImeAnimationTarget(i: WindowInsets) = put(11, ime(i))
    @Suppress("DEPRECATION")
    private fun ime(i: WindowInsets): Insets = if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.ime())
        else if (i.systemWindowInsetBottom > i.stableInsetBottom) Insets.of(0, 0, 0, i.systemWindowInsetBottom) else Insets.NONE

    @Suppress("DEPRECATION")
    private fun update(i: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            var visible = 0
            types.forEachIndexed { k, t -> put(k, i.getInsets(t)); if (i.isVisible(t)) visible = visible or (1 shl k) }
            lasting.forEachIndexed { k, t -> put(12 + k, i.getInsetsIgnoringVisibility(t)) }
            values[17 * 4] = visible
        } else {
            val now = i.systemWindowInsets; val stable = i.stableInsets; val ime = ime(i)
            val nav = Insets.of(now.left, 0, now.right, minOf(now.bottom, stable.bottom)); val status = Insets.of(0, now.top, 0, 0)
            val c = i.displayCutout
            put(1, if (c == null) Insets.NONE else Insets.of(c.safeInsetLeft, c.safeInsetTop, c.safeInsetRight, c.safeInsetBottom))
            put(2, ime); put(3, i.mandatorySystemGestureInsets); put(4, nav); put(5, status); put(6, Insets.max(nav, status))
            put(7, i.systemGestureInsets); put(8, i.tappableElementInsets)
            put(13, Insets.of(stable.left, 0, stable.right, stable.bottom)); put(14, Insets.of(0, stable.top, 0, 0)); put(15, stable); put(16, i.tappableElementInsets)
            values[17 * 4] = (if (ime.bottom > 0) 4 else 0) or (if (nav != Insets.NONE) 16 else 0) or (if (status.top > 0) 32 else 0) or 64
        }
        if (Build.VERSION.SDK_INT >= 30) put(9, i.displayCutout?.waterfallInsets ?: Insets.NONE)
        send()
    }
    private companion object {
        val types by lazy { intArrayOf(
            WindowInsets.Type.captionBar(), WindowInsets.Type.displayCutout(), WindowInsets.Type.ime(), WindowInsets.Type.mandatorySystemGestures(),
            WindowInsets.Type.navigationBars(), WindowInsets.Type.statusBars(), WindowInsets.Type.systemBars(), WindowInsets.Type.systemGestures(),
            WindowInsets.Type.tappableElement()) }
        val lasting by lazy { intArrayOf(WindowInsets.Type.captionBar(), WindowInsets.Type.navigationBars(), WindowInsets.Type.statusBars(),
            WindowInsets.Type.systemBars(), WindowInsets.Type.tappableElement()) }
    }
}
