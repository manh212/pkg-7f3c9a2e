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

package com.google.android.accessibility.talkback.labeling

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests for the AI label suggestion switch: on unless the user turns it off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LabelSuggestionSettingsTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun onByDefault() {
    assertTrue(LabelSuggestionSettings.isEnabled(context))
  }

  @Test
  fun onWhenTheUserTurnsItOn() {
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putBoolean(context.getString(R.string.pref_ai_label_suggestion_key), true)
      .commit()

    assertTrue(LabelSuggestionSettings.isEnabled(context))
  }
}
