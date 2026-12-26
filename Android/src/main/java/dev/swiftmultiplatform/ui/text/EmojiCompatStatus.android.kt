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
// Modified for SwiftMultiplatform: ui-text's EmojiCompatStatus and the EmojiCompat calls of createCharSequence, the text field's
// EditorInfo and the word iterator, in one place. emoji2 is an optional dependency: without it nothing here does anything.
package dev.swiftmultiplatform.ui.text

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.view.inputmethod.EditorInfo
import androidx.emoji2.text.EmojiCompat
import dev.swiftmultiplatform.Bridge

internal object EmojiCompatStatus {
    private val present by lazy { try { Class.forName("androidx.emoji2.text.EmojiCompat"); true } catch (_: ClassNotFoundException) { false } }

    /**
     * [plain] with EmojiSpans over the emoji the phone's own font can't draw ([all]: over every emoji), where the app has
     * configured EmojiCompat and it has loaded; [plain] itself otherwise. While it is still loading, [wait] tells Swift to lay
     * the text out again when it is done.
     */
    fun process(plain: String, all: Boolean, wait: Boolean): CharSequence =
        if (present && mayHaveEmoji(plain)) Loaded.process(plain, all, wait) else plain

    /** A quick look before EmojiCompat's own: ordinary text has none of these. */
    private fun mayHaveEmoji(s: String): Boolean {
        for (i in 0 until s.length) {
            val c = s[i]
            if (c < '\u00A9') continue
            if (c == '\u00A9' || c == '\u00AE' || c in '\u203C'..'\u3299' || c in '\uD800'..'\uDFFF' || c == '\uFE0F') return true
        }
        return false
    }

    /** PlaceholderExtensions: an inline content takes its place from the emoji under it. */
    fun withoutEmoji(s: android.text.Spannable, start: Int, end: Int) { if (present) Loaded.withoutEmoji(s, start, end) }

    fun updateEditorInfo(info: EditorInfo) { if (present) Loaded.updateEditorInfo(info) }

    /**
     * Whether an emoji starts at or covers [offset]: one that EmojiCompat knows, or the phone's own Unicode data where there is no
     * EmojiCompat that has loaded (an app of Compose's always brings emoji2, ours need not).
     */
    fun isEmojiAt(text: CharSequence, offset: Int): Boolean = (if (present) Loaded.isEmojiAt(text, offset) else null) ?: isSystemEmojiAt(text, offset)

    private fun isSystemEmojiAt(text: CharSequence, offset: Int): Boolean {
        var at = offset
        // What joins or follows belongs to the emoji before it: a joiner, the emoji form, a key's frame, a skin tone.
        while (at >= 0) {
            if (at > 0 && Character.isLowSurrogate(text[at]) && Character.isHighSurrogate(text[at - 1])) at--
            val c = Character.codePointAt(text, at)
            if (c != 0x200D && c != 0xFE0F && c != 0x20E3) {
                if (UCharacter.hasBinaryProperty(c, UProperty.EMOJI_PRESENTATION)) return true
                val next = at + Character.charCount(c)
                return UCharacter.hasBinaryProperty(c, UProperty.EXTENDED_PICTOGRAPHIC) &&
                    ((next < text.length && text[next] == '\uFE0F') || (at > 0 && text[at - 1] == '\u200D'))
            }
            at--
        }
        return false
    }

    /** Apart, so that no class of emoji2's is looked for in an app without it. */
    private object Loaded {
        private var waiting = false

        fun process(plain: String, all: Boolean, wait: Boolean): CharSequence {
            if (!EmojiCompat.isConfigured()) return plain
            val emoji = EmojiCompat.get()
            return when (emoji.loadState) {
                EmojiCompat.LOAD_STATE_SUCCEEDED -> emoji.process(plain, 0, plain.length, Int.MAX_VALUE,
                    if (all) EmojiCompat.REPLACE_STRATEGY_ALL else EmojiCompat.REPLACE_STRATEGY_DEFAULT) ?: plain
                EmojiCompat.LOAD_STATE_FAILED -> plain
                else -> { if (wait) watch(emoji); plain }
            }
        }

        private fun watch(emoji: EmojiCompat) {
            if (waiting) return
            waiting = true
            Bridge.emojiState(false)
            emoji.registerInitCallback(object : EmojiCompat.InitCallback() {
                override fun onInitialized() = Bridge.emojiState(true)
                override fun onFailed(throwable: Throwable?) = Bridge.emojiState(true)
            })
        }

        fun withoutEmoji(s: android.text.Spannable, start: Int, end: Int) {
            if (start >= 0 && start <= end && end <= s.length) s.getSpans(start, end, androidx.emoji2.text.EmojiSpan::class.java).forEach(s::removeSpan)
        }

        fun updateEditorInfo(info: EditorInfo) { if (EmojiCompat.isConfigured()) EmojiCompat.get().updateEditorInfo(info) }

        /** Null while EmojiCompat can't say. */
        fun isEmojiAt(text: CharSequence, offset: Int): Boolean? {
            if (!EmojiCompat.isConfigured()) return null
            val emoji = EmojiCompat.get()
            return if (emoji.loadState == EmojiCompat.LOAD_STATE_SUCCEEDED) emoji.getEmojiStart(text, offset) != -1 else null
        }
    }
}
