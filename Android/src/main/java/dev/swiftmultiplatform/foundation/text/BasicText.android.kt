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
// Modified for SwiftMultiplatform: the composable and the local are Swift's (BasicText.android.swift), which also makes the
// text and its paint (Bridge.measureTextInBackground); here they are only measured.
package dev.swiftmultiplatform.foundation.text

import android.os.Build
import android.os.Trace
import android.text.BoringLayout
import android.text.Layout
import android.text.TextDirectionHeuristic
import android.text.TextPaint
import java.text.BreakIterator
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** [s] and [p] belong to the background thread from here on. */
internal fun backgroundTextMeasurement(executor: Executor, s: CharSequence, p: TextPaint, direction: TextDirectionHeuristic) {
    try {
        executor.execute {
            Trace.beginSection("BackgroundTextMeasurement")
            try {
                // maxIntrinsicWidth (LayoutIntrinsics) premeasures all words in the given text. This warms
                // the platform word layout cache so that when the UI thread starts
                // measuring the Text composable, the text layout would be faster.
                val boring = if (Build.VERSION.SDK_INT >= 33) BoringLayout.isBoring(s, p, direction, true, null)
                    else if (direction.isRtl(s, 0, s.length)) null else BoringLayout.isBoring(s, p)
                if (boring == null) Layout.getDesiredWidth(s, p)
                // BreakIterator initialization caches an instance of BreakIteratorCache in
                // `android.icu.text`. We warm this cache once on the background thread.
                warmBreakIteratorCache()
            } finally {
                Trace.endSection()
            }
        }
    } catch (_: RejectedExecutionException) {}
}

internal val isBreakIteratorWarmed: AtomicBoolean = AtomicBoolean(false)

/**
 * BreakIterator initialization creates a BreakIterator which in turn initializes and caches an
 * instance of BreakIteratorCache in `android.icu.text`. We initialize this once on the background
 * thread to avoid paying the minIntrinsicWidth calculation cost on every text prefetch job.
 */
private fun warmBreakIteratorCache() {
    if (!isBreakIteratorWarmed.get() && isBreakIteratorWarmed.compareAndSet(false, true)) {
        BreakIterator.getLineInstance()
    }
}
