/*
 * Copyright 2019 The Android Open Source Project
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
// Modified for SwiftMultiplatform: StringResources, ColorResources and PrimitiveResources in one, asked for by name.
package dev.swiftmultiplatform.ui.res

import android.content.Context

private val resourceIds = java.util.concurrent.ConcurrentHashMap<String, Int>()

/** `query`: kind, name (`android:name` for one of the system's own), then arguments, split by tabs. Null when there is none. */
internal fun answerResource(c: Context, query: String): String? = runCatching {
    val q = query.split('\t'); val r = c.resources
    val system = q[1].startsWith("android:"); val name = if (system) q[1].substring(8) else q[1]
    val type = when (q[0]) { "strings", "ints" -> "array"; "int" -> "integer"; else -> q[0] }
    val owner = if (system) "android" else c.packageName
    // Looked up by name once: the search is slow, and the ids don't change with the configuration.
    val id = resourceIds.getOrPut("$owner:$type/$name") { r.getIdentifier(name, type, owner) }
    // A colour that only newer Androids have is asked for without knowing.
    if (id == 0) { if (!system) android.util.Log.e("Compose", "no $type has the name $name"); return null }
    fun args(from: Int): Array<Any> = q.drop(from).map { a -> val v = a.substring(1); when (a[0]) { 'i' -> v.toLong(); 'd' -> v.toDouble(); else -> v.replace('\u001e', '\t') } }.toTypedArray<Any>()
    when (q[0]) {
        "string" -> if (q.size > 2) r.getString(id, *args(2)) else r.getString(id)
        "plurals" -> if (q.size > 3) r.getQuantityString(id, q[2].toInt(), *args(3)) else r.getQuantityString(id, q[2].toInt())
        "strings" -> r.getStringArray(id).joinToString("\u001f")
        "ints" -> r.getIntArray(id).joinToString("\u001f")
        "int" -> r.getInteger(id).toString()
        "bool" -> if (r.getBoolean(id)) "1" else "0"
        "dimen" -> (r.getDimension(id) / r.displayMetrics.density).toString()
        "color" -> r.getColor(id, c.theme).toString()
        else -> null
    }
}.onFailure { android.util.Log.e("Compose", "resource $query", it) }.getOrNull()
