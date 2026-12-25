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

// Modified for SwiftMultiplatform: the controller half of WindowInsetsNestedScrollConnection; the scrolling is in Swift.
package dev.swiftmultiplatform

import android.os.Build
import android.os.CancellationSignal
import android.view.WindowInsets
import android.view.WindowInsetsAnimationControlListener
import android.view.WindowInsetsAnimationController
import androidx.annotation.RequiresApi

/** The control of the keyboard's animation that Swift's `Modifier.imeNestedScroll` moves. Insets are in pixels, at the bottom. */
internal class ImeInsetsControl(private val view: ComposeView) {
    private var listener: Any? = null

    fun call(what: Int, value: Int): Int = if (Build.VERSION.SDK_INT >= 30) on30(what, value) else 0

    @RequiresApi(30)
    private fun on30(what: Int, value: Int): Int {
        val l = listener as Listener? ?: Listener().also { listener = it }
        val c = l.controller
        when (what) {
            SUPPORTED -> return 1
            REQUEST -> l.request()
            HAS_CONTROLLER -> return if (c != null) 1 else 0
            HIDDEN -> return c?.hiddenStateInsets?.bottom ?: 0
            SHOWN -> return c?.shownStateInsets?.bottom ?: 0
            CURRENT -> return c?.currentInsets?.bottom ?: 0
            SET -> c?.let {
                val now = it.currentInsets
                it.setInsetsAndAlpha(android.graphics.Insets.of(now.left, now.top, now.right, value), 1f, 0f)
            }
            FINISH -> { l.controller = null; c?.finish(value != 0) }
            DISPOSE -> {
                l.controller = null
                c?.finish(c.currentInsets != c.hiddenStateInsets)
            }
        }
        return 0
    }

    @RequiresApi(30)
    private inner class Listener : WindowInsetsAnimationControlListener {
        var controller: WindowInsetsAnimationController? = null
        private var requested = false
        private val cancellationSignal = CancellationSignal()

        fun request() {
            if (requested) return
            requested = true
            // -1: a duration the system doesn't time out, as the finger sets the pace.
            view.windowInsetsController?.controlWindowInsetsAnimation(WindowInsets.Type.ime(), -1, null, cancellationSignal, this)
        }
        override fun onReady(controller: WindowInsetsAnimationController, types: Int) {
            this.controller = controller
            requested = false
            Bridge.imeControlChanged(view.number, true)
        }
        override fun onFinished(controller: WindowInsetsAnimationController) = ended()
        override fun onCancelled(controller: WindowInsetsAnimationController?) = ended()
        private fun ended() {
            val c = controller
            if (c?.isReady == true) c.finish(view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)
            controller = null
            requested = false
            Bridge.imeControlChanged(view.number, false)
        }
    }

    private companion object {
        const val SUPPORTED = 0
        const val REQUEST = 1
        const val HAS_CONTROLLER = 2
        const val HIDDEN = 3
        const val SHOWN = 4
        const val CURRENT = 5
        const val SET = 6
        const val FINISH = 7
        const val DISPOSE = 8
    }
}
