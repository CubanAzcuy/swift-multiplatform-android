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
// Modified for SwiftMultiplatform: the Android half of AndroidFontLoader and GoogleFontTypefaceLoader; Swift asks by name
// (Bridge.string) and is answered through Bridge.fontLoaded.
package dev.swiftmultiplatform.ui.text.font

import android.content.Context
import android.graphics.Typeface
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.provider.FontRequest
import androidx.core.provider.FontsContractCompat
import dev.swiftmultiplatform.Bridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal object AndroidFontLoader {
    /** Typefaces by a name of their own: those the app registered, and those downloaded. */
    val kept = ConcurrentHashMap<String, Typeface>()
    /** The name of each typeface Swift was handed: the same one gets the same name, so its families are equal. Kept for good. */
    private val named = HashMap<Typeface, String>()
    @Synchronized fun keep(typeface: Typeface): String {
        val name = named.getOrPut(typeface) { "typeface:${named.size}".also { kept[it] = typeface } }
        val weight = if (Build.VERSION.SDK_INT >= 28) typeface.weight else if (typeface.isBold) 700 else 400
        return "$name\t$weight\t${if (typeface.isItalic) 1 else 0}"
    }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val loads by lazy { Executors.newSingleThreadExecutor() }

    /** "has:<spec>", "load:<id>\t<spec>" or "google:<id>\t…"; null when a face is not there. */
    fun command(context: Context, command: String, face: (String) -> Typeface?): String? {
        val rest = command.substringAfter(':')
        return when (command.substringBefore(':')) {
            "has" -> if (face(rest) != null) "1" else null
            "load" -> {
                val (id, spec) = rest.split('\t', limit = 2)
                loads.execute {
                    val found = face(spec) != null
                    main.post { Bridge.fontLoaded(id.toInt(), if (found) null else "no font") }
                }
                "1"
            }
            "google" -> { google(context, rest.split('\t')); "1" }
            else -> null
        }
    }

    /** A resource font with its variation settings (setFontVariationSettings). */
    fun withSettings(typeface: Typeface, settings: String): Typeface =
        if (settings.isEmpty()) typeface else Paint().apply { setTypeface(typeface); fontVariationSettings = settings }.typeface ?: typeface

    /** id, authority, package, query, certificates' resource, certificates (hex, ',' and ';' between them), settings. */
    private fun google(context: Context, f: List<String>) {
        val id = f[0].toInt()
        try {
            val request = if (f[5].isNotEmpty()) {
                val certificates = f[5].split(';').map { set -> set.split(',').map { hex -> ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } } }
                FontRequest(f[1], f[2], f[3], certificates)
            } else {
                val res = f[4].toInt().takeIf { it != 0 } ?: context.resources.getIdentifier("com_google_android_gms_fonts_certs", "array", context.packageName)
                FontRequest(f[1], f[2], f[3], res)
            }
            val callback = object : FontsContractCompat.FontRequestCallback() {
                override fun onTypefaceRetrieved(typeface: Typeface) {
                    kept["loaded:$id"] = withSettings(typeface, f[6])
                    Bridge.fontLoaded(id, null)
                }
                override fun onTypefaceRequestFailed(reason: Int) = Bridge.fontLoaded(id, reasonToString(reason))
            }
            // As GoogleFont.kt: only the answer comes to the main thread. The form without a style fetches on the handler's own thread,
            // and a slow first download stopped the app for as long as it took.
            FontsContractCompat.requestFont(context.applicationContext, request, style(f[3]), false, 0, main, callback)
        } catch (e: Exception) {
            main.post { Bridge.fontLoaded(id, e.toString()) }
        }
    }

    /** GoogleFont.kt's toTypefaceStyle, from the query. */
    private fun style(query: String): Int {
        val q = query.split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val italic = q["italic"]?.toFloatOrNull() == 1f; val bold = (q["weight"]?.toIntOrNull() ?: 400) >= 700
        return if (bold && italic) Typeface.BOLD_ITALIC else if (bold) Typeface.BOLD else if (italic) Typeface.ITALIC else Typeface.NORMAL
    }

    private fun reasonToString(reason: Int): String = when (reason) {
        FontsContractCompat.FontRequestCallback.FAIL_REASON_PROVIDER_NOT_FOUND -> "The requested provider was not found on this device."
        FontsContractCompat.FontRequestCallback.FAIL_REASON_WRONG_CERTIFICATES -> "The given provider cannot be authenticated with the certificates given."
        FontsContractCompat.FontRequestCallback.FAIL_REASON_FONT_LOAD_ERROR -> "Generic error loading font, for example variation settings were not parsable"
        FontsContractCompat.FontRequestCallback.FAIL_REASON_FONT_NOT_FOUND -> "Font not found, please check availability on GoogleFont.Provider.AllFontsList: https://fonts.gstatic.com/s/a/directory.xml"
        FontsContractCompat.FontRequestCallback.FAIL_REASON_FONT_UNAVAILABLE -> "The provider found the queried font, but it is currently unavailable."
        FontsContractCompat.FontRequestCallback.FAIL_REASON_MALFORMED_QUERY -> "The given query was not supported by this provider."
        FontsContractCompat.FontRequestCallback.FAIL_REASON_SECURITY_VIOLATION -> "Font was not loaded due to security issues. This usually means the font was attempted to load in a restricted context"
        else -> "Unknown error code"
    }
}
