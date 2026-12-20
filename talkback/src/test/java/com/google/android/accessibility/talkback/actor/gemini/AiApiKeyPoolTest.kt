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

package com.google.android.accessibility.talkback.actor.gemini

import com.google.android.accessibility.talkback.directtouch.FakeSharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiApiKeyPoolTest {
  private var fakeNow = 10_000L

  @Before
  fun setUp() {
    AiApiKeyPool.clearRuntimeState()
    fakeNow = 10_000L
    AiApiKeyPool.nowMs = { fakeNow }
  }

  @After
  fun tearDown() {
    AiApiKeyPool.clearRuntimeState()
    AiApiKeyPool.nowMs = { System.currentTimeMillis() }
  }

  @Test
  fun migratesLegacySingleKeyForGeminiAndOtherProviders() {
    val prefs = FakeSharedPreferences()
    prefs.edit().putString(GeminiApiKey.PREF_KEY, "legacy-gemini-key").apply()
    prefs.edit().putString(AiProvider.OPENAI.keyPref, "sk-legacy-openai").apply()

    val geminiKeys = AiApiKeyPool.list(prefs, AiProvider.GEMINI)
    assertEquals(1, geminiKeys.size)
    assertEquals("legacy-gemini-key", geminiKeys[0].key)
    assertEquals("legacy-gemini-key", AiProvider.GEMINI.apiKey(prefs))

    val openaiKeys = AiApiKeyPool.list(prefs, AiProvider.OPENAI)
    assertEquals(1, openaiKeys.size)
    assertEquals("sk-legacy-openai", openaiKeys[0].key)
    assertEquals("sk-legacy-openai", AiProvider.OPENAI.apiKey(prefs))
  }

  @Test
  fun addEditEnableDisableAndDeleteKeys() {
    val prefs = FakeSharedPreferences()
    val first = AiApiKeyPool.add(prefs, AiProvider.OPENAI, "sk-key-1111", "Primary")
    val second = AiApiKeyPool.add(prefs, AiProvider.OPENAI, "sk-key-2222", "Backup")
    assertNotNull(first)
    assertNotNull(second)
    // Duplicate rejected.
    assertNull(AiApiKeyPool.add(prefs, AiProvider.OPENAI, "sk-key-1111", "Dup"))
    assertEquals(2, AiApiKeyPool.list(prefs, AiProvider.OPENAI).size)
    assertEquals("sk-key-1111", AiApiKeyPool.currentKey(prefs, AiProvider.OPENAI))

    // Edit label and value.
    assertTrue(AiApiKeyPool.update(prefs, AiProvider.OPENAI, first!!.id, "sk-key-1111-new", "Main", true))
    assertEquals("sk-key-1111-new", AiApiKeyPool.currentKey(prefs, AiProvider.OPENAI))

    // Disable first -> active switches to second.
    assertTrue(AiApiKeyPool.update(prefs, AiProvider.OPENAI, first.id, "sk-key-1111-new", "Main", false))
    assertEquals("sk-key-2222", AiApiKeyPool.currentKey(prefs, AiProvider.OPENAI))

    // Delete second -> no enabled keys left.
    assertTrue(AiApiKeyPool.delete(prefs, AiProvider.OPENAI, second!!.id))
    assertEquals("", AiApiKeyPool.currentKey(prefs, AiProvider.OPENAI))
  }

  @Test
  fun onErrorRotationSwitchesOnQuotaAndRecoversAfterCooldown() {
    val prefs = FakeSharedPreferences()
    AiApiKeyPool.add(prefs, AiProvider.GEMINI, "key-A", "A")
    AiApiKeyPool.add(prefs, AiProvider.GEMINI, "key-B", "B")
    AiApiKeyPool.add(prefs, AiProvider.GEMINI, "key-C", "C")

    assertEquals(listOf("key-A", "key-B", "key-C"), AiApiKeyPool.candidateKeys(prefs, AiProvider.GEMINI))

    // key-A hits HTTP 429 QUOTA -> cools down for 60s, active advances to key-B.
    AiApiKeyPool.reportFailure(prefs, AiProvider.GEMINI, "key-A", GeminiFailure.Kind.QUOTA, 60_000L)
    assertEquals(listOf("key-B", "key-C", "key-A"), AiApiKeyPool.candidateKeys(prefs, AiProvider.GEMINI))

    // Advance time past cooldown -> key-A is healthy again.
    fakeNow += 61_000L
    val entries = AiApiKeyPool.list(prefs, AiProvider.GEMINI)
    assertEquals(AiApiKeyPool.KeyHealth.Ready, AiApiKeyPool.healthOf(AiProvider.GEMINI, entries[0]))
  }

  @Test
  fun invalidKeyIsSkippedUntilEdited() {
    val prefs = FakeSharedPreferences()
    val a = AiApiKeyPool.add(prefs, AiProvider.GROQ, "gsk-bad", "A")!!
    AiApiKeyPool.add(prefs, AiProvider.GROQ, "gsk-good", "B")

    AiApiKeyPool.reportFailure(prefs, AiProvider.GROQ, "gsk-bad", GeminiFailure.Kind.API_KEY)
    assertEquals(listOf("gsk-good"), AiApiKeyPool.candidateKeys(prefs, AiProvider.GROQ))

    // Editing the bad key clears its invalid state.
    assertTrue(AiApiKeyPool.update(prefs, AiProvider.GROQ, a.id, "gsk-fixed", "A", true))
    assertEquals(AiApiKeyPool.KeyHealth.Ready, AiApiKeyPool.healthOf(AiProvider.GROQ, a.copy(key = "gsk-fixed")))
    assertEquals(2, AiApiKeyPool.candidateKeys(prefs, AiProvider.GROQ).size)
  }

  @Test
  fun roundRobinRotatesEveryRequest() {
    val prefs = FakeSharedPreferences()
    AiApiKeyPool.add(prefs, AiProvider.CLAUDE, "sk-ant-1")
    AiApiKeyPool.add(prefs, AiProvider.CLAUDE, "sk-ant-2")
    AiApiKeyPool.add(prefs, AiProvider.CLAUDE, "sk-ant-3")
    AiApiKeyPool.setRotationMode(prefs, AiProvider.CLAUDE, AiApiKeyPool.RotationMode.ROUND_ROBIN)

    val firstCall = AiApiKeyPool.candidateKeys(prefs, AiProvider.CLAUDE).first()
    val secondCall = AiApiKeyPool.candidateKeys(prefs, AiProvider.CLAUDE).first()
    val thirdCall = AiApiKeyPool.candidateKeys(prefs, AiProvider.CLAUDE).first()
    assertEquals(setOf("sk-ant-1", "sk-ant-2", "sk-ant-3"), setOf(firstCall, secondCall, thirdCall))
  }

  @Test
  fun busyOrTimeoutDoesNotPenalizeKey() {
    val prefs = FakeSharedPreferences()
    val entry = AiApiKeyPool.add(prefs, AiProvider.OPENAI, "sk-1")!!
    AiApiKeyPool.add(prefs, AiProvider.OPENAI, "sk-2")

    AiApiKeyPool.reportFailure(prefs, AiProvider.OPENAI, "sk-1", GeminiFailure.Kind.BUSY)
    AiApiKeyPool.reportFailure(prefs, AiProvider.OPENAI, "sk-1", GeminiFailure.Kind.TIMEOUT)
    assertEquals(AiApiKeyPool.KeyHealth.Ready, AiApiKeyPool.healthOf(AiProvider.OPENAI, entry))
    assertEquals("sk-1", AiApiKeyPool.currentKey(prefs, AiProvider.OPENAI))
  }

  @Test
  fun allPoolPreferenceKeysContainApiKeyForBackupExclusion() {
    for (provider in AiProvider.entries) {
      assertTrue(AiApiKeyPool.keysPref(provider).contains("api_key", ignoreCase = true))
      assertTrue(AiApiKeyPool.activeIdPref(provider).contains("api_key", ignoreCase = true))
      assertTrue(AiApiKeyPool.rotationModePref(provider).contains("api_key", ignoreCase = true))
    }
  }
}
