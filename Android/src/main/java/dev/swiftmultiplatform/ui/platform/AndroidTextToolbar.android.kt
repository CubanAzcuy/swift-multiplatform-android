/*
 * Copyright 2025 The Android Open Source Project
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
// Modified for SwiftMultiplatform: the toolbar is asked for from Swift (AndroidTextToolbar.android.swift), which keeps what the items
// do. Covers actionmodecallback/TextActionModeCallback.android.kt and FloatingTextActionModeCallback too.
package dev.swiftmultiplatform.ui.platform

import android.graphics.Rect
import android.os.Build
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import dev.swiftmultiplatform.Bridge

/** Copy, paste, cut, select all, autofill: the order, and the numbers Swift knows them by. */
private val Items = intArrayOf(android.R.id.copy, android.R.id.paste, android.R.id.cut, android.R.id.selectAll, android.R.id.autofill)
private val Titles = intArrayOf(android.R.string.copy, android.R.string.paste, android.R.string.cut, android.R.string.selectAll, android.R.string.autofill)

internal class AndroidTextToolbar(private val chose: (Int) -> Unit) : ActionMode.Callback2() {
    private var actionMode: ActionMode? = null
    private val rect = Rect()
    private var items = 0
    private var origin = 0 to 0

    /** `view`: the one the text is in, `left`, `top` in it; `size`: width and height packed. No items hides it. */
    fun show(view: View, items: Int, left: Int, top: Int, size: Int) {
        this.items = items
        if (items == 0) { actionMode?.finish(); actionMode = null; return }
        rect.set(left, top, left + (size ushr 16), top + (size and 0xffff))
        val mode = actionMode
        if (mode == null) actionMode = view.startActionMode(this, ActionMode.TYPE_FLOATING)
        else { mode.invalidate(); mode.invalidateContentRect() }
        if (actionMode == null) chose(-1)
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean { update(menu); return true }
    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean { update(menu); return true }
    private fun update(menu: Menu) {
        for (i in Items.indices) {
            val wanted = items and (1 shl i) != 0 && (Items[i] != android.R.id.autofill || Build.VERSION.SDK_INT >= 26)
            if (!wanted) menu.removeItem(Items[i])
            else if (menu.findItem(Items[i]) == null) menu.add(0, Items[i], i, Titles[i]).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
    }
    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        val i = Items.indexOf(item.itemId)
        if (i < 0) return false
        chose(i)
        mode.finish()
        return true
    }
    override fun onDestroyActionMode(mode: ActionMode) {
        if (mode !== actionMode) return
        actionMode = null
        chose(-1)
    }
    override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) = outRect.set(rect)
}
