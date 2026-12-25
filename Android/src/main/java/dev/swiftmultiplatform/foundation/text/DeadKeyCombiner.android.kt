/*
 * Copyright 2022 The Android Open Source Project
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
// Modified for SwiftMultiplatform: takes Android's KeyEvent; keys that write nothing (Shift) leave a dead key waiting.
package dev.swiftmultiplatform.foundation.text

import android.view.KeyCharacterMap
import android.view.KeyEvent

/** Joins a dead key (an accent) with the letter typed after it. */
internal class DeadKeyCombiner {
    private var deadKeyCode: Int? = null
    private var field = 0

    /** The character the key writes; 0 for none, and for a dead key that waits for its letter. */
    fun consume(event: KeyEvent): Int {
        // Compose has one in each field's key input: an accent doesn't go with the focus to another field.
        val now = dev.swiftmultiplatform.Bridge.fieldId()
        if (now != field) { field = now; deadKeyCode = null }
        val codePoint = event.unicodeChar
        if (codePoint == 0) return 0
        if (codePoint and KeyCharacterMap.COMBINING_ACCENT != 0) {
            deadKeyCode = codePoint and KeyCharacterMap.COMBINING_ACCENT_MASK
            return 0
        }
        val dead = deadKeyCode ?: return codePoint
        deadKeyCode = null
        return KeyCharacterMap.getDeadChar(dead, codePoint).takeUnless { it == 0 } ?: codePoint
    }
}
