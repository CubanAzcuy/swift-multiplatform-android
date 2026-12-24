/*
 * Copyright 2026 The Android Open Source Project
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
// Modified for SwiftMultiplatform: the answers go to Swift as bits with the window.
package dev.swiftmultiplatform.ui.adaptive

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.MotionEvent

private const val FINE = 0
private const val COARSE = 1
private const val BLUNT = 2
private const val NONE = 3

/** From the 12th bit on, as Swift's AndroidDeviceFacts: microphone, camera, car or dock, two bits of pointer, keyboard. */
internal fun deviceFacts(context: Context, docked: Boolean): Int {
    val p = context.packageManager; val devices = context.getSystemService(InputManager::class.java)
    var f = resolvePointerPrecision(devices) shl 3
    if (p.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) f = f or 1
    if (p.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) f = f or 2
    if (docked || p.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) f = f or 4
    if (hasPhysicalKeyboard(devices)) f = f or 32
    return f shl 11
}

internal fun isDocked(context: Context): Boolean {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_DOCK_EVENT)) ?: return false
    return intent.getIntExtra(Intent.EXTRA_DOCK_STATE, Intent.EXTRA_DOCK_STATE_UNDOCKED) != Intent.EXTRA_DOCK_STATE_UNDOCKED
}

private fun hasPhysicalKeyboard(inputManager: InputManager): Boolean = inputManager.inputDeviceIds.any { id ->
    val device = inputManager.getInputDevice(id) ?: return@any false
    device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC && !device.isVirtual
}

private fun resolvePointerPrecision(inputManager: InputManager): Int {
    var pointerPrecision = NONE
    var fallbackPrecision = NONE
    for (id in inputManager.inputDeviceIds) {
        val device = inputManager.getInputDevice(id) ?: continue
        if (device.hasValidPointerSource(InputDevice.SOURCE_MOUSE) || device.hasValidPointerSource(InputDevice.SOURCE_STYLUS) ||
            device.hasValidPointerSource(InputDevice.SOURCE_TOUCHPAD)) return FINE
        if (device.hasValidPointerSource(InputDevice.SOURCE_TOUCHSCREEN)) pointerPrecision = COARSE
        else if (pointerPrecision == NONE && (device.hasValidPointerSource(InputDevice.SOURCE_JOYSTICK) || device.hasValidPointerSource(InputDevice.SOURCE_GAMEPAD))) pointerPrecision = BLUNT
        if (device.hasFallbackFinePointer()) fallbackPrecision = FINE
        else if (fallbackPrecision != FINE && device.hasFallbackCoarsePointer()) fallbackPrecision = COARSE
    }
    return if (pointerPrecision != NONE) pointerPrecision else fallbackPrecision
}

private fun InputDevice.hasValidPointerSource(source: Int, axis: Int = MotionEvent.AXIS_X): Boolean =
    (sources and source == source) && getMotionRange(axis, source) != null

private fun InputDevice.hasFallbackFinePointer(): Boolean =
    getMotionRange(MotionEvent.AXIS_X)?.isFromSource(InputDevice.SOURCE_MOUSE) == true && getMotionRange(MotionEvent.AXIS_VSCROLL) != null

private fun InputDevice.hasFallbackCoarsePointer(): Boolean =
    getMotionRange(MotionEvent.AXIS_X)?.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) == true &&
        (getMotionRange(MotionEvent.AXIS_TOUCH_MAJOR) != null || getMotionRange(MotionEvent.AXIS_TOUCH_MINOR) != null)
