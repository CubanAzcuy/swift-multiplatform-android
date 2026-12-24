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

// Modified for SwiftMultiplatform: getFeedbackConstantOrFallback in Kotlin, for Android 10 and later.
package dev.swiftmultiplatform

import android.os.Build

/** The numbers are android.view.HapticFeedbackConstants; older versions get the nearest they have. */
internal fun feedbackConstantOrFallback(constant: Int): Int {
    var c = constant
    if (Build.VERSION.SDK_INT < 34) when (c) {
        25 -> c = 0                 // DRAG_START: LONG_PRESS
        21, 26, 23 -> c = 6         // TOGGLE_ON, SEGMENT_TICK, GESTURE_THRESHOLD_ACTIVATE: CONTEXT_CLICK
        22, 27, 24 -> c = 4         // TOGGLE_OFF, SEGMENT_FREQUENT_TICK, GESTURE_THRESHOLD_DEACTIVATE: CLOCK_TICK
    }
    if (Build.VERSION.SDK_INT < 30) when (c) {
        17 -> c = 0                 // REJECT: LONG_PRESS
        16, 12 -> c = 1             // CONFIRM, GESTURE_START: VIRTUAL_KEY
        13 -> c = 6                 // GESTURE_END: CONTEXT_CLICK
    }
    return c
}
