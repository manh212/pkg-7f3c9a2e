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

package com.google.android.accessibility.talkback.timer

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONArray
import org.json.JSONObject

/** Device-protected pending alarms. A missing schedule in old JSON means a legacy countdown. */
object CountdownAlarm {
  const val KEY_ALARMS = "pref_countdown_alarms"
  const val KEY_REPEATS = "pref_countdown_alarm_repeats"
  const val KEY_SOUND = "pref_countdown_alarm_sound"
  const val KEY_VIBRATION = "pref_countdown_alarm_vibration"
  const val DEFAULT_REPEATS = 3

  enum class Mode { COUNTDOWN, DAILY, WEEKLY, MONTHLY, CUSTOM }
  enum class Result { EXACT, INVALID, UNAVAILABLE, EXACT_PERMISSION_REQUIRED }

  /** Wall time is local. Bit zero is Monday, bit six Sunday. Count includes the first ring. */
  data class Request(
    val name: String,
    val mode: Mode,
    val durationMillis: Long = 0L,
    val hour: Int = 0,
    val minute: Int = 0,
    val daysMask: Int = 0,
    val dayOfMonth: Int = 1,
    val ringCount: Int = DEFAULT_REPEATS,
    val intervalMinutes: Int = 1,
  ) {
    internal fun valid(): Boolean {
      if (ringCount !in 1..10 || intervalMinutes !in 1..120) return false
      if (mode == Mode.COUNTDOWN) return durationMillis in 1L..359_999_000L
      if (hour !in 0..23 || minute !in 0..59) return false
      return when (mode) {
        Mode.WEEKLY -> daysMask in 1..127 && Integer.bitCount(daysMask) == 1
        Mode.CUSTOM -> daysMask in 1..127
        Mode.MONTHLY -> dayOfMonth in 1..31
        else -> true
      }
    }
  }

  /** The next individual ring, including any follow-up still pending after a restart. */
  data class Entry @JvmOverloads constructor(
    val id: Long,
    val name: String,
    val deadlineMillis: Long,
    val durationMillis: Long,
    val mode: Mode = Mode.COUNTDOWN,
    val hour: Int = 0,
    val minute: Int = 0,
    val daysMask: Int = 0,
    val dayOfMonth: Int = 1,
    val ringCount: Int = DEFAULT_REPEATS,
    val intervalMinutes: Int = 0,
    val remainingRings: Int = ringCount,
    internal val lastDay: Long? = null,
  ) {
    internal val legacy get() = intervalMinutes == 0

    internal fun request() = Request(name, mode, durationMillis, hour, minute, daysMask,
      dayOfMonth, ringCount, intervalMinutes)
  }

  @JvmStatic
  fun alarms(context: Context): List<Entry> {
    val stored = SharedPreferencesUtils.getSharedPreferences(context).getString(KEY_ALARMS, null)
      ?: return emptyList()
    val array = runCatching { JSONArray(stored) }.getOrNull() ?: return emptyList()
    val legacyCount = repeats(context)
    return (0 until array.length()).mapNotNull { index ->
      // One invalid record must not hide all the valid alarms after it.
      runCatching {
        val item = array.getJSONObject(index)
        val old = !item.has("mode")
        val entry = Entry(
          item.getLong("id"), item.optString("name"), item.getLong("deadline"),
          item.getLong("duration"),
          mode = if (old) Mode.COUNTDOWN else Mode.valueOf(item.getString("mode")),
          hour = item.optInt("hour"), minute = item.optInt("minute"),
          daysMask = item.optInt("daysMask"), dayOfMonth = item.optInt("dayOfMonth", 1),
          ringCount = if (old) legacyCount else item.getInt("ringCount"),
          intervalMinutes = if (old) 0 else item.getInt("intervalMinutes"),
          remainingRings = if (old) legacyCount else item.getInt("remainingRings"),
          lastDay = if (item.has("lastDay")) item.getLong("lastDay") else null,
        )
        entry.takeIf { old || (it.request().valid() && it.remainingRings in 1..it.ringCount) }
      }.getOrNull()
    }.sortedBy { it.deadlineMillis }
  }

  /** Adds an alarm [durationMillis] from now and returns it. */
  @JvmStatic
  fun add(context: Context, name: String, durationMillis: Long): Entry {
    val now = System.currentTimeMillis()
    val existing = alarms(context)
    val id = maxOf(now, (existing.maxOfOrNull { it.id } ?: 0L) + 1)
    val entry = Entry(id, name.trim(), now + durationMillis, durationMillis, ringCount = repeats(context))
    save(context, existing + entry)
    return entry
  }

  /** Removes the alarm with [id], if it is still there. */
  @JvmStatic
  fun remove(context: Context, id: Long) {
    save(context, alarms(context).filterNot { it.id == id })
  }

  /** How many times a firing alarm repeats before it stops on its own. */
  @JvmStatic
  fun repeats(context: Context): Int =
    SharedPreferencesUtils.getSharedPreferences(context)
      .getString(KEY_REPEATS, null)
      ?.toIntOrNull()
      ?.coerceIn(1, 10)
      ?: DEFAULT_REPEATS

  internal fun save(context: Context, entries: List<Entry>) {
    val array = JSONArray()
    for (entry in entries) {
      array.put(
        JSONObject()
          .put("id", entry.id)
          .put("name", entry.name)
          .put("deadline", entry.deadlineMillis)
          .put("duration", entry.durationMillis)
          .apply {
            if (!entry.legacy) {
              put("mode", entry.mode.name)
              put("hour", entry.hour)
              put("minute", entry.minute)
              put("daysMask", entry.daysMask)
              put("dayOfMonth", entry.dayOfMonth)
              put("ringCount", entry.ringCount)
              put("intervalMinutes", entry.intervalMinutes)
              put("remainingRings", entry.remainingRings)
              entry.lastDay?.let { put("lastDay", it) }
            }
          }
      )
    }
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putString(KEY_ALARMS, array.toString())
      .apply()
  }
}
