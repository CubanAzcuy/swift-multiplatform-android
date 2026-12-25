/*
 * Copyright 2024 The Android Open Source Project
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

// Modified for SwiftMultiplatform: ScrollCapture.android.kt's target too; Swift finds the list and scrolls it, so callbacks of
// the view's frames stand where the coroutine was.
package dev.swiftmultiplatform

import android.graphics.Point
import android.graphics.Rect
import android.os.CancellationSignal
import android.view.ScrollCaptureCallback
import android.view.ScrollCaptureSession
import android.view.ScrollCaptureTarget
import java.util.function.Consumer
import kotlin.math.roundToInt

@androidx.annotation.RequiresApi(31)
internal class ComposeScrollCaptureCallback(private val composeView: ComposeView, private val viewportBoundsInWindow: Rect, private val reverseScrolling: Boolean) : ScrollCaptureCallback {
    /** How far from where it started the content has been scrolled, in pixels. */
    private var scrollAmount = 0f

    override fun onScrollCaptureSearch(signal: CancellationSignal, onReady: Consumer<Rect>) = onReady.accept(Rect(viewportBoundsInWindow))

    override fun onScrollCaptureStart(session: ScrollCaptureSession, signal: CancellationSignal, onReady: Runnable) {
        scrollAmount = 0f
        composeView.mine { Bridge.scrollCaptureSession(true) }
        onReady.run()
    }

    override fun onScrollCaptureImageRequest(session: ScrollCaptureSession, signal: CancellationSignal, captureArea: Rect, onComplete: Consumer<Rect>) {
        // RelativeScroller.scrollRangeToCenter, with isAlwaysScrollDuringScrollCaptureEnabled.
        val target = captureArea.top + (captureArea.bottom - captureArea.top) / 2 - viewportBoundsInWindow.height() / 2
        scrollBy(target - scrollAmount) {
            if (signal.isCanceled) return@scrollBy
            val height = viewportBoundsInWindow.height()
            val offset = scrollAmount.roundToInt()
            val top = (captureArea.top - offset).coerceIn(0, height)
            val bottom = (captureArea.bottom - offset).coerceIn(0, height)
            if (top == bottom) { onComplete.accept(Rect()); return@scrollBy }
            val canvas = session.surface.lockHardwareCanvas()
            try {
                canvas.save()
                canvas.translate(-captureArea.left.toFloat(), -top.toFloat())
                canvas.translate(-viewportBoundsInWindow.left.toFloat(), -viewportBoundsInWindow.top.toFloat())
                composeView.rootView.draw(canvas)
            } finally {
                session.surface.unlockCanvasAndPost(canvas)
            }
            onComplete.accept(Rect(captureArea.left, top + offset, captureArea.right, bottom + offset))
        }
    }

    override fun onScrollCaptureEnd(onReady: Runnable) {
        scrollBy(-scrollAmount) {
            composeView.mine { Bridge.scrollCaptureSession(false) }
            onReady.run()
        }
    }

    /** Scrolls, then calls [then] in the frame after. */
    private fun scrollBy(delta: Float, then: () -> Unit) {
        composeView.mine { Bridge.scrollCaptureBy(if (reverseScrolling) -delta else delta) }
        fun wait(frames: Int) {
            val used = composeView.mine { Bridge.scrollCaptureConsumed() }
            // A view that left its window has no more frames.
            if (used.isNaN() && frames < 120 && composeView.isAttachedToWindow) { composeView.postOnAnimation { wait(frames + 1) }; return }
            if (!used.isNaN()) scrollAmount += if (reverseScrolling) -used else used
            composeView.postOnAnimation(then)
        }
        wait(0)
    }

    companion object {
        /** ScrollCapture.onScrollCaptureSearch: offers the list Swift picked. */
        fun search(view: ComposeView, targets: Consumer<ScrollCaptureTarget>) {
            val w = view.mine { Bridge.scrollCaptureTarget() } ?: return
            val visible = Rect(w[0], w[1], w[2], w[3])
            val origin = IntArray(2).also { view.getLocationInWindow(it) }
            val inWindow = Rect(visible).apply { offset(origin[0], origin[1]) }
            val callback = ComposeScrollCaptureCallback(view, inWindow, w[4] != 0)
            targets.accept(ScrollCaptureTarget(view, visible, Point(inWindow.left, inWindow.top), callback).apply { scrollBounds = inWindow })
        }
    }
}
