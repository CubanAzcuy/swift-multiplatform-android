/*
 * Copyright 2023 The Android Open Source Project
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
// Modified for SwiftMultiplatform: reads the options Swift wrote; no stylus handwriting.
package dev.swiftmultiplatform.foundation.text.input.internal

import android.os.Build
import android.text.InputType
import android.view.inputmethod.EditorInfo

/** The focused field as Swift describes it: `Bridge.imeState` writes these words in this order. */
class ImeState(w: java.nio.IntBuffer) {
    val selMin = w.get(0); val selMax = w.get(1); val selStart = w.get(2); val selEnd = w.get(3)
    val keyboardType = w.get(4); val imeAction = w.get(5); val capitalization = w.get(6)
    val autoCorrect = w.get(7) != 0; val singleLine = w.get(8) != 0
}
/** Same numbers as the Swift enums' cases in `imeState`; 10 to 25 are Compose's own KeyboardType numbers. */
private object Keyboard { const val ASCII = 1; const val NUMBER = 2; const val PHONE = 3; const val URI = 4; const val EMAIL = 5; const val PASSWORD = 6; const val NUMBER_PASSWORD = 7; const val DECIMAL = 8 }

fun EditorInfo.update(text: CharSequence, s: ImeState, strings: List<String> = emptyList()) {
    imeOptions = when (s.imeAction) {
        0 -> if (s.singleLine) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_UNSPECIFIED
        1 -> EditorInfo.IME_ACTION_NONE
        2 -> EditorInfo.IME_ACTION_GO
        3 -> EditorInfo.IME_ACTION_SEARCH
        4 -> EditorInfo.IME_ACTION_SEND
        5 -> EditorInfo.IME_ACTION_PREVIOUS
        6 -> EditorInfo.IME_ACTION_NEXT
        else -> EditorInfo.IME_ACTION_DONE
    }
    strings.getOrNull(0)?.takeIf { it.isNotEmpty() }?.let { privateImeOptions = it }
    hintLocales = strings.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { android.os.LocaleList.forLanguageTags(it) }
    if (strings.getOrNull(2) == "1") contentMimeTypes = arrayOf("*/*", "image/*", "video/*")
    inputType = when (s.keyboardType) {
        Keyboard.ASCII -> { imeOptions = imeOptions or EditorInfo.IME_FLAG_FORCE_ASCII; InputType.TYPE_CLASS_TEXT }
        Keyboard.NUMBER -> InputType.TYPE_CLASS_NUMBER
        Keyboard.PHONE -> InputType.TYPE_CLASS_PHONE
        Keyboard.URI -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        Keyboard.EMAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        Keyboard.PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        Keyboard.NUMBER_PASSWORD -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        Keyboard.DECIMAL -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        10 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        11 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
        12 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
        13 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT
        14 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE
        15 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE
        16 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER
        17 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PHONETIC
        18 -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL
        19 -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
        20 -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        21 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        22 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        23 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD or InputType.TYPE_NUMBER_FLAG_DECIMAL
        24 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD or InputType.TYPE_NUMBER_FLAG_SIGNED
        25 -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        else -> InputType.TYPE_CLASS_TEXT
    }
    if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT) {
        if (!s.singleLine) {
            inputType = inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            if (s.imeAction == 0) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        when (s.capitalization) {
            1 -> inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            2 -> inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            3 -> inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        if (s.autoCorrect) inputType = inputType or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        // EditorInfo.TYPE_TEXT_FLAG_ENABLE_TEXT_SUGGESTION_SELECTED, new in Android 17: read by name, so this builds with older SDKs.
        if (Build.VERSION.SDK_INT >= 37) suggestionSelected?.let { inputType = inputType or it }
    }
    initialSelStart = s.selStart
    initialSelEnd = s.selEnd
    androidx.core.view.inputmethod.EditorInfoCompat.setInitialSurroundingText(this, text)
    imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_FULLSCREEN
    // shouldEnableStylusHandwriting: not for passwords.
    val handwriting = Build.VERSION.SDK_INT >= 34 && s.keyboardType !in intArrayOf(Keyboard.PASSWORD, Keyboard.NUMBER_PASSWORD, 10, 23, 24, 25)
    if (Build.VERSION.SDK_INT >= 35) isStylusHandwritingEnabled = handwriting
    // EditorInfoCompat.setStylusHandwritingEnabled, which core 1.8.0 does not have: the flag keyboards read below Android 15.
    (extras ?: android.os.Bundle().also { extras = it }).putBoolean("androidx.core.view.inputmethod.EditorInfoCompat.STYLUS_HANDWRITING_ENABLED", handwriting)
    if (Build.VERSION.SDK_INT >= 34 && handwriting) HandwritingEditorInfo.setGestures(this)
}
@androidx.annotation.RequiresApi(34)
private object HandwritingEditorInfo {
    fun setGestures(info: EditorInfo) {
        info.supportedHandwritingGestures = listOf(
            android.view.inputmethod.SelectGesture::class.java, android.view.inputmethod.DeleteGesture::class.java,
            android.view.inputmethod.SelectRangeGesture::class.java, android.view.inputmethod.DeleteRangeGesture::class.java,
            android.view.inputmethod.JoinOrSplitGesture::class.java, android.view.inputmethod.InsertGesture::class.java,
            android.view.inputmethod.RemoveSpaceGesture::class.java,
        )
        info.supportedHandwritingGesturePreviews = setOf(
            android.view.inputmethod.SelectGesture::class.java, android.view.inputmethod.DeleteGesture::class.java,
            android.view.inputmethod.SelectRangeGesture::class.java, android.view.inputmethod.DeleteRangeGesture::class.java,
        )
    }
}
private val suggestionSelected: Int? by lazy {
    listOf(EditorInfo::class.java, InputType::class.java).firstNotNullOfOrNull { c -> runCatching { c.getField("TYPE_TEXT_FLAG_ENABLE_TEXT_SUGGESTION_SELECTED").getInt(null) }.getOrNull() }
}
