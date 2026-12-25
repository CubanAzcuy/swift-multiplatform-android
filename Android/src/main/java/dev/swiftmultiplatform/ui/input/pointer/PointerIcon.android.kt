/*
 * Copyright 2019 The Android Open Source Project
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
// Modified for SwiftMultiplatform: PointerIcon(android.view.PointerIcon): Swift names an icon object by a number.
package dev.swiftmultiplatform.ui.input.pointer

import android.view.PointerIcon

/** The icons an app made itself, by the numbers [add] gave them, above Android's own types. */
object PointerIcons {
    const val FIRST = 0x10000000
    private val icons = ArrayList<PointerIcon>()
    @JvmStatic fun add(icon: Any): Int {
        var i = icons.indexOfFirst { it == icon }
        if (i < 0) { i = icons.size; icons += icon as PointerIcon }
        return FIRST + i
    }
    fun get(number: Int): PointerIcon? = icons.getOrNull(number - FIRST)
}
