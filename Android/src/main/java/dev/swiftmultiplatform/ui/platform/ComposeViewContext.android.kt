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

// Modified for SwiftMultiplatform: what ComposeViewContext takes from the view and its tree, for the Swift composition.
package dev.swiftmultiplatform

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.findViewTreeSavedStateRegistryOwner

/** ComposeViewContextCallback's part for memory: caches go when the system asks. */
internal class ComposeViewContextCallback(private val trim: () -> Unit) : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) {}       // the view's own onConfigurationChanged sends it
    @Deprecated("This callback is superseded by onTrimMemory")
    override fun onLowMemory() = trim()
    override fun onTrimMemory(level: Int) = trim()
}

/** The words of Configuration that Swift's LocalConfiguration carries, in the order Bridge's readWindow takes them. */
internal fun configurationWords(c: Configuration) = intArrayOf(
    c.uiMode, c.densityDpi, c.smallestScreenWidthDp, c.screenLayout, c.keyboard, c.keyboardHidden, c.hardKeyboardHidden,
    c.navigation, c.navigationHidden, c.touchscreen, c.colorMode, c.mcc, c.mnc)

/**
 * The view tree's SavedStateRegistryOwner holds `rememberSaveable`, as DisposableSaveableStateRegistry does; a view without an
 * id keeps its state this way too. A second view under the same parent id saves nothing here (its onSaveInstanceState still does).
 */
internal class ViewTreeSavedState(private val view: View, private val save: () -> ByteArray?) {
    private var registry: SavedStateRegistry? = null
    private var key = ""

    /** Registers with the tree's registry and returns what was saved before. */
    fun restore(): ByteArray? {
        val found = view.findViewTreeSavedStateRegistryOwner()?.savedStateRegistry ?: return null
        key = "SaveableStateRegistry:${(view.parent as? View)?.id ?: View.NO_ID}"
        val restored = if (found.isRestored) found.consumeRestoredStateForKey(key)?.getByteArray("swift") else null
        try {
            found.registerSavedStateProvider(key) { Bundle().apply { putByteArray("swift", save()) } }
            registry = found
        } catch (_: IllegalArgumentException) {}       // another view has this key
        return restored
    }

    fun dispose() { registry?.unregisterSavedStateProvider(key); registry = null }
}

/** The number of the view models of the view tree's owner: they are cleared when the owner clears its store. */
internal class ViewModelNumber(val number: Int) : ViewModel() {
    override fun onCleared() = Bridge.clearViewModels(number)
    companion object {
        private var next = java.util.Random().nextInt(1 shl 29) + (1 shl 29)       // above ActivityStores' numbers
        fun of(view: View): Int? {
            val owner = view.findViewTreeViewModelStoreOwner() ?: return null
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = ViewModelNumber(next++) as T
            }
            return ViewModelProvider(owner, factory)["dev.swiftmultiplatform.viewModels", ViewModelNumber::class.java].number
        }
    }
}
