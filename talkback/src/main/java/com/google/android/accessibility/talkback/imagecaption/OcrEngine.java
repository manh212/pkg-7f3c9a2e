/*
 * Copyright (C) 2026 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy
 * of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.imagecaption;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import androidx.annotation.Nullable;
import com.google.android.accessibility.talkback.appstore.FeaturePlugins;
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager;
import java.io.File;
import java.util.List;

public final class OcrEngine {
  private static final int LINE_HEIGHT = 64;
  private static final int PADDING = 10;

  private OcrEngine() {}

  @Nullable
  public static List<TesseractOcr.TextLine> recognize(
      Context context, Bitmap bitmap, boolean includeWords) {
    return recognize(context, bitmap, includeWords, FeaturePlugins.OCR);
  }

  @Nullable
  public static List<TesseractOcr.TextLine> recognize(
      Context context, Bitmap bitmap, boolean includeWords, String featureId) {
    OfflineModels.Group group = OfflineModels.ocrGroup(featureId);
    if (!DeviceLicenseManager.allows(context, "ocr")
        || !com.google.android.accessibility.talkback.licensing.AccountSession.hasValidLicense(context)
        || (com.google.android.accessibility.luamemory.LuaMemory.INSTANCE.isAvailable()
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(0x3A81C4D9E2057B63L) != 0x258F6DCA362E9411L)) {
      android.util.Log.w("CameraOcr", "OCR runtime not authorized");
      return null;
    }
    if (!OfflineModels.isReady(context, group)) {
      OfflineModels.request(context, group);
      return null;
    }
    File detector = OfflineModels.prepareOcrFiles(context, group);
    if (detector == null) {
      android.util.Log.w("CameraOcr", "OCR model unavailable or failed integrity check");
      return null;
    }
    OcrRecognizerPlugin plugin = FeaturePlugins.loadOcr(context, featureId);
    if (plugin == null) {
      android.util.Log.w("CameraOcr", "OCR engine unavailable");
      return null;
    }
    return plugin.recognize(context, detector, detector.getParentFile(), bitmap, includeWords);
  }

  public static Rect projectWord(int[] box, float[] corners, int lineWidth, int width, int height) {
    float right = PADDING + lineWidth;
    float bottom = PADDING + LINE_HEIGHT;
    float[] crop = {PADDING, PADDING, right, PADDING, right, bottom, PADDING, bottom};
    Matrix toImage = new Matrix();
    if (!toImage.setPolyToPoly(crop, 0, corners, 0, 4)) {
      return new Rect();
    }
    float[] points = {box[0], box[1], box[2], box[1], box[2], box[3], box[0], box[3]};
    toImage.mapPoints(points);
    return boundingRect(points, width, height);
  }

  private static Rect boundingRect(float[] points, int width, int height) {
    float left = points[0];
    float top = points[1];
    float right = left;
    float bottom = top;
    for (int i = 2; i < points.length; i += 2) {
      left = Math.min(left, points[i]);
      top = Math.min(top, points[i + 1]);
      right = Math.max(right, points[i]);
      bottom = Math.max(bottom, points[i + 1]);
    }
    return new Rect(
        Math.max(0, (int) Math.floor(left)), Math.max(0, (int) Math.floor(top)),
        Math.min(width, (int) Math.ceil(right)), Math.min(height, (int) Math.ceil(bottom)));
  }

}
