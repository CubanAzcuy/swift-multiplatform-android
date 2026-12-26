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

// Modified for SwiftMultiplatform: InsetsListener on Android's own classes instead of androidx.core; the values go to Swift's WindowInsetsHolder. It also keeps what ui's
// WindowInsetsWatcher does: the course of the animation of each kind, and the cutouts' bounds and outline.
package dev.swiftmultiplatform

import android.graphics.Path
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat

/** Before Android 11 there are no kinds and no animation; those come from the older calls, as in WindowInsetsCompat. */
internal class InsetsListener(private val view: ComposeView, private val on: View = view) : View.OnApplyWindowInsetsListener, Runnable {
    /**
     * `true` between onPrepare and onStart: onApplyWindowInsets then brings the target size, which isn't reported because we
     * always want the current one. On R a cancelled animation makes no further call, so there [run] is posted to find out.
     */
    var prepared = false
    /** The kinds that are animating. */
    private var runningAnimationMask = 0
    var savedInsets: WindowInsets? = null

    init {
        if (Build.VERSION.SDK_INT >= 30) on.setOnApplyWindowInsetsListener(this)
        // Below Android 11 the animation is androidx.core's, which asks for the listener to be set through it.
        else ViewCompat.setOnApplyWindowInsetsListener(on) { v, i ->
            WindowInsetsCompat.toWindowInsetsCompat(onApplyWindowInsets(v, i.toWindowInsets()!!), v)
        }
        setAnimationCallback()
    }

    /** [ComposeView.consumeWindowInsets]: what the views under this one are told of the insets. */
    fun setAnimationCallback() {
        if (Build.VERSION.SDK_INT >= 30) on.setWindowInsetsAnimationCallback(Animation(
            if (view.consumeWindowInsets) WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP else WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE))
        else ViewCompat.setWindowInsetsAnimationCallback(on, CompatAnimation(
            if (view.consumeWindowInsets) WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_STOP else WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE))
    }

    /** [Animation] below Android 11. It has no courses to report (the IME animation's source and target are Android 11's). */
    private inner class CompatAnimation(mode: Int) : WindowInsetsAnimationCompat.Callback(mode) {
        override fun onPrepare(animation: WindowInsetsAnimationCompat) { prepared = true }
        override fun onStart(animation: WindowInsetsAnimationCompat, bounds: WindowInsetsAnimationCompat.BoundsCompat): WindowInsetsAnimationCompat.BoundsCompat {
            prepared = false
            if (animation.durationMillis != 0L) runningAnimationMask = runningAnimationMask or animation.typeMask
            return bounds
        }
        override fun onProgress(insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
            insets.toWindowInsets()?.let { update(it) }
            return if (view.consumeWindowInsets) WindowInsetsCompat.CONSUMED else insets
        }
        override fun onEnd(animation: WindowInsetsAnimationCompat) {
            prepared = false
            runningAnimationMask = runningAnimationMask and animation.typeMask.inv()
            if (runningAnimationMask != 0) return
            savedInsets?.let { updateImeAnimationSource(it); updateImeAnimationTarget(it); update(it) }
            savedInsets = null
        }
    }

    private inner class Animation(mode: Int) : WindowInsetsAnimation.Callback(mode) {
        override fun onPrepare(animation: WindowInsetsAnimation) { prepared = true }
        override fun onStart(animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds): WindowInsetsAnimation.Bounds {
            prepared = false
            if (animation.durationMillis != 0L) {
                runningAnimationMask = runningAnimationMask or animation.typeMask
                startCourses(animation)
            }
            return bounds
        }
        override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets {
            for (a in runningAnimations) if (a.typeMask and runningAnimationMask != 0) setCourse(a)
            update(insets)
            return consumed(insets)
        }
        override fun onEnd(animation: WindowInsetsAnimation) {
            prepared = false
            val type = animation.typeMask
            runningAnimationMask = runningAnimationMask and type.inv()
            types.forEachIndexed { k, t -> if (type and t != 0) values[COURSES + k * COURSE] = 0 }
            val allFinished = runningAnimationMask == 0
            val insets = savedInsets
            var sent = false
            if (insets != null) {
                if (allFinished || type and WindowInsets.Type.ime() != 0) { updateImeAnimationSource(insets); updateImeAnimationTarget(insets) }
                if (allFinished) { update(insets); sent = true }          // sends
            }
            if (allFinished) savedInsets = null
            if (!sent) send()
        }
    }

    /** Where each kind the animation moves is, and where it goes (WindowInsetsWatcher.onStart). */
    private fun startCourses(animation: WindowInsetsAnimation) {
        if (Build.VERSION.SDK_INT < 30) return
        val target = savedInsets ?: return
        types.forEachIndexed { k, t ->
            if (animation.typeMask and t == 0) return@forEachIndexed
            val to = target.getInsets(t); val o = COURSES + k * COURSE; val c = k * 4
            if (to.left == values[c] && to.top == values[c + 1] && to.right == values[c + 2] && to.bottom == values[c + 3]) return@forEachIndexed
            values[o] = 1
            for (i in 0..3) values[o + 4 + i] = values[c + i]
            values[o + 8] = to.left; values[o + 9] = to.top; values[o + 10] = to.right; values[o + 11] = to.bottom
        }
        setCourse(animation)
    }
    private fun setCourse(animation: WindowInsetsAnimation) {
        if (Build.VERSION.SDK_INT < 30) return
        types.forEachIndexed { k, t ->
            val o = COURSES + k * COURSE
            if (animation.typeMask and t == 0 || values[o] == 0) return@forEachIndexed
            values[o + 1] = animation.interpolatedFraction.toRawBits()
            values[o + 2] = animation.durationMillis.toInt()
            values[o + 3] = animation.alpha.toRawBits()
        }
    }
    private fun consumed(insets: WindowInsets): WindowInsets =
        if (Build.VERSION.SDK_INT >= 30 && view.consumeWindowInsets) WindowInsets.CONSUMED else insets

    override fun onApplyWindowInsets(v: View, insets: WindowInsets): WindowInsets {
        // The latest we have seen, so that onEnd uses it.
        savedInsets = insets
        updateImeAnimationTarget(insets)
        if (prepared) {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) view.post(this)
        } else if (runningAnimationMask == 0) {
            // While an animation runs, onProgress updates the insets.
            updateImeAnimationSource(insets)
            update(insets)          // sends
            return consumed(insets)
        }
        send()
        return consumed(insets)
    }
    override fun run() {
        if (!prepared) return
        prepared = false
        runningAnimationMask = 0
        for (k in 0 until 9) values[COURSES + k * COURSE] = 0
        savedInsets?.let { updateImeAnimationSource(it); update(it); savedInsets = null }
    }

    // Four numbers for each kind in Swift's order (WindowInsetsHolder.Kind), then which of the first nine are visible; for each of those
    // nine its animation (running, fraction, duration, alpha, source, target); the cutouts' bounds (count, four each); and the cutout's
    // outline (count, three each: whether a new contour starts, x, y).
    private var values = IntArray(PATH + 1)
    private fun put(kind: Int, i: Insets) { val o = kind * 4; values[o] = i.left; values[o + 1] = i.top; values[o + 2] = i.right; values[o + 3] = i.bottom }
    @androidx.annotation.RequiresApi(29) private fun put(kind: Int, i: android.graphics.Insets) = put(kind, Insets.toCompatInsets(i))
    fun send() { view.sendInsets(values, on) }
    private fun updateImeAnimationSource(i: WindowInsets) = put(10, ime(i))
    private fun updateImeAnimationTarget(i: WindowInsets) = put(11, ime(i))
    @Suppress("DEPRECATION")
    private fun ime(i: WindowInsets): Insets = if (Build.VERSION.SDK_INT >= 30) Insets.toCompatInsets(i.getInsets(WindowInsets.Type.ime()))
        else if (i.systemWindowInsetBottom > i.stableInsetBottom) Insets.of(0, 0, 0, i.systemWindowInsetBottom) else Insets.NONE

    private var cutoutSeen: Any? = null
    private fun updateCutout(i: WindowInsets) {
        val cutout = if (Build.VERSION.SDK_INT >= 28) i.displayCutout else null
        if (cutout == cutoutSeen) return
        cutoutSeen = cutout
        val rects = if (Build.VERSION.SDK_INT >= 28) cutout?.boundingRects ?: emptyList() else emptyList()
        values[CUTOUTS] = minOf(rects.size, MAX_CUTOUTS)
        rects.take(MAX_CUTOUTS).forEachIndexed { k, r -> val o = CUTOUTS + 1 + k * 4; values[o] = r.left; values[o + 1] = r.top; values[o + 2] = r.right; values[o + 3] = r.bottom }
        val path: Path? = if (Build.VERSION.SDK_INT >= 31) cutout?.cutoutPath else null
        // Lines no further than half a pixel from the curves. Where the fraction stays, a new contour starts.
        val points = path?.approximate(0.5f) ?: FloatArray(0)
        val n = points.size / 3
        if (values.size != PATH + 1 + n * 3) values = values.copyOf(PATH + 1 + n * 3)
        values[PATH] = n
        for (p in 0 until n) {
            values[PATH + 1 + p * 3] = if (p == 0 || points[p * 3] == points[p * 3 - 3]) 1 else 0
            values[PATH + 2 + p * 3] = points[p * 3 + 1].toRawBits()
            values[PATH + 3 + p * 3] = points[p * 3 + 2].toRawBits()
        }
    }

    @Suppress("DEPRECATION")
    private fun update(i: WindowInsets) {
        updateCutout(i)
        if (Build.VERSION.SDK_INT >= 30) {
            var visible = 0
            types.forEachIndexed { k, t -> put(k, i.getInsets(t)); if (i.isVisible(t)) visible = visible or (1 shl k) }
            lasting.forEachIndexed { k, t -> put(12 + k, i.getInsetsIgnoringVisibility(t)) }
            values[17 * 4] = visible
        } else {
            // Android 9 has none of the gestures' own: there WindowInsetsCompat gives the bars'.
            val old = WindowInsetsCompat.toWindowInsetsCompat(i)
            val now = old.systemWindowInsets; val stable = old.stableInsets; val ime = ime(i)
            val nav = Insets.of(now.left, 0, now.right, minOf(now.bottom, stable.bottom)); val status = Insets.of(0, now.top, 0, 0)
            val c = i.displayCutout
            put(1, if (c == null) Insets.NONE else Insets.of(c.safeInsetLeft, c.safeInsetTop, c.safeInsetRight, c.safeInsetBottom))
            put(2, ime); put(3, old.mandatorySystemGestureInsets); put(4, nav); put(5, status); put(6, Insets.max(nav, status))
            put(7, old.systemGestureInsets); put(8, old.tappableElementInsets)
            put(13, Insets.of(stable.left, 0, stable.right, stable.bottom)); put(14, Insets.of(0, stable.top, 0, 0)); put(15, stable); put(16, old.tappableElementInsets)
            values[17 * 4] = (if (ime.bottom > 0) 4 else 0) or (if (nav != Insets.NONE) 16 else 0) or (if (status.top > 0) 32 else 0) or 64
        }
        if (Build.VERSION.SDK_INT >= 30) put(9, i.displayCutout?.waterfallInsets ?: android.graphics.Insets.NONE)
        send()
    }
    private companion object {
        const val COURSES = 17 * 4 + 1
        const val COURSE = 12
        const val CUTOUTS = COURSES + 9 * COURSE
        const val MAX_CUTOUTS = 4
        const val PATH = CUTOUTS + 1 + MAX_CUTOUTS * 4
        val types by lazy { intArrayOf(
            WindowInsets.Type.captionBar(), WindowInsets.Type.displayCutout(), WindowInsets.Type.ime(), WindowInsets.Type.mandatorySystemGestures(),
            WindowInsets.Type.navigationBars(), WindowInsets.Type.statusBars(), WindowInsets.Type.systemBars(), WindowInsets.Type.systemGestures(),
            WindowInsets.Type.tappableElement()) }
        val lasting by lazy { intArrayOf(WindowInsets.Type.captionBar(), WindowInsets.Type.navigationBars(), WindowInsets.Type.statusBars(),
            WindowInsets.Type.systemBars(), WindowInsets.Type.tappableElement()) }
    }
}
