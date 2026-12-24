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
// Modified for SwiftMultiplatform: the animation goes to Swift as lines, after those of its vector (XmlVectorParser).

package dev.swiftmultiplatform.animation.graphics.vector.compat

import android.content.res.Resources
import android.util.Xml
import dev.swiftmultiplatform.ui.graphics.vector.compat.vectorLines
import org.xmlpull.v1.XmlPullParser

private const val TagAnimatedVector = "animated-vector"
private const val TagAnimatedVectorTarget = "target"

/** Null when the drawable is no `<animated-vector>`. */
internal fun animatedVectorLines(res: Resources, theme: Resources.Theme, id: Int): String? {
    val parser = res.getXml(id)
    if (parser.seekToStartTag().name != TagAnimatedVector) return null
    val attrs = Xml.asAttributeSet(parser)
    val lines = Lines()
    val drawable = attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_ANIMATED_VECTOR_DRAWABLE) { it.getResourceId(AndroidVectorResources.STYLEABLE_ANIMATED_VECTOR_DRAWABLE_DRAWABLE, 0) }
    parser.forEachChildOf(TagAnimatedVector) {
        if (eventType == XmlPullParser.START_TAG && name == TagAnimatedVectorTarget) attrs.attrs(res, theme, AndroidVectorResources.STYLEABLE_ANIMATED_VECTOR_DRAWABLE_TARGET) { a ->
            lines.add("target", a.getString(AndroidVectorResources.STYLEABLE_ANIMATED_VECTOR_DRAWABLE_TARGET_NAME))
            animatorLines(lines, res, theme, a.getResourceId(AndroidVectorResources.STYLEABLE_ANIMATED_VECTOR_DRAWABLE_TARGET_ANIMATION, 0))
        }
    }
    return vectorLines(res, theme, drawable) + "\n" + lines
}
