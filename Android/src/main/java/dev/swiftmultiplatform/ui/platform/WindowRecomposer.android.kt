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

// Modified for SwiftMultiplatform: the recomposer is Swift's; here is what it needs from the View side: which one a view's
// content belongs to, the window's lifecycle and its frames.
package dev.swiftmultiplatform

import android.content.Context
import android.provider.Settings
import android.util.SparseArray
import android.view.Choreographer
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner

/**
 * Compose's CompositionContext as the view tree carries it. The composition is Swift's: this names it, a window's recomposer
 * ([number] over 0) or a context set from Swift with `JavaObject.compositionContext` (under 0).
 */
open class CompositionContext internal constructor(internal val number: Int)

/** The parent of the content of the ComposeViews in this view. */
var View.compositionContext: CompositionContext?
    get() = getTag(R.id.androidx_compose_ui_view_composition_context) as? CompositionContext
    set(value) { setTag(R.id.androidx_compose_ui_view_composition_context, value) }

/** This view's [compositionContext], or the nearest one above it. */
fun View.findViewTreeCompositionContext(): CompositionContext? {
    var v: View? = this
    while (v != null) {
        v.compositionContext?.let { return it }
        v = v.parent as? View
    }
    return null
}

/** The child of the window's content view that this view is in, or the window's top view: its recomposer is the window's. */
internal val View.contentChild: View
    get() {
        var self: View = this
        var parent = self.parent
        while (parent is View) {
            if (parent.id == android.R.id.content) return self
            self = parent
            parent = self.parent
        }
        return self
    }

/** What the window's content composes with: made for the first ComposeView that asks, shared by all in the window. */
internal val View.windowRecomposer: CompositionContext
    get() {
        check(isAttachedToWindow) { "Cannot locate windowRecomposer; View $this is not attached to a window" }
        val root = contentChild
        return root.compositionContext ?: WindowRecomposer(root).also { root.compositionContext = it }
    }

/**
 * createLifecycleAwareWindowRecomposer for Swift's recomposer: paused while the lifecycle of the window's content view is
 * stopped, cancelled when that view leaves the window or the lifecycle is destroyed. Its frames are Choreographer's, before
 * any view draws, so everything composes once before the views lay out. Swift only asks for them while several views share
 * it: one view's own frames do.
 */
internal class WindowRecomposer(val root: View) : CompositionContext(++lastNumber), Choreographer.FrameCallback,
    View.OnAttachStateChangeListener, LifecycleEventObserver {
    private var posted = false
    private var cancelled = false
    private val lifecycle = root.findViewTreeLifecycleOwner()?.lifecycle
    /** Compose needs a lifecycle in the view tree. Here a plain Activity will do: its start and stop say when to pause. */
    private val activity: android.app.Activity? = if (lifecycle != null) null else {
        var c: android.content.Context? = root.context
        while (c !is android.app.Activity && c is android.content.ContextWrapper) c = c.baseContext
        c as? android.app.Activity
    }
    private val watch = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
        override fun onActivityStarted(a: android.app.Activity) { if (a === activity) Bridge.pauseRecomposer(number, false) }
        override fun onActivityResumed(a: android.app.Activity) {}
        override fun onActivityPaused(a: android.app.Activity) {}
        override fun onActivityStopped(a: android.app.Activity) { if (a === activity) Bridge.pauseRecomposer(number, true) }
        override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
        override fun onActivityDestroyed(a: android.app.Activity) { if (a === activity) cancel() }
    }

    init {
        all.put(number, this)
        root.addOnAttachStateChangeListener(this)
        lifecycle?.let {
            if (!it.currentState.isAtLeast(Lifecycle.State.STARTED)) Bridge.pauseRecomposer(number, true)
            it.addObserver(this)
        }
        activity?.application?.registerActivityLifecycleCallbacks(watch)
    }

    fun request() { if (!posted && !cancelled) { posted = true; Choreographer.getInstance().postFrameCallback(this) } }

    override fun doFrame(frameTimeNanos: Long) {
        posted = false
        if (cancelled) return
        ticking = frameTimeNanos
        try { Bridge.tick(number, frameTimeNanos) } finally { ticking = 0 }
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_START -> Bridge.pauseRecomposer(number, false)
            Lifecycle.Event.ON_STOP -> Bridge.pauseRecomposer(number, true)
            Lifecycle.Event.ON_DESTROY -> cancel()
            else -> {}
        }
    }

    override fun onViewAttachedToWindow(v: View) {}
    override fun onViewDetachedFromWindow(v: View) = cancel()

    private fun cancel() {
        if (cancelled) return
        cancelled = true
        root.removeOnAttachStateChangeListener(this)
        lifecycle?.removeObserver(this)
        activity?.application?.unregisterActivityLifecycleCallbacks(watch)
        if (root.compositionContext === this) root.compositionContext = null
        all.remove(number)
        Bridge.cancelRecomposer(number)
    }

    companion object {
        private var lastNumber = 0
        val all = SparseArray<WindowRecomposer>()
        /** The vsync of the recomposer's frame that is running, else 0: a view asked for now draws in this very frame. */
        var ticking = 0L
            private set
    }
}

internal fun Context.readAnimationScale() = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

/**
 * createLifecycleAwareWindowRecomposer's choice of lifecycle: the one the view tree names (a fragment's, a navigation entry's),
 * not the activity's. [moveTo]: 1 made, 2 started, 3 resumed.
 */
internal class ViewTreeLifecycle(private val view: View, private val destroyed: () -> Unit, private val moveTo: (Int) -> Unit) : LifecycleEventObserver {
    private var owner: LifecycleOwner? = null
    /** The view tree's owner is another than the activity: the activity's calls don't count then. */
    val isOwn get() = owner != null

    /** [given]: a ComposeViewContext's owner, which counts even where it is the activity. */
    fun attach(activity: android.app.Activity?, given: LifecycleOwner? = null) {
        detach()
        val found = given ?: view.findViewTreeLifecycleOwner()?.takeIf { it !== activity } ?: return
        owner = found
        found.lifecycle.addObserver(this)
    }

    fun detach() { owner?.lifecycle?.removeObserver(this); owner = null }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_DESTROY) return destroyed()
        val state = source.lifecycle.currentState
        moveTo(if (state.isAtLeast(Lifecycle.State.RESUMED)) 3 else if (state.isAtLeast(Lifecycle.State.STARTED)) 2 else 1)
    }
}
