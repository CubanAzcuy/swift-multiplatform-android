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
// Modified for SwiftMultiplatform: a clip goes to and from Swift as one string (ClipEntry.android.swift).
package dev.swiftmultiplatform.ui.platform

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.Build

/** Label, kinds and items are apart by 1D, their parts by 1F, the items by 1E. Each part of an item begins with what it is. */
internal object ClipDatas {
    private fun plain(s: CharSequence?) = s?.toString()?.filterNot { it in '\u001D'..'\u001F' }

    /** [clip] is null for a drag that hasn't been dropped: Android tells only the kinds until then. */
    fun encode(d: ClipDescription?, clip: ClipData?): String {
        val kinds = if (d == null) emptyList() else (0 until d.mimeTypeCount).map { d.getMimeType(it) }
        val items = if (clip == null) emptyList() else (0 until clip.itemCount).map { i ->
            val item = clip.getItemAt(i)
            listOfNotNull(plain(item.text)?.let { "T$it" }, plain(item.htmlText)?.let { "H$it" }, item.uri?.let { "U$it" }).joinToString("\u001F")
        }
        return listOf(plain(d?.label) ?: "", kinds.joinToString("\u001F"), items.joinToString("\u001E")).joinToString("\u001D")
    }

    fun decode(s: String): ClipData? {
        val (label, kinds, items) = s.split('\u001D', limit = 3).takeIf { it.size == 3 } ?: return null
        val all = items.split('\u001E').map { item ->
            val parts = item.split('\u001F').filter { it.isNotEmpty() }.associate { it[0] to it.substring(1) }
            ClipData.Item(parts['T'], parts['H'], null, parts['U']?.let(Uri::parse))
        }
        return ClipData(ClipDescription(label, kinds.split('\u001F').toTypedArray()), all[0]).apply { all.drop(1).forEach(::addItem) }
    }

    /** Sets the clipboard ("" empties it), or reads it when given null. */
    fun clipboard(m: ClipboardManager, set: String?): String? {
        if (set == null) return m.primaryClip?.let { encode(it.description, it) }
        val clip = if (set.isEmpty()) null else decode(set)
        if (clip != null) m.setPrimaryClip(clip)
        else if (Build.VERSION.SDK_INT >= 28) m.clearPrimaryClip()
        else m.setPrimaryClip(ClipData.newPlainText("", ""))
        return null
    }
}
