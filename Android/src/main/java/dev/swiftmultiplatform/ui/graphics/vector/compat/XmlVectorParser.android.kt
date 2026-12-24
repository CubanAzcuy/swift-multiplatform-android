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
// Modified for SwiftMultiplatform: what the parser finds goes to Swift as lines, and Swift's ImageVector.Builder takes it from there.

package dev.swiftmultiplatform.ui.graphics.vector.compat

import android.content.res.Resources
import android.content.res.TypedArray
import android.util.TypedValue
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

private const val SHAPE_CLIP_PATH = "clip-path"
private const val SHAPE_GROUP = "group"
private const val SHAPE_PATH = "path"

private fun XmlPullParser.isAtEnd(): Boolean = eventType == XmlPullParser.END_DOCUMENT || (depth < 1 && eventType == XmlPullParser.END_TAG)

/** Helper method to seek to the first tag within the VectorDrawable xml asset */
private fun XmlPullParser.seekToStartTag(): XmlPullParser {
    var type = next()
    while (type != XmlPullParser.START_TAG && type != XmlPullParser.END_DOCUMENT) type = next()
    if (type != XmlPullParser.START_TAG) throw XmlPullParserException("No start tag found")
    return this
}

/** The attributes of `<gradient>` and `<item>`; Android wants them in the order of their numbers. */
private val GRADIENT = intArrayOf(android.R.attr.type, android.R.attr.startColor, android.R.attr.endColor, android.R.attr.centerColor, android.R.attr.startX,
    android.R.attr.startY, android.R.attr.endX, android.R.attr.endY, android.R.attr.centerX, android.R.attr.centerY, android.R.attr.gradientRadius, android.R.attr.tileMode).apply { sort() }
private val ITEM = intArrayOf(android.R.attr.color, android.R.attr.offset).apply { sort() }

/** androidx.core's GradientColorInflaterCompat: a `<gradient>` as Swift's line, or null when the resource is something else. */
private fun gradient(res: Resources, theme: Resources.Theme, id: Int): String? {
    val parser = res.getXml(id)
    if (parser.seekToStartTag().name != "gradient") return null
    val attrs = Xml.asAttributeSet(parser)
    val a = theme.obtainStyledAttributes(attrs, GRADIENT, 0, 0)
    fun at(attr: Int) = GRADIENT.indexOf(attr)
    fun f(attr: Int) = a.getFloat(at(attr), 0f)
    val type = a.getInt(at(android.R.attr.type), 0); val tile = a.getInt(at(android.R.attr.tileMode), 0)
    val start = a.getColor(at(android.R.attr.startColor), 0); val end = a.getColor(at(android.R.attr.endColor), 0)
    val centre = if (a.hasValue(at(android.R.attr.centerColor))) a.getColor(at(android.R.attr.centerColor), 0) else null
    val points = if (type == 0) listOf(f(android.R.attr.startX), f(android.R.attr.startY), f(android.R.attr.endX), f(android.R.attr.endY))
        else listOf(f(android.R.attr.centerX), f(android.R.attr.centerY), if (type == 1) f(android.R.attr.gradientRadius) else 0f, 0f)
    a.recycle()
    val stops = ArrayList<Any>()
    var kind = parser.next()
    while (kind != XmlPullParser.END_DOCUMENT) {
        if (kind == XmlPullParser.START_TAG && parser.name == "item") {
            val i = theme.obtainStyledAttributes(attrs, ITEM, 0, 0)
            stops += i.getFloat(ITEM.indexOf(android.R.attr.offset), 0f); stops += i.getColor(ITEM.indexOf(android.R.attr.color), 0)
            i.recycle()
        }
        kind = parser.next()
    }
    if (stops.isEmpty()) stops.addAll(if (centre == null) listOf(0f, start, 1f, end) else listOf(0f, start, 0.5f, centre, 1f, end))
    if (stops.size == 2) stops.addAll(listOf(1f, stops[1]))
    return (listOf("g", type, tile) + points + stops).joinToString(" ")
}

/** One line for the vector, then one for each group, its end, and each path; the fields are split by tabs. */
internal fun vectorLines(res: Resources, theme: Resources.Theme, id: Int): String {
    val parser = res.getXml(id)
    require(parser.seekToStartTag().name == "vector") { "Only VectorDrawables and rasterized asset types are supported ex. PNG, JPG, WEBP" }
    val attrs = Xml.asAttributeSet(parser)
    val out = ArrayList<String>()
    fun line(vararg v: Any?) { out += v.joinToString("\t") { (it ?: "").toString().replace('\t', ' ').replace('\n', ' ') } }
    fun <T> read(set: IntArray, block: (TypedArray) -> T): T { val a = theme.obtainStyledAttributes(attrs, set, 0, 0); try { return block(a) } finally { a.recycle() } }
    /** A colour's number, or a gradient's line; nothing for one that isn't there or is see-through. */
    fun color(a: TypedArray, at: Int): Any? {
        val v = TypedValue()
        if (!a.getValue(at, v) || v.type == TypedValue.TYPE_ATTRIBUTE) return null
        if (v.type !in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT && v.resourceId != 0)
            runCatching { gradient(res, theme, v.resourceId) }.onFailure { android.util.Log.w("Compose", "A gradient in a vector drawable can't be read", it) }.getOrNull()?.let { return it }
        val c = if (v.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) v.data else runCatching { a.getColorStateList(at) }.getOrNull()?.defaultColor
        return c?.takeIf { it ushr 24 != 0 }
    }
    read(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_TYPE_ARRAY) { a ->
        val w = a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_VIEWPORT_WIDTH, 0f); val h = a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_VIEWPORT_HEIGHT, 0f)
        if (w <= 0) throw XmlPullParserException(a.positionDescription + "<VectorGraphic> tag requires viewportWidth > 0")
        if (h <= 0) throw XmlPullParserException(a.positionDescription + "<VectorGraphic> tag requires viewportHeight > 0")
        val d = res.displayMetrics.density
        line("vector", a.getDimension(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_WIDTH, 0f) / d, a.getDimension(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_HEIGHT, 0f) / d, w, h,
            color(a, AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_TINT) as? Int, a.getBoolean(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_AUTO_MIRRORED, false),
            a.getInt(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_TINT_MODE, -1))
    }
    // <clip-path> is parsed out as an additional VectorGroup.
    // This allows us to replicate the behavior of VectorDrawable where <clip-path> only affects
    // <path> that comes after it in <group>.
    val nestedGroupsStack = ArrayList<Int>()
    var nestedGroups = 0
    while (!parser.isAtEnd()) {
        when (parser.eventType) {
            XmlPullParser.START_TAG -> when (parser.name) {
                SHAPE_PATH -> read(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH) { a ->
                    val data = a.getString(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_PATH_DATA) ?: throw IllegalArgumentException("No path data available")
                    fun f(at: Int, or: Float) = a.getFloat(at, or)
                    line("path", a.getString(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_NAME),
                        color(a, AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_FILL_COLOR), f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_FILL_ALPHA, 1f),
                        color(a, AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_COLOR), f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_ALPHA, 1f),
                        f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_WIDTH, 1f),
                        a.getInt(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_LINE_CAP, 0), a.getInt(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_LINE_JOIN, 0),
                        f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_STROKE_MITER_LIMIT, 4f), f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_TRIM_PATH_START, 0f),
                        f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_TRIM_PATH_END, 1f), f(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_TRIM_PATH_OFFSET, 0f),
                        a.getInt(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_PATH_TRIM_PATH_FILLTYPE, 0), data)
                }
                SHAPE_CLIP_PATH -> read(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_CLIP_PATH) { a ->
                    line("group", a.getString(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_CLIP_PATH_NAME), 0, 0, 0, 1, 1, 0, 0, a.getString(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_CLIP_PATH_PATH_DATA))
                    nestedGroups++
                }
                SHAPE_GROUP -> read(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP) { a ->
                    line("group", a.getString(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_NAME), a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_ROTATION, 0f),
                        a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_PIVOT_X, 0f), a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_PIVOT_Y, 0f),
                        a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_SCALE_X, 1f), a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_SCALE_Y, 1f),
                        a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_TRANSLATE_X, 0f), a.getFloat(AndroidVectorResources.STYLEABLE_VECTOR_DRAWABLE_GROUP_TRANSLATE_Y, 0f), "")
                    nestedGroupsStack += nestedGroups; nestedGroups = 0
                }
            }
            XmlPullParser.END_TAG -> if (SHAPE_GROUP == parser.name) {
                repeat(nestedGroups + 1) { line("end") }
                nestedGroups = nestedGroupsStack.removeAt(nestedGroupsStack.size - 1)
            }
        }
        parser.next()
    }
    return out.joinToString("\n")
}
