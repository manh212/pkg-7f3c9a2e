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

package com.google.android.accessibility.talkback.status

import android.content.res.Configuration
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.monitor.BatteryMonitor
import com.google.android.accessibility.talkback.utils.DateTimeUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusReaderTimeTest {
  private val app = RuntimeEnvironment.getApplication()
  private val context = app.createConfigurationContext(
    Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag("vi")) },
  )
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val reader = StatusReader(context, BatteryMonitor(context))

  @Before
  fun setUp() {
    val zone = ZoneId.systemDefault()
    val time = LocalDateTime.of(2026, 11, 30, 14, 0, 7)
    DateTimeUtils.setMockClock(Clock.fixed(time.atZone(zone).toInstant(), zone))
    prefs.edit().clear()
      .putString(
        context.getString(R.string.pref_time_feedback_format_key),
        context.getString(R.string.pref_time_feedback_format_values_24_hour),
      ).commit()
    StatusItem.entries.filter { it != StatusItem.TIME }.forEach {
      StatusSettings.setEnabled(prefs, it, false)
    }
  }

  @After
  fun tearDown() {
    DateTimeUtils.resetMockClock()
    prefs.edit().clear().commit()
  }

  @Test
  fun statusIncludesSecondsOnlyWhenEnabled() {
    assertEquals("14 giờ", reader.describe())
    prefs.edit().putBoolean(StatusSettings.PREF_READ_SECONDS, true).commit()

    assertEquals("14 giờ 0 phút 7 giây", reader.describe())
    assertEquals("14 giờ", DateTimeUtils.getCurrentTime(context))
  }

  @Test
  fun statusWithSecondsRespectsTwelveHourSpeech() {
    prefs.edit().putBoolean(StatusSettings.PREF_READ_SECONDS, true)
      .putString(
        context.getString(R.string.pref_time_feedback_format_key),
        context.getString(R.string.pref_time_feedback_format_values_12_hour),
      ).commit()

    assertEquals("2 giờ 0 phút 7 giây chiều", reader.describe())
  }

  @Test
  fun secondsDoNotAddTimeWhenTheTimeItemIsDisabled() {
    prefs.edit().putBoolean(StatusSettings.PREF_READ_SECONDS, true).commit()
    StatusSettings.setEnabled(prefs, StatusItem.TIME, false)

    assertEquals("", reader.describe())
  }
}
