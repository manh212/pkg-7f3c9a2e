/*
 * Copyright 2026 SandFly contributors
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
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins

/**
 * Live recognition modes, in reading control order. Each turns on and off by itself.
 *
 * Basic modes stay built into the core APK, while advanced on-device vision modes (`CURRENCY`,
 * `FIND_OBJECT`, `GUIDED_PHOTO`) are each gated by their own independent Meridian Store plugin ID
 * so users only install what they need and uninstalled modes stay hidden from the UI.
 */
enum class RecognitionMode(
  val label: Int,
  val usesAi: Boolean,
  val pluginId: String? = null,
) {
  SCENES(R.string.live_recognition_scenes, true),
  TEXT(R.string.live_recognition_text, false),
  POINT_AND_SPEAK(R.string.live_recognition_point, true),
  PEOPLE(R.string.live_recognition_people, true, FeaturePlugins.PEOPLE),
  DOORS(R.string.live_recognition_doors, true, FeaturePlugins.DOORS),
  CURRENCY(R.string.live_recognition_currency, false, FeaturePlugins.CURRENCY),
  QR_BARCODE(R.string.live_recognition_qr_barcode, false, FeaturePlugins.QR_BARCODE),
  COLOR(R.string.live_recognition_color, false, FeaturePlugins.COLOR),
  LOTTERY_TICKET(R.string.live_recognition_lottery, false, FeaturePlugins.LOTTERY),
  FIND_OBJECT(R.string.live_recognition_find_object, false, FeaturePlugins.OBJECT_FINDER),
  DOCUMENT_LABEL(R.string.live_recognition_document_label, false, FeaturePlugins.DOCUMENT_LABEL),
  GUIDED_PHOTO(R.string.guided_photo_title, false, FeaturePlugins.GUIDED_PHOTO),
  LIGHT(R.string.live_recognition_light, false, FeaturePlugins.LIGHT);

  val usesCamera: Boolean
    get() = this != LIGHT

  fun isAvailable(context: Context): Boolean =
    pluginId == null || FeaturePlugins.isInstalled(context, pluginId)

  fun step(forward: Boolean): RecognitionMode =
    entries[Math.floorMod(ordinal + if (forward) 1 else -1, entries.size)]

  fun step(forward: Boolean): RecognitionMode =
    entries[Math.floorMod(ordinal + if (forward) 1 else -1, entries.size)]

  fun step(context: Context, forward: Boolean): RecognitionMode {
    val available = availableEntries(context)
    if (available.isEmpty()) return this
    val index = available.indexOf(this)
    if (index < 0) return available.first()
    return available[Math.floorMod(index + if (forward) 1 else -1, available.size)]
  }

  companion object {
    @JvmStatic
    fun availableEntries(context: Context): List<RecognitionMode> =
      entries.filter { it.isAvailable(context) }
  }
}

/** Suppresses repeated results without preventing a changed scene from being announced. */
internal class RecognitionAnnouncements {
  private val last = mutableMapOf<String, Pair<String, Long>>()

  fun shouldSpeak(
    source: String,
    text: String,
    now: Long,
    repeatIntervalMs: Long = REPEAT_INTERVAL_MS,
  ): Boolean {
    val normalized = text.trim().replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)
    if (normalized.isEmpty() || normalized.trimEnd('.', '!', '?') == "none") return false
    val previous = last[source]
    // Currency uses a shorter repeat interval, while other sources keep the four-second minimum.
    val minIntervalMs = minOf(MIN_INTERVAL_MS, repeatIntervalMs)
    if (previous != null && (now - previous.second < minIntervalMs ||
        (normalized == previous.first && now - previous.second < repeatIntervalMs))) return false
    last[source] = normalized to now
    return true
  }

  fun clear() = last.clear()

  companion object {
    private const val MIN_INTERVAL_MS = 4_000L
    const val REPEAT_INTERVAL_MS = 30_000L
  }
}
