/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.report

import android.content.Context
import android.content.SharedPreferences
import android.text.InputFilter
import android.widget.EditText
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.DiagnosticCredentials

object DiagnosticCredentialPrefs {
  private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
    if (key == null || DiagnosticCredentials.isCredentialPreference(key)) refresh(prefs)
  }

  @JvmStatic
  fun install(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.registerOnSharedPreferenceChangeListener(listener)
    refresh(prefs)
  }

  fun refresh(context: Context) = refresh(SharedPreferencesUtils.getSharedPreferences(context))

  private fun refresh(prefs: SharedPreferences) {
    val keys = buildList {
      add(BuildConfig.GEMINI_API_KEY)
      for ((key, value) in prefs.all) {
        if (!DiagnosticCredentials.isCredentialPreference(key)) continue
        when (value) {
          is String -> add(value)
          is Set<*> -> addAll(value.filterIsInstance<String>())
        }
      }
    }
    DiagnosticCredentials.setConfiguredKeys(keys)
  }

  fun watchKeyEntry(field: EditText) {
    DiagnosticCredentials.rememberInput(field.text.toString())
    field.filters = field.filters + InputFilter { source, start, end, dest, dstart, dend ->
      val candidate = buildString {
        append(dest, 0, dstart)
        append(source, start, end)
        append(dest, dend, dest.length)
      }
      DiagnosticCredentials.rememberInput(candidate)
      null
    }
  }
}
