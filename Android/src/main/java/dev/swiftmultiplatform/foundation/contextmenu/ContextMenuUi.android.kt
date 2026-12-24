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
// Modified for SwiftMultiplatform: the colours go to Swift as four numbers (0: not in the theme).
package dev.swiftmultiplatform.foundation.contextmenu

import android.R
import android.content.Context

/** Background, text and disabled text of the platform's popup menu. */
fun computeContextMenuColors(context: Context): String {
    var a = context.obtainStyledAttributes(R.style.Widget_PopupMenu, intArrayOf(R.attr.colorBackground))
    val background = a.getColor(0, 0)
    a.recycle()
    a = context.obtainStyledAttributes(R.style.TextAppearance_Widget_PopupMenu_Large, intArrayOf(R.attr.textColorPrimary))
    val text = a.getColorStateList(0)
    a.recycle()
    val enabled = text?.getColorForState(intArrayOf(R.attr.state_enabled), 0) ?: 0
    val disabled = text?.getColorForState(intArrayOf(-R.attr.state_enabled), 0) ?: 0
    return "$background $enabled $disabled 0"
}
