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

// Modified for SwiftMultiplatform: the recomposer is Swift's; here is what it needs from the View side.
package dev.swiftmultiplatform

import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner

internal fun Context.readAnimationScale() = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

/**
 * createLifecycleAwareWindowRecomposer's choice of lifecycle: the one the view tree names (a fragment's, a navigation entry's),
 * not the activity's. [moveTo]: 1 made, 2 started, 3 resumed.
 */
internal class ViewTreeLifecycle(private val view: View, private val destroyed: () -> Unit, private val moveTo: (Int) -> Unit) : LifecycleEventObserver {
    private var owner: LifecycleOwner? = null
    /** The view tree's owner is another than the activity: the activity's calls don't count then. */
    val isOwn get() = owner != null

    fun attach(activity: android.app.Activity?) {
        val found = view.findViewTreeLifecycleOwner()?.takeIf { it !== activity } ?: return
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
