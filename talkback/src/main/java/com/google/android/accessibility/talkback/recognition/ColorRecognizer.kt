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

data class ColorSample(
  val rgb: Int,
  val label: String,
  val lowLight: Boolean,
)

internal class ColorTracker {
  private var candidate: String? = null
  private var consecutive = 0
  private var lastSpoken: String? = null
  private var lastSpokenAtMs = Long.MIN_VALUE
  private var lowLightWarnedAtMs = Long.MIN_VALUE

  fun observe(sample: ColorSample?, nowMs: Long): String? {
    if (sample == null) {
      candidate = null
      consecutive = 0
      return null
    }
    if (candidate != sample.label) {
      candidate = sample.label
      consecutive = 1
      return null
    }
    consecutive++
    if (consecutive < 2) return null

    if (sample.label == lastSpoken && lastSpokenAtMs != Long.MIN_VALUE &&
        nowMs - lastSpokenAtMs < REPEAT_INTERVAL_MS) {
      return null
    }
    lastSpoken = sample.label
    lastSpokenAtMs = nowMs
    if (sample.lowLight && (lowLightWarnedAtMs == Long.MIN_VALUE || nowMs - lowLightWarnedAtMs >= LOW_LIGHT_REMIND_MS)) {
      lowLightWarnedAtMs = nowMs
      return "${sample.label}. Ánh sáng yếu, hãy bật đèn flash để nhận màu chính xác hơn."
    }
    return sample.label
  }

  fun reset() {
    candidate = null
    consecutive = 0
    lastSpoken = null
    lastSpokenAtMs = Long.MIN_VALUE
    lowLightWarnedAtMs = Long.MIN_VALUE
  }

  companion object {
    const val REPEAT_INTERVAL_MS = 2_500L
    private const val LOW_LIGHT_REMIND_MS = 12_000L
  }
}
