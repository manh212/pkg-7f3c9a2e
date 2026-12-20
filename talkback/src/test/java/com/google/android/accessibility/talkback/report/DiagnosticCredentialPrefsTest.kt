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

import com.google.android.libraries.accessibility.utils.log.DiagnosticCredentials
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiagnosticCredentialPrefsTest {
  @Test
  fun diagnosticsMaskApiKeyPoolAndIndividualInactiveKeys() {
    val activeKey = "test-fixture-active-credential"
    val inactiveKey = "test-fixture-inactive-credential"
    val poolName = "pref_ai_other_api_keys"
    val pool = JSONArray()
      .put(JSONObject().put("key", activeKey).put("enabled", true))
      .put(JSONObject().put("key", inactiveKey).put("enabled", false))
      .toString()
    val prefs = mapOf(
      poolName to pool,
      "pref_ai_service_api_key" to activeKey,
      "pref_ai_other_api_key_rotation" to "on_error",
      "unrelated" to "keep-me",
    )
    val configured = DiagnosticCredentialPrefs.configuredKeys(prefs, "")
    assertEquals(setOf(activeKey, inactiveKey), configured.filter(String::isNotEmpty).toSet())
    assertEquals(
      listOf(
        "pref_ai_other_api_key_rotation = on_error (String)",
        "$poolName = [redacted] (String)",
        "pref_ai_service_api_key = [redacted] (String)",
        "unrelated = keep-me (String)",
      ),
      PrefsDigest.readableLines(prefs),
    )
    assertEquals(
      "$poolName = [redacted] (String)",
      DiagnosticCredentials.redactExport("$poolName = $pool (String)"),
    )
    DiagnosticCredentials.setConfiguredKeys(configured)
    try {
      val error = "provider error: $activeKey and $inactiveKey"
      assertFalse(DiagnosticCredentials.redact(error).contains(activeKey))
      assertEquals("provider error: [redacted] and [redacted]", DiagnosticCredentials.redact(error))
    } finally {
      DiagnosticCredentials.setConfiguredKeys(emptyList())
    }
  }
}
