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
// Modified for SwiftMultiplatform: PlatformMagnifierFactoryApi28Impl and Api29Impl in one, for the magnifiers Magnifier.android.swift describes.
package dev.swiftmultiplatform.foundation

import android.os.Build
import android.util.SparseArray
import android.view.View
import android.widget.Magnifier
import kotlin.math.roundToInt

/** The magnifiers of `Modifier.magnifier` in one view, by the numbers Swift gave them. */
internal class PlatformMagnifiers(private val view: View) {
    private class Shown(val magnifier: Magnifier, val look: List<Float>, val over: View)
    private val all = SparseArray<Shown>()

    /** [v]: source x and y, own center x and y, zoom, width, height, corner radius, elevation, clips. In pixels; NaN and no width are Android's own. */
    fun change(id: Int, v: FloatArray?): Long {
        if (Build.VERSION.SDK_INT < 28) return 0L
        if (v == null) { all[id]?.magnifier?.dismiss(); all.remove(id); return 0L }
        val look = v.slice(5..9)            // the zoom can change while it shows
        // A magnifier copies one window: the popup's or dialog's the finger is on, with places seen from its corner.
        val window = (view as? dev.swiftmultiplatform.ComposeView)?.touchedWindow
        val over: View = window ?: view
        if (window != null) { v[0] -= window.entry.x.toFloat(); v[1] -= window.entry.y.toFloat(); v[2] -= window.entry.x.toFloat(); v[3] -= window.entry.y.toFloat() }
        var s = all[id]
        if (s != null && (s.look != look || s.over !== over)) { s.magnifier.dismiss(); s = null }
        val m = (s ?: Shown(create(v, over), look, over).also { all.put(id, it) }).magnifier
        if (Build.VERSION.SDK_INT >= 29) {
            if (!v[4].isNaN()) m.zoom = v[4]
            if (!v[2].isNaN() && !v[3].isNaN()) m.show(v[0], v[1], v[2], v[3]) else m.show(v[0], v[1])
        } else m.show(v[0], v[1])
        return (m.width.toLong() shl 32) or (m.height.toLong() and 0xffffffffL)
    }

    @androidx.annotation.RequiresApi(28)
    @Suppress("DEPRECATION")
    private fun create(v: FloatArray, over: View): Magnifier = if (Build.VERSION.SDK_INT < 29) Magnifier(over) else Magnifier.Builder(over).run {
        if (v[5] > 0 && v[6] > 0) setSize(v[5].roundToInt(), v[6].roundToInt())
        if (!v[7].isNaN()) setCornerRadius(v[7])
        if (!v[8].isNaN()) setElevation(v[8])
        if (!v[4].isNaN()) setInitialZoom(v[4])
        setClippingEnabled(v[9] != 0f)
        build()
    }

    /** They copy the screen: once more when what was just drawn is there. */
    fun onFrame() {
        if (all.size() != 0 && Build.VERSION.SDK_INT >= 28) view.postOnAnimation { for (i in 0 until all.size()) all.valueAt(i).magnifier.update() }
    }
    fun hide() {
        if (Build.VERSION.SDK_INT >= 28) for (i in 0 until all.size()) all.valueAt(i).magnifier.dismiss()
        all.clear()
    }
}
