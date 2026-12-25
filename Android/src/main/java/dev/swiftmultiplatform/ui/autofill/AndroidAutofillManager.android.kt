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

// Modified for SwiftMultiplatform: the fields are in Swift, which says when one is entered, left, changed or gone. The view
// structure is made from the semantics snapshot (AndroidComposeViewAccessibilityDelegateCompat.populateViewStructure).
// Covers PlatformAutofillManager.android.kt too.
package dev.swiftmultiplatform.ui.autofill

import android.graphics.Rect
import android.util.SparseArray
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ComposeView

/** AutofillUtils.android.kt. */
private const val MAX_AUTOFILL_TEXT_LENGTH = 5000
internal fun trimToSafeLength(text: CharSequence): CharSequence {
    var size = MAX_AUTOFILL_TEXT_LENGTH
    if (text.length <= size) return text
    if (Character.isHighSurrogate(text[size - 1]) && Character.isLowSurrogate(text[size])) size--
    return text.take(size)
}

/** Same number as SemanticsBit.fillData in Swift. */
private const val FillData = 262144

internal class AndroidAutofillManager(private val view: ComposeView) {
    init { view.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_YES }
    private val manager by lazy { view.context.getSystemService(AutofillManager::class.java) }

    /** The numbers are Swift's ImeCall. `b`, `c`, `d`: left, top, and width and height packed. */
    fun call(what: Int, id: Int, b: Int, c: Int, d: Int) {
        val m = manager ?: return
        if (!m.isEnabled) return
        fun bounds(): Rect { this.view.getLocationOnScreen(at); return Rect(at[0] + b, at[1] + c, at[0] + b + (d ushr 16), at[1] + c + (d and 0xffff)) }
        // The window of the focused field: a popup's or dialog's own, or the view.
        val view = view.inputView
        when (what) {
            10 -> m.notifyViewEntered(view, id, bounds())
            11 -> m.notifyViewExited(view, id)
            12 -> Bridge.autofillText()?.let { m.notifyValueChanged(view, id, AutofillValue.forText(trimToSafeLength(it))) }
            13 -> m.requestAutofill(view, id, bounds())
            14 -> m.commit()
            15 -> m.cancel()
            16 -> m.notifyViewVisibilityChanged(view, id, b != 0)   // b: 1 it is on screen, 0 it left
            61 -> m.notifyValueChanged(view, id, AutofillValue.forToggle(b != 0))
        }
    }
    private val at = IntArray(2)

    fun performAutofill(values: SparseArray<AutofillValue>) {
        for (i in 0 until values.size()) {
            val v = values.valueAt(i)
            val value = when {
                v.isText -> v.textValue.toString()
                v.isToggle -> v.toggleValue.toString()
                v.isList -> v.listValue.toString()
                else -> v.dateValue.toString()
            }
            val type = if (v.isText) 1 else if (v.isToggle) 2 else if (v.isList) 3 else 4
            Bridge.semanticsAction(values.keyAt(i), FillData, type.toFloat(), 0f, value)
        }
    }
}
