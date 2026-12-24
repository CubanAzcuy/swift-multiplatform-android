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
// Modified for SwiftMultiplatform: the Android half of AndroidRippleNode; the node itself is in Swift (Ripple.android.swift).
package dev.swiftmultiplatform.material.ripple

import android.graphics.Canvas
import dev.swiftmultiplatform.Bridge

/** The ripples of one content, by the number Swift gave each. */
internal class Ripples(private val container: RippleContainer) {
    private class Node(val id: Int) : RippleHostKey {
        var view: RippleHostView? = null
        override fun onResetRippleHostView() { view = null; Bridge.rippleChanged(id) }
    }
    private val nodes = android.util.SparseArray<Node>()

    fun change(what: Int, id: Int, x: Float, y: Float, w: Int, h: Int, radius: Int, color: Int, bounded: Boolean) {
        when (what) {
            0 -> {
                val n = nodes[id] ?: Node(id).also { nodes.put(id, it) }
                n.view = with(container) { n.getRippleHostView() }.apply { addRipple(x, y, bounded, w, h, radius, color) { Bridge.rippleChanged(id) } }
            }
            1 -> nodes[id]?.view?.removeRipple()
            else -> nodes[id]?.let { nodes.remove(id); with(container) { it.disposeRippleIfNeeded() } }
        }
    }
    fun draw(canvas: Canvas, id: Int, w: Int, h: Int, radius: Int, color: Int) {
        val v = nodes[id]?.view ?: return
        v.setRippleProperties(w, h, radius, color)
        v.draw(canvas)
    }
}
