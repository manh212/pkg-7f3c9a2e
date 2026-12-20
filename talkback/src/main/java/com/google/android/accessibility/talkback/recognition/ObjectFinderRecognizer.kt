/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.recognition

import android.content.Context
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.imagecaption.OfflineModels
import java.io.File
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min

data class DetectedObject(
  val classId: Int,
  val labelVi: String,
  val confidence: Float,
  val cx: Float,
  val cy: Float,
  val width: Float,
  val height: Float,
) {
  fun describeLocation(): String {
    val direction = when {
      cx < 0.35f -> "bên trái"
      cx > 0.65f -> "bên phải"
      else -> "ở giữa"
    }
    return "$labelVi, $direction"
  }
}

object CocoObjectCatalog {
  const val NUM_CLASSES = 80
  const val FEATURES = NUM_CLASSES + 4
  const val MIN_CONFIDENCE = 0.48f
  private const val IOU_THRESHOLD = 0.45f

  val DAILY_LABELS_VI: Map<Int, String> = linkedMapOf(
    0 to "Người",
    1 to "Xe đạp",
    2 to "Ô tô",
    3 to "Xe máy",
    13 to "Ghế dài",
    15 to "Con mèo",
    16 to "Con chó",
    24 to "Ba lô",
    25 to "Ô dù",
    26 to "Túi xách",
    28 to "Va li",
    39 to "Cái chai",
    41 to "Cái cốc",
    42 to "Cái nĩa",
    43 to "Con dao",
    44 to "Cái thìa",
    45 to "Cái bát",
    56 to "Cái ghế",
    57 to "Ghế sofa",
    58 to "Chậu cây",
    59 to "Cái giường",
    60 to "Cái bàn",
    61 to "Bồn cầu",
    62 to "Tivi hoặc màn hình",
    63 to "Máy tính xách tay",
    64 to "Chuột máy tính",
    65 to "Điều khiển từ xa",
    66 to "Bàn phím",
    67 to "Điện thoại",
    68 to "Lò vi sóng",
    69 to "Lò nướng",
    71 to "Bồn rửa",
    72 to "Tủ lạnh",
    73 to "Quyển sách",
    74 to "Đồng hồ",
    76 to "Cái kéo",
  )

  fun parseDetections(
    values: FloatArray,
    dimensions: IntArray,
    inputWidth: Int,
    inputHeight: Int,
    targetClassId: Int? = null,
  ): List<DetectedObject> {
    if (targetClassId != null && targetClassId !in DAILY_LABELS_VI) return emptyList()
    require(dimensions.size == 3 && dimensions[0] == 1)
    val channelsFirst = dimensions[1] == FEATURES
    val channelsLast = dimensions[2] == FEATURES
    require(channelsFirst || channelsLast)
    val count = if (channelsFirst) dimensions[2] else dimensions[1]
    require(count > 0 && values.size == FEATURES * count)

    fun value(candidate: Int, feature: Int): Float =
      if (channelsFirst) values[feature * count + candidate] else values[candidate * FEATURES + feature]

    val raw = ArrayList<DetectedObject>()
    for (candidate in 0 until count) {
      var bestClass = -1
      var bestScore = MIN_CONFIDENCE
      if (targetClassId != null) {
        val score = value(candidate, targetClassId + 4)
        if (score.isFinite() && score >= MIN_CONFIDENCE) {
          bestClass = targetClassId
          bestScore = score
        }
      } else {
        for (classId in DAILY_LABELS_VI.keys) {
          val score = value(candidate, classId + 4)
          if (score.isFinite() && score >= bestScore) {
            bestClass = classId
            bestScore = score
          }
        }
      }
      if (bestClass < 0) continue
      val label = DAILY_LABELS_VI[bestClass] ?: continue
      var cx = value(candidate, 0)
      var cy = value(candidate, 1)
      var w = value(candidate, 2)
      var h = value(candidate, 3)
      if (!cx.isFinite() || !cy.isFinite() || !w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) continue
      if (cx > 2f || cy > 2f || w > 2f || h > 2f) {
        cx /= inputWidth.toFloat()
        cy /= inputHeight.toFloat()
        w /= inputWidth.toFloat()
        h /= inputHeight.toFloat()
      }
      raw.add(DetectedObject(bestClass, label, bestScore, cx.coerceIn(0f, 1f), cy.coerceIn(0f, 1f), w.coerceIn(0f, 1f), h.coerceIn(0f, 1f)))
    }
    return nms(raw)
  }

  private fun nms(candidates: List<DetectedObject>): List<DetectedObject> {
    val sorted = candidates.sortedByDescending { it.confidence }
    val kept = ArrayList<DetectedObject>()
    for (cand in sorted) {
      if (kept.none { it.classId == cand.classId && iou(it, cand) > IOU_THRESHOLD }) {
        kept.add(cand)
        if (kept.size >= 5) break
      }
    }
    return kept
  }

  private fun iou(a: DetectedObject, b: DetectedObject): Float {
    val ax1 = a.cx - a.width / 2f
    val ay1 = a.cy - a.height / 2f
    val ax2 = a.cx + a.width / 2f
    val ay2 = a.cy + a.height / 2f
    val bx1 = b.cx - b.width / 2f
    val by1 = b.cy - b.height / 2f
    val bx2 = b.cx + b.width / 2f
    val by2 = b.cy + b.height / 2f
    val interW = max(0f, min(ax2, bx2) - max(ax1, bx1))
    val interH = max(0f, min(ay2, by2) - max(ay1, by1))
    val inter = interW * interH
    val union = a.width * a.height + b.width * b.height - inter
    return if (union > 0f) inter / union else 0f
  }
}

interface ObjectFinderRecognizer : Closeable {
  fun detect(bitmap: Bitmap, targetClassId: Int?): DetectedObject?

  companion object {
    fun open(context: Context): ObjectFinderRecognizer {
      val model = OfflineModels.file(context, OfflineModels.objects)
      return FeaturePlugins.newEngine(
        context, FeaturePlugins.OBJECT_FINDER, FeaturePlugins.OBJECT_FINDER_CLASS,
        ObjectFinderRecognizer::class.java, arrayOf(Context::class.java, File::class.java),
        context.applicationContext, model,
      ) ?: throw IllegalStateException("Object finder package unavailable")
    }

  }
}

internal class ObjectFinderTracker {
  private var candidateClass: Int? = null
  private var consecutive = 0
  private var lastSpoken: String? = null
  private var lastSpokenAtMs = Long.MIN_VALUE

  fun observe(detected: DetectedObject?, nowMs: Long): String? {
    if (detected == null) {
      candidateClass = null
      consecutive = 0
      return null
    }
    if (candidateClass != detected.classId) {
      candidateClass = detected.classId
      consecutive = 1
      return null
    }
    consecutive++
    if (consecutive < 2) return null

    val spoken = detected.describeLocation()
    if (spoken == lastSpoken && lastSpokenAtMs != Long.MIN_VALUE &&
        nowMs - lastSpokenAtMs < REPEAT_INTERVAL_MS) {
      return null
    }
    lastSpoken = spoken
    lastSpokenAtMs = nowMs
    return spoken
  }

  fun reset() {
    candidateClass = null
    consecutive = 0
    lastSpoken = null
    lastSpokenAtMs = Long.MIN_VALUE
  }

  companion object {
    const val REPEAT_INTERVAL_MS = 2_000L
  }
}
