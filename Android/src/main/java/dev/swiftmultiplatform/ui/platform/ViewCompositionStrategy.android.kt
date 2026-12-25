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

// Modified for SwiftMultiplatform: installed on our ComposeView, which is Compose's ComposeView and AndroidComposeView in one.
package dev.swiftmultiplatform.ui.platform

import android.view.View
import androidx.customview.poolingcontainer.PoolingContainerListener
import androidx.customview.poolingcontainer.addPoolingContainerListener
import androidx.customview.poolingcontainer.isWithinPoolingContainer
import androidx.customview.poolingcontainer.removePoolingContainerListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import dev.swiftmultiplatform.ComposeView

/** When a ComposeView's content ends. */
interface ViewCompositionStrategy {
    /** Sets the view up and returns what undoes that. */
    fun installFor(view: ComposeView): () -> Unit

    companion object {
        val Default: ViewCompositionStrategy get() = DisposeOnDetachedFromWindowOrReleasedFromPool
    }

    /** When the view leaves its window, or, in a pooling container (a RecyclerView), when that lets it go. */
    object DisposeOnDetachedFromWindowOrReleasedFromPool : ViewCompositionStrategy {
        override fun installFor(view: ComposeView): () -> Unit {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { if (!view.isWithinPoolingContainer) view.disposeComposition() }
            }
            view.addOnAttachStateChangeListener(listener)
            val pooling = PoolingContainerListener { view.disposeComposition() }
            view.addPoolingContainerListener(pooling)
            return { view.removeOnAttachStateChangeListener(listener); view.removePoolingContainerListener(pooling) }
        }
    }

    object DisposeOnDetachedFromWindow : ViewCompositionStrategy {
        override fun installFor(view: ComposeView): () -> Unit {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { view.disposeComposition() }
            }
            view.addOnAttachStateChangeListener(listener)
            return { view.removeOnAttachStateChangeListener(listener) }
        }
    }

    class DisposeOnLifecycleDestroyed(private val lifecycle: Lifecycle) : ViewCompositionStrategy {
        constructor(lifecycleOwner: LifecycleOwner) : this(lifecycleOwner.lifecycle)
        override fun installFor(view: ComposeView): () -> Unit = installForLifecycle(view, lifecycle)
    }

    /** When the view tree's lifecycle is destroyed: a Fragment's views keep their content while detached. */
    object DisposeOnViewTreeLifecycleDestroyed : ViewCompositionStrategy {
        override fun installFor(view: ComposeView): () -> Unit {
            fun owner() = checkNotNull(view.findViewTreeLifecycleOwner()) { "View tree for $view has no ViewTreeLifecycleOwner" }
            if (view.isAttachedToWindow) return installForLifecycle(view, owner().lifecycle)
            var disposer: () -> Unit
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    disposer = installForLifecycle(view, owner().lifecycle)
                    view.removeOnAttachStateChangeListener(this)
                }
                override fun onViewDetachedFromWindow(v: View) {}
            }
            view.addOnAttachStateChangeListener(listener)
            disposer = { view.removeOnAttachStateChangeListener(listener) }
            return { disposer() }
        }
    }
}

private fun installForLifecycle(view: ComposeView, lifecycle: Lifecycle): () -> Unit {
    check(lifecycle.currentState > Lifecycle.State.DESTROYED) {
        "Cannot configure $view to disposeComposition at Lifecycle ON_DESTROY: $lifecycle is already destroyed"
    }
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) view.disposeComposition() }
    lifecycle.addObserver(observer)
    return { lifecycle.removeObserver(observer) }
}
