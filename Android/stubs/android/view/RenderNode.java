/*
 * Copyright 2020 The Android Open Source Project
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

// Modified for SwiftMultiplatform: only what RenderNodeApi23 calls.
package android.view;

import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;

/** Android 9's own class, which its SDK hides. Only compiled against; the phone has the real one. */
public class RenderNode {
    public static RenderNode create(String name, View owningView) { return null; }
    public DisplayListCanvas start(int width, int height) { return null; }
    public void end(DisplayListCanvas canvas) {}
    public boolean isValid() { return false; }
    public void discardDisplayList() {}
    public boolean setLayerType(int layerType) { return false; }
    public boolean setLayerPaint(Paint paint) { return false; }
    public boolean setClipBounds(Rect rect) { return false; }
    public boolean setClipToBounds(boolean clipToBounds) { return false; }
    public boolean setOutline(Outline outline) { return false; }
    public boolean setClipToOutline(boolean clipToOutline) { return false; }
    public boolean setAlpha(float alpha) { return false; }
    public boolean setHasOverlappingRendering(boolean hasOverlappingRendering) { return false; }
    public boolean setElevation(float lift) { return false; }
    public boolean setAmbientShadowColor(int color) { return false; }
    public boolean setSpotShadowColor(int color) { return false; }
    public boolean setTranslationX(float translationX) { return false; }
    public boolean setTranslationY(float translationY) { return false; }
    public boolean setRotation(float rotation) { return false; }
    public boolean setRotationX(float rotationX) { return false; }
    public boolean setRotationY(float rotationY) { return false; }
    public boolean setScaleX(float scaleX) { return false; }
    public boolean setScaleY(float scaleY) { return false; }
    public boolean setPivotX(float pivotX) { return false; }
    public boolean setPivotY(float pivotY) { return false; }
    public boolean setCameraDistance(float distance) { return false; }
    public boolean setLeftTopRightBottom(int left, int top, int right, int bottom) { return false; }
}
