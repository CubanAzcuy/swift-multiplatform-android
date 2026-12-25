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
// Modified for SwiftMultiplatform: the registry of rememberSaveable's values is in Swift; this is its other half, a page's
// SavedStateRegistryOwner, whose state Swift keeps as text in that registry.
package dev.swiftmultiplatform.runtime.saveable

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.util.Base64
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner

/** A Parcelable as text, to keep among Swift's saved values; "" for what can't be written (a file or a graphics bitmap in it). */
internal fun parcelText(value: Any?): String {
    if (value !is Parcelable) return ""
    val p = Parcel.obtain()
    return try { p.writeParcelable(value, 0); Base64.encodeToString(p.marshall(), Base64.NO_WRAP) }
    catch (e: RuntimeException) { "" } finally { p.recycle() }
}

/** [parcelText] backwards; null for anything damaged or of a class that is gone. */
@Suppress("DEPRECATION")
internal fun parcelValue(text: String): Any? {
    if (text.isEmpty()) return null
    val p = Parcel.obtain()
    return try {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        p.unmarshall(bytes, 0, bytes.size); p.setDataPosition(0)
        val loader = SaveableStateRegistryWrapper::class.java.classLoader
        // A Bundle reads what is in it later, with its own loader: the boot one until told the app's.
        p.readParcelable<Parcelable>(loader).also { (it as? Bundle)?.classLoader = loader }
    } catch (e: RuntimeException) { android.util.Log.w("Compose", "Can't restore a saved value", e); null } finally { p.recycle() }
}

internal class SaveableStateRegistryWrapper(restored: String) : SavedStateRegistryOwner {
    override val lifecycle: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

    init { controller.performRestore(parcelValue(restored) as? Bundle) }

    /** "" when nothing registered anything. */
    fun save(): String {
        val result = Bundle()
        controller.performSave(result)
        return if (result.isEmpty) "" else parcelText(result)
    }
}
