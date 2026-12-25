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

// Modified for SwiftMultiplatform: the clock that waits is Swift's; this hands it Choreographer's frames, one for each request.
package dev.swiftmultiplatform

import android.view.Choreographer
import android.view.View
import android.view.animation.AnimationUtils

/**
 * [schedule] asks for one frame. A view that shows draws in it; one that doesn't (invisible, no size) still gets its frame
 * through [undrawn], as Compose's frame clock ticks without a draw.
 */
internal class AndroidUiFrameClock(private val view: View, private val ahead: () -> Boolean, private val undrawn: () -> Unit) : Choreographer.FrameCallback {
    private val choreographer = Choreographer.getInstance()
    @Volatile private var posted = false
    private var vsync = 0L
    private var last = 0L

    fun schedule() { if (!posted) { posted = true; choreographer.postFrameCallback(this) } }
    /** A draw asked for by the window's recomposer in the frame of [frameTimeNanos], without a callback of this view's. */
    fun at(frameTimeNanos: Long) { vsync = frameTimeNanos }

    override fun doFrame(frameTimeNanos: Long) {
        posted = false; vsync = frameTimeNanos
        // With popups in windows of their own, the frame is made before any window draws.
        val first = ahead()
        if (first) undrawn()
        if (view.isShown && view.width > 0 && view.height > 0) view.invalidate() else if (!first) undrawn()
    }

    /** The vsync's time for the frame now running; a draw nobody asked a frame for takes the animation clock's, never backwards. */
    fun frameTimeNanos(): Long {
        last = if (vsync > last) vsync else maxOf(last, AnimationUtils.currentAnimationTimeMillis() * 1_000_000)
        return last
    }
}
