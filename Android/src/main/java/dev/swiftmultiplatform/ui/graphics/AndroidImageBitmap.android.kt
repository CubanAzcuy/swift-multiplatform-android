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
// Modified for SwiftMultiplatform: the bitmaps of Swift's ImageBitmap, by number, and decoding.

package dev.swiftmultiplatform.ui.graphics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.swiftmultiplatform.Bridge
import dev.swiftmultiplatform.ui.graphics.vector.compat.vectorLines
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal object AndroidImageBitmaps {
    private val all = ConcurrentHashMap<Int, Bitmap>()
    private val next = AtomicInteger(1)
    private val main = Handler(Looper.getMainLooper())
    /** As many at once as is useful: decoding is all processor work. */
    private val decoding by lazy { Executors.newFixedThreadPool(maxOf(2, Runtime.getRuntime().availableProcessors() / 2)) }

    operator fun get(id: Int): Bitmap? = all[id]
    fun keep(b: Bitmap): Int { val id = next.getAndIncrement(); all[id] = b; return id }
    /** A bitmap the app made: kept as it is, not copied, and never recycled here. */
    fun keepForeign(bitmap: Any?): String {
        val b = bitmap as? Bitmap ?: return ""
        if (b.isRecycled) return ""
        return "${keep(b)}\t${b.width}\t${b.height}\t${look(b)}"
    }
    /** The bitmap goes once no drawing uses it either. */
    fun free(id: Int) { all.remove(id) }
    /** AndroidImageBitmap.prepareToDraw: Android sends it to the graphics memory before it is drawn, unless it is there already. */
    fun prepareToDraw(id: Int) { all[id]?.let { if (!it.isRecycled) it.prepareToDraw() } }

    fun create(w: Int, h: Int, config: Int, hasAlpha: Boolean, pixels: IntArray?): Int {
        // `config`: from bit 4 the colour space's place in ColorSpace.Named.
        // Android can't make an empty HARDWARE bitmap; Compose fails there too.
        if (config and 7 == 4) return 0
        val space = ColorSpace.get(ColorSpace.Named.values()[config shr 4])
        val b = Bitmap.createBitmap(null, w, h, (config and 7).toBitmapConfig(), hasAlpha, space)
        if (pixels != null) b.setPixels(pixels, 0, w, 0, 0, w, h)
        return keep(b)
    }

    /** [rgba] is Swift's memory, gone after this call. */
    fun fromBytes(rgba: ByteBuffer, w: Int, h: Int, f16: Boolean, hasAlpha: Boolean, p3: Boolean): Int {
        val b = Bitmap.createBitmap(null, w, h, if (f16) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888, hasAlpha, ColorSpace.get(if (p3) ColorSpace.Named.DISPLAY_P3 else if (f16) ColorSpace.Named.EXTENDED_SRGB else ColorSpace.Named.SRGB))
        b.copyPixelsFromBuffer(rgba); b.prepareToDraw()
        return keep(b)
    }

    fun readPixels(id: Int, startX: Int, startY: Int, width: Int, height: Int): IntArray {
        val androidBitmap = all[id] ?: return IntArray(0)
        val copied = androidBitmap.config == Bitmap.Config.HARDWARE
        // Pixels of a hardware bitmap cannot be queried directly so make a copy
        val target = if (copied) androidBitmap.copy(Bitmap.Config.ARGB_8888, false) else androidBitmap
        val buffer = IntArray(width * height)
        target.getPixels(buffer, 0, width, startX, startY, width, height)
        if (copied) target.recycle()
        return buffer
    }

    /** The config, 8 for transparency, and from bit 4 the colour space's place in ColorSpace.Named (sRGB for one of no name). */
    fun look(b: Bitmap): Int {
        val config = when (b.config) { Bitmap.Config.ALPHA_8 -> 1; Bitmap.Config.RGB_565 -> 2; Bitmap.Config.RGBA_F16 -> 3; Bitmap.Config.HARDWARE -> 4; else -> 0 }
        val space = b.colorSpace?.let { own -> named.indexOfFirst { it == own } } ?: 0
        return config or (if (b.hasAlpha()) 8 else 0) or (maxOf(space, 0) shl 4)
    }
    private val named by lazy { ColorSpace.Named.values().map { ColorSpace.get(it) } }

    /** Compose's `decodeToImageBitmap`, on the calling thread: id, width, height, look; empty when it can't be read. */
    fun decodeNow(bytes: ByteArray): IntArray {
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return IntArray(0)
        return intArrayOf(keep(b), b.width, b.height, look(b))
    }

    private fun Int.toBitmapConfig() = when (this) { 1 -> Bitmap.Config.ALPHA_8; 2 -> Bitmap.Config.RGB_565; 3 -> Bitmap.Config.RGBA_F16; else -> Bitmap.Config.ARGB_8888 }

    fun decode(c: Context, request: Int, bytes: ByteArray?, uri: String?, width: Int, height: Int, fit: Int) {
        decoding.execute {
            val b = runCatching {
                val source = when {
                    bytes != null -> ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                    uri!!.startsWith("asset:") -> ImageDecoder.createSource(c.assets, uri.removePrefix("asset:"))
                    uri.startsWith("/") -> ImageDecoder.createSource(File(uri))
                    else -> ImageDecoder.createSource(c.contentResolver, Uri.parse(uri))
                }
                ImageDecoder.decodeBitmap(source) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE       // readable, and drawable into another bitmap
                    val w = info.size.width; val h = info.size.height
                    // `fit` 0: `width` is the most the long side may have. 1: inside the box, 2: covering it, 3: exactly the box.
                    val x = if (width > 0) width.toDouble() / w else null; val y = if (height > 0) height.toDouble() / h else null
                    val scale = when {
                        fit == 0 -> if (width > 0) width.toDouble() / maxOf(w, h) else 1.0
                        x == null || y == null -> x ?: y ?: 1.0
                        fit == 2 -> maxOf(x, y)
                        else -> minOf(x, y)
                    }
                    if (fit == 3 && x != null && y != null) d.setTargetSize(width, height)
                    else if (scale < 1) d.setTargetSize(maxOf(1, Math.round(w * scale).toInt()), maxOf(1, Math.round(h * scale).toInt()))
                }.also { it.prepareToDraw() }
            }.onFailure { android.util.Log.w("Compose", "Can't decode ${uri ?: "a picture of ${bytes?.size} bytes"}", it) }.getOrNull()
            main.post { if (b == null) Bridge.imageDecoded(request, 0, 0, 0, 0) else Bridge.imageDecoded(request, keep(b), b.width, b.height, look(b)) }
        }
    }

    /** A drawable: `image` and its numbers, or the lines of a vector; empty when there is none, or it is of another kind. */
    fun resource(c: Context, name: String): String = runCatching {
        val res = c.resources
        // "id:7f08…" is a resource id of the app; "attr:actionModeCopyDrawable" the drawable the theme has for that.
        val id = if (name.startsWith("id:")) name.substring(3).toInt() else if (name.startsWith("attr:")) {
            val attr = res.getIdentifier(name.substring(5), "attr", "android")
            c.obtainStyledAttributes(intArrayOf(attr)).let { a -> a.getResourceId(0, 0).also { a.recycle() } }
        } else res.getIdentifier(name, "drawable", c.packageName).takeIf { it != 0 } ?: res.getIdentifier(name, "mipmap", c.packageName)
        require(id != 0) { "no drawable has this name" }
        val value = android.util.TypedValue(); res.getValue(id, value, true)
        if (value.string?.endsWith(".xml") == true) return dev.swiftmultiplatform.animation.graphics.vector.compat.animatedVectorLines(res, c.theme, id) ?: vectorLines(res, c.theme, id)
        val b = (res.getDrawable(id, null) as BitmapDrawable).bitmap
        "image\t${keep(b)}\t${b.width}\t${b.height}\t${look(b)}"
    }.onFailure { android.util.Log.e("Compose", "painterResource: $name", it) }.getOrDefault("")
}
