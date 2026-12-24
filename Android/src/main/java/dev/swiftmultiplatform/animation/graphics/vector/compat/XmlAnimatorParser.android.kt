/*
 * Copyright 2021 The Android Open Source Project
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
// Modified for SwiftMultiplatform: animators, their values and interpolators go to Swift as lines split by tabs.

package dev.swiftmultiplatform.animation.graphics.vector.compat

import android.content.res.Resources
import android.content.res.TypedArray
import android.util.AttributeSet
import android.util.TypedValue
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

internal class Lines {
    private val out = StringBuilder()
    fun add(vararg v: Any?) { if (out.isNotEmpty()) out.append('\n'); v.joinTo(out, "\t") { (it ?: "").toString().replace('\t', ' ').replace('\n', ' ') } }
    override fun toString() = out.toString()
}

private const val TagSet = "set"
private const val TagObjectAnimator = "objectAnimator"
private const val TagPropertyValuesHolder = "propertyValuesHolder"
private const val TagKeyframe = "keyframe"
private const val ValueTypeUndefined = 4
private const val FLOAT = 0; private const val INT = 1; private const val PATH = 2; private const val COLOR = 3

internal fun animatorLines(out: Lines, res: Resources, theme: Resources.Theme, id: Int) {
    val parser = res.getXml(id); val attrs = Xml.asAttributeSet(parser)
    when (parser.seekToStartTag().name) {
        TagSet -> parser.animatorSet(out, res, theme, attrs)
        TagObjectAnimator -> parser.objectAnimator(out, res, theme, attrs)
        else -> throw XmlPullParserException("Unknown tag: ${parser.name}")
    }
}

private fun XmlPullParser.animatorSet(out: Lines, res: Resources, theme: Resources.Theme, attrs: AttributeSet) {
    out.add("set", attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_ANIMATOR_SET) { it.getInt(AndroidVectorResources.STYLEABLE_ANIMATOR_SET_ORDERING, 0) })
    forEachChildOf(TagSet) {
        if (eventType == XmlPullParser.START_TAG) when (name) {
            TagSet -> animatorSet(out, res, theme, attrs)
            TagObjectAnimator -> objectAnimator(out, res, theme, attrs)
        }
    }
    out.add("endset")
}

private fun XmlPullParser.objectAnimator(out: Lines, res: Resources, theme: Resources.Theme, attrs: AttributeSet) {
    attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_ANIMATOR) { a ->
        attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_PROPERTY_ANIMATOR) { oa ->
            val interpolator = interpolator(a, res, theme, AndroidVectorResources.STYLEABLE_ANIMATOR_INTERPOLATOR, "accelerateDecelerate")
            out.add("animator", a.getInt(AndroidVectorResources.STYLEABLE_ANIMATOR_DURATION, 300), a.getInt(AndroidVectorResources.STYLEABLE_ANIMATOR_START_OFFSET, 0),
                a.getInt(AndroidVectorResources.STYLEABLE_ANIMATOR_REPEAT_COUNT, 0), a.getInt(AndroidVectorResources.STYLEABLE_ANIMATOR_REPEAT_MODE, 0))
            // Compose reads propertyXName and propertyYName along a path and then leaves them out too.
            if (oa.getString(AndroidVectorResources.STYLEABLE_PROPERTY_ANIMATOR_PATH_DATA) != null) return
            oa.getString(AndroidVectorResources.STYLEABLE_PROPERTY_ANIMATOR_PROPERTY_NAME)?.let {
                holder(out, res, theme, attrs, a, it, AndroidVectorResources.STYLEABLE_ANIMATOR_VALUE_TYPE, AndroidVectorResources.STYLEABLE_ANIMATOR_VALUE_FROM, AndroidVectorResources.STYLEABLE_ANIMATOR_VALUE_TO, interpolator, false)
            }
            forEachChildOf(TagObjectAnimator) {
                if (eventType == XmlPullParser.START_TAG && name == TagPropertyValuesHolder) attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_PROPERTY_VALUES_HOLDER) { h ->
                    holder(out, res, theme, attrs, h, h.getString(AndroidVectorResources.STYLEABLE_PROPERTY_VALUES_HOLDER_PROPERTY_NAME)!!, AndroidVectorResources.STYLEABLE_PROPERTY_VALUES_HOLDER_VALUE_TYPE,
                        AndroidVectorResources.STYLEABLE_PROPERTY_VALUES_HOLDER_VALUE_FROM, AndroidVectorResources.STYLEABLE_PROPERTY_VALUES_HOLDER_VALUE_TO, interpolator, true)
                }
            }
        }
    }
}

private fun inferValueType(valueType: Int, vararg typed: Int): Int? = when {
    valueType in FLOAT..COLOR -> valueType
    typed.all { it in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT } -> COLOR
    else -> null
}

private fun TypedArray.keyValue(type: Int, at: Int): Any? = when (type) { FLOAT -> getFloat(at, 0f); INT -> getInt(at, 0); COLOR -> getColor(at, 0); else -> getString(at) }

private fun XmlPullParser.holder(out: Lines, res: Resources, theme: Resources.Theme, attrs: AttributeSet, a: TypedArray, property: String, typeAt: Int, fromAt: Int, toAt: Int, interpolator: String, hasChildren: Boolean) {
    val from = a.peekValue(fromAt); val to = a.peekValue(toAt)
    var type = inferValueType(a.getInt(typeAt, ValueTypeUndefined), from?.type ?: ValueTypeUndefined, to?.type ?: ValueTypeUndefined)
    if (type == null && (from != null || to != null)) type = FLOAT
    val keys = ArrayList<Array<Any?>>()
    if (from != null) keys += arrayOf("key", 0f, interpolator, a.keyValue(type!!, fromAt))
    if (to != null) keys += arrayOf("key", 1f, interpolator, a.keyValue(type!!, toAt))
    if (hasChildren) {
        var first: Int? = null
        forEachChildOf(TagPropertyValuesHolder) {
            if (eventType == XmlPullParser.START_TAG && name == TagKeyframe) attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_KEYFRAME) { k ->
                val own = type ?: inferValueType(k.getInt(AndroidVectorResources.STYLEABLE_KEYFRAME_VALUE_TYPE, ValueTypeUndefined), k.peekValue(AndroidVectorResources.STYLEABLE_KEYFRAME_VALUE)?.type ?: ValueTypeUndefined) ?: FLOAT
                if (first == null) first = own
                keys += arrayOf("key", k.getFloat(AndroidVectorResources.STYLEABLE_KEYFRAME_FRACTION, 0f), interpolator(k, res, theme, AndroidVectorResources.STYLEABLE_KEYFRAME_INTERPOLATOR, interpolator),
                    k.keyValue(own, AndroidVectorResources.STYLEABLE_KEYFRAME_VALUE))
            }
        }
        type = first ?: type
    }
    out.add("holder", property, type ?: FLOAT)
    for (k in keys) out.add(*k)
}

/** AnimatorResources.android.kt's loadInterpolatorResource: a name and its numbers. */
private fun interpolator(a: TypedArray, res: Resources, theme: Resources.Theme, at: Int, or: String): String = when (val id = a.getResourceId(at, 0)) {
    0 -> or
    android.R.anim.linear_interpolator, android.R.interpolator.linear -> "linear"
    android.R.interpolator.fast_out_linear_in, AndroidVectorResources.FAST_OUT_LINEAR_IN -> "cubic 0.4 0 1 1"
    android.R.interpolator.fast_out_slow_in, AndroidVectorResources.FAST_OUT_SLOW_IN -> "cubic 0.4 0 0.2 1"
    android.R.interpolator.linear_out_slow_in, AndroidVectorResources.LINEAR_OUT_SLOW_IN -> "cubic 0 0 0.2 1"
    else -> { val p = res.getXml(id); p.seekToStartTag().parseInterpolator(res, theme, Xml.asAttributeSet(p)) }
}

private fun XmlPullParser.parseInterpolator(res: Resources, theme: Resources.Theme, attrs: AttributeSet): String {
    fun read(set: IntArray, vararg or: Float) = attrs.attrs(res, theme, set) { a -> or.indices.joinToString(" ") { a.getFloat(it, or[it]).toString() } }
    return when (name) {
        "linearInterpolator" -> "linear"
        "accelerateInterpolator" -> "accelerate " + read(AndroidVectorResources.STYLEABLE_ACCELERATE_INTERPOLATOR, 1f)
        "decelerateInterpolator" -> "decelerate " + read(AndroidVectorResources.STYLEABLE_DECELERATE_INTERPOLATOR, 1f)
        "accelerateDecelerateInterpolator" -> "accelerateDecelerate"
        "cycleInterpolator" -> "cycle " + read(AndroidVectorResources.STYLEABLE_CYCLE_INTERPOLATOR, 1f)
        "anticipateInterpolator" -> "anticipate " + read(AndroidVectorResources.STYLEABLE_OVERSHOOT_INTERPOLATOR, 2f)
        "overshootInterpolator" -> "overshoot " + read(AndroidVectorResources.STYLEABLE_OVERSHOOT_INTERPOLATOR, 2f)
        "anticipateOvershootInterpolator" -> "anticipateOvershoot " + read(AndroidVectorResources.STYLEABLE_ANTICIPATEOVERSHOOT_INTERPOLATOR, 2f, 1.5f)
        "bounceInterpolator" -> "bounce"
        "pathInterpolator" -> attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR) { a ->
            val data = a.getString(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_PATH_DATA)
            fun f(at: Int, or: Float) = a.getFloat(at, or)
            val x1 = f(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_X_1, 0f); val y1 = f(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_Y_1, 0f)
            if (data != null) "path $data"
            else if (!a.hasValue(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_X_2) || !a.hasValue(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_Y_2)) "path M0,0 Q$x1,$y1 1,1"
            else "cubic $x1 $y1 ${f(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_X_2, 1f)} ${f(AndroidVectorResources.STYLEABLE_PATH_INTERPOLATOR_CONTROL_Y_2, 1f)}"
        }
        else -> throw RuntimeException("Unknown interpolator: $name")
    }
}
