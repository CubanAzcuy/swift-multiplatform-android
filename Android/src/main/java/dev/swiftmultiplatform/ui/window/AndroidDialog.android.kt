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
// Modified for SwiftMultiplatform: DialogWrapper's window for a dialog that Swift composed and drew. It covers the screen; the dim,
// the content's place and the touches outside it are Swift's.
package dev.swiftmultiplatform.ui.window

import android.annotation.SuppressLint
import android.app.Dialog
import android.os.Build
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams as WindowParams
import dev.swiftmultiplatform.ComposeView
import dev.swiftmultiplatform.InsetsListener

/** As Compose's: a view inside a dialog finds the dialog's window through its parents. */
interface DialogWindowProvider {
    val window: Window
}

@SuppressLint("ViewConstructor")
internal class DialogLayout(host: ComposeView, entry: WindowEntry) : PopupLayout(host, entry), DialogWindowProvider {
    private val dialog = Dialog(host.context, android.R.style.Theme_DeviceDefault_Dialog)
    override val window: Window get() = dialog.window!!
    private val insets: InsetsListener
    private var made = false

    init {
        val w = dialog.window!!
        w.requestFeature(Window.FEATURE_NO_TITLE)
        w.setBackgroundDrawableResource(android.R.color.transparent)
        w.clearFlags(WindowParams.FLAG_DIM_BEHIND)
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false)
        else @Suppress("DEPRECATION") { w.decorView.systemUiVisibility = SYSTEM_UI_FLAG_LAYOUT_STABLE or SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION }
        @Suppress("DEPRECATION") run { w.statusBarColor = 0; w.navigationBarColor = 0 }
        if (Build.VERSION.SDK_INT >= 29) { w.isStatusBarContrastEnforced = false; w.isNavigationBarContrastEnforced = false }
        dialog.setContentView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Back and touches outside the content are Swift's to decide.
        dialog.setCancelable(false)
        insets = InsetsListener(host, this)
    }

    override fun show(token: android.os.IBinder?) {
        val w = window
        val p = w.attributes
        p.windowAnimations = 0
        // DialogProperties.windowType; a window that is up keeps the one it has.
        if (!made) p.type = entry.type
        // The window covers the screen, under the system bars and the keyboard: the dim darkens all of it, and Swift places the
        // content between the bars itself. As DialogWrapper's window without decorFitsSystemWindows.
        p.softInputMode = if (Build.VERSION.SDK_INT >= 31) WindowParams.SOFT_INPUT_ADJUST_NOTHING else @Suppress("DEPRECATION") WindowParams.SOFT_INPUT_ADJUST_RESIZE
        if (Build.VERSION.SDK_INT >= 30) { p.fitInsetsSides = 0; p.fitInsetsTypes = 0 }
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        var flags = p.flags and (WindowParams.FLAG_SECURE or WindowParams.FLAG_NOT_TOUCHABLE or WindowParams.FLAG_NOT_FOCUSABLE or WindowParams.FLAG_DIM_BEHIND).inv()
        flags = flags or secureFlag()
        // Without the last one a window over the system bars has them black behind it.
        flags = flags or WindowParams.FLAG_LAYOUT_IN_SCREEN or WindowParams.FLAG_LAYOUT_INSET_DECOR or WindowParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        // On the way out it only shows: the page under it has the touches and the keys again.
        if (entry.leaving) flags = flags or WindowParams.FLAG_NOT_TOUCHABLE or WindowParams.FLAG_NOT_FOCUSABLE
        p.flags = flags
        w.attributes = p
        w.setLayout(WindowParams.MATCH_PARENT, WindowParams.MATCH_PARENT)
        layoutDirection = host.layoutDirection
        if (!made) { made = true; dialog.show() }
        // A dialog's window asks for light icons in the system bars; an edge to edge one (a bottom sheet) says which it wants.
        if (Build.VERSION.SDK_INT >= 30) w.insetsController?.setSystemBarsAppearance(
            (if (entry.flags and WindowEntry.DARK_STATUS_ICONS != 0) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or
                (if (entry.flags and WindowEntry.DARK_NAVIGATION_ICONS != 0) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0),
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        requestLayout()
    }
    override val isShowing get() = made
    override fun dismiss() {
        natives.removeAllViews()
        if (made) { made = false; dialog.dismiss() }
    }
}
