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
// Modified for SwiftMultiplatform: material3 adaptive's collectFoldingFeaturesAsState as a listener whose folds go to Swift with the window's size.

package dev.swiftmultiplatform.window

import android.app.Activity
import android.view.View
import androidx.core.util.Consumer
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo

internal class FoldingFeatures(private val view: View, private val changed: () -> Unit) : Consumer<WindowLayoutInfo> {
    private var features = emptyList<FoldingFeature>()
    private var tracker: WindowInfoTrackerCallbackAdapter? = null

    fun start(activity: Activity) {
        stop()
        tracker = WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(activity))
            .also { it.addWindowLayoutInfoListener(activity, activity.mainExecutor, this) }
    }
    fun stop() { tracker?.removeWindowLayoutInfoListener(this); tracker = null }

    override fun accept(value: WindowLayoutInfo) {
        val new = value.displayFeatures.filterIsInstance<FoldingFeature>()
        if (new != features) { features = new; changed() }
    }

    /** Five ints a fold: its bounds in the view's pixels, then vertical 1, half opened 2, separating 4, occluding 8. */
    fun words(): IntArray {
        if (features.isEmpty()) return IntArray(0)
        val at = IntArray(2); view.getLocationInWindow(at)
        val out = IntArray(features.size * 5)
        features.forEachIndexed { i, f ->
            var bits = 0
            if (f.orientation == FoldingFeature.Orientation.VERTICAL) bits = bits or 1
            if (f.state == FoldingFeature.State.HALF_OPENED) bits = bits or 2
            if (f.isSeparating) bits = bits or 4
            if (f.occlusionType == FoldingFeature.OcclusionType.FULL) bits = bits or 8
            out[i * 5] = f.bounds.left - at[0]; out[i * 5 + 1] = f.bounds.top - at[1]
            out[i * 5 + 2] = f.bounds.right - at[0]; out[i * 5 + 3] = f.bounds.bottom - at[1]
            out[i * 5 + 4] = bits
        }
        return out
    }
}
