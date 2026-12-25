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
// From androidx.compose.foundation 1.12.1, with parts of TextFieldSelectionState, ProcessText and PlatformSelectionBehaviors.
// Changed here: Swift says when to show it, where, and which editing items it has.
package dev.swiftmultiplatform.foundation.text.contextmenu.internal

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.LocaleList
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.textclassifier.TextClassification
import android.view.textclassifier.TextClassificationContext
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView
import java.util.concurrent.Executors

/** Android's floating toolbar for the focused field. */
class AndroidTextContextMenuToolbarProvider(private val view: ComposeView) {
    private var mode: ActionMode? = null
    private var rect = RectF()
    private var origin = 0 to 0
    private var items = 0
    private var extra = emptyList<String>()
    /** Asked for, also when Android or a choice from the menu closed it since. */
    private var wanted = false
    private var text = ""; private var min = 0; private var max = 0

    fun show(at: RectF, which: Int) {
        val moved = at != rect
        rect = at; items = which; extra = view.mine { Bridge.textMenuItems() }
        val s = view.mine { Bridge.imeText() }; val st = view.mine { Bridge.imeState() }
        val changed = s != text || st.selMin != min || st.selMax != max
        text = s; min = st.selMin; max = st.selMax
        if (!wanted) { wanted = true; // In the window that has the field, or it would be under a dialog. The rectangle is told in that window's view.
            origin = view.inputOrigin; mode = view.inputView.startActionMode(callback, ActionMode.TYPE_FLOATING); classify() }
        else mode?.let { if (changed) { classify(); it.invalidate() } else it.invalidate(); if (moved) it.invalidateContentRect() }
    }
    fun hide() { wanted = false; mode?.finish(); mode = null }

    private val callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean { fill(menu); return menu.size() > 0 }
        override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean = fill(menu)
        override fun onActionItemClicked(m: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(m: ActionMode) { if (mode === m) mode = null }
        override fun onGetContentRect(m: ActionMode, v: View?, out: Rect) {
            val (x, y) = origin
            out.set(rect.left.toInt() - x, rect.top.toInt() - y, rect.right.toInt() - x, rect.bottom.toInt() - y)
        }
    }
    private var filled: List<Any?>? = null
    private fun fill(menu: Menu): Boolean {
        val known = classified?.takeIf { it.text == text && it.min == min && it.max == max }
        val now = listOf(items, text, min, max, known, canPaste(), extra)
        if (menu.size() > 0 && now == filled) return false
        filled = now
        menu.clear()
        var order = 1
        (known?.actions?.firstOrNull() ?: known?.legacy)?.let { assist(menu, order++, true, it) }
        fun edit(bit: Int, id: Int, title: Int) {
            if (items and (1 shl bit) == 0) return
            menu.add(2, id, order++, title).apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS); setOnMenuItemClickListener { if (bit != 3) mode?.finish(); view.mine { Bridge.menu(bit) }; true } }
        }
        edit(0, android.R.id.cut, android.R.string.cut)
        edit(1, android.R.id.copy, android.R.string.copy)
        if (canPaste()) edit(2, android.R.id.paste, android.R.string.paste)
        edit(3, android.R.id.selectAll, android.R.string.selectAll)
        edit(4, android.R.id.autofill, android.R.string.autofill)
        known?.actions?.drop(1)?.forEach { assist(menu, order++, false, it) }
        if (min != max && text.isNotEmpty()) for (r in processors()) {
            menu.add(3, order, order++, r.loadLabel(view.context.packageManager).toString()).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    val i = processText().putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, items and 1 != 0 || items and 4 != 0).putExtra(Intent.EXTRA_PROCESS_TEXT, text.substring(min, max)).setClassName(r.activityInfo.packageName, r.activityInfo.name)
                    view.context.startActivity(i); mode?.finish(); true
                }
            }
        }
        extra.forEachIndexed { i, label ->
            menu.add(4, Menu.NONE, order++, label).apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS); setOnMenuItemClickListener { view.mine { Bridge.menu(100 + i) }; true } }
        }
        return true
    }
    /** Looks at the kind of content only: reading it would show "pasted from your clipboard". */
    private fun canPaste() = view.context.getSystemService(ClipboardManager::class.java).let { it.hasPrimaryClip() && it.primaryClipDescription?.hasMimeType("text/*") == true }

    // Other apps' items: translate, search and so on.
    private fun processText() = Intent().setAction(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
    private fun processors() = view.context.let { c ->
        c.packageManager.queryIntentActivities(processText(), 0).filter {
            val a = it.activityInfo
            c.packageName == a.packageName || a.exported && (a.permission == null || c.checkSelfPermission(a.permission) == PackageManager.PERMISSION_GRANTED)
        }
    }

    // What Android recognises in the selection: call, open a map and so on.
    private class Action(val title: CharSequence, val icon: Drawable?, val intent: PendingIntent)
    /** [legacy]: the one item of a classification that has a label and an intent but no actions. */
    private class Classified(val text: String, val min: Int, val max: Int, val actions: List<Action>, val legacy: Action?)
    private var classified: Classified? = null
    private val worker by lazy { Executors.newSingleThreadExecutor() }
    private fun classify() {
        if (Build.VERSION.SDK_INT < 28 || min == max || text.isEmpty() || items and 2 == 0) return
        val t = text; val a = min; val b = max; val c = view.context
        val type = if (view.mine { Bridge.hasField() }) TextClassifier.WIDGET_TYPE_EDITTEXT else TextClassifier.WIDGET_TYPE_TEXTVIEW
        if (classified?.let { it.text == t && it.min == a && it.max == b } == true) return
        worker.execute {
            val r = runCatching {
                val s = c.getSystemService(TextClassificationManager::class.java)
                    .createTextClassificationSession(TextClassificationContext.Builder(c.packageName, type).build())
                val k = s.classifyText(TextClassification.Request.Builder(t, a, b).setDefaultLocales(LocaleList.getDefault()).build())
                s.destroy()
                @Suppress("DEPRECATION")
                val legacy = k.intent?.takeIf { k.actions.isEmpty() && !k.label.isNullOrEmpty() }?.let {
                    Action(k.label!!, k.icon, PendingIntent.getActivity(c, k.text.hashCode(), it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                }
                Classified(t, a, b, k.actions.mapIndexed { i, x -> Action(x.title, if (i == 0 || x.shouldShowIcon()) x.icon.loadDrawable(c) else null, x.actionIntent) }, legacy)
            }.getOrNull() ?: return@execute
            view.post { classified = r; if ((r.actions.isNotEmpty() || r.legacy != null) && r.text == text && r.min == min && r.max == max) mode?.invalidate() }
        }
    }
    private fun assist(menu: Menu, order: Int, first: Boolean, a: Action) {
        val item = menu.add(android.R.id.textAssist, if (first) android.R.id.textAssist else Menu.NONE, order, a.title)
        item.setShowAsAction(if (first) MenuItem.SHOW_AS_ACTION_ALWAYS else MenuItem.SHOW_AS_ACTION_NEVER)
        if (a.icon != null) item.icon = a.icon
        item.setOnMenuItemClickListener {
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    @Suppress("DEPRECATION")
                    val start = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    a.intent.send(ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(start).toBundle())
                } else a.intent.send()
            }
            true
        }
    }
}
