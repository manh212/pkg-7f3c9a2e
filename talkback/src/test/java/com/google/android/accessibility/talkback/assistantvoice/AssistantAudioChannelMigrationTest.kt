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

package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.talkback.recognition.DescriptionSettings
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantAudioChannelMigrationTest {
  @Test
  fun freshInstallDefaultsAllFourAssistantsToMedia() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().clear().commit()

    assertEquals(FailoverTextToSpeech.STREAM_VALUE_MEDIA, AssistantVoicePrefs.stream(context))
    assertEquals(LiveScreenControlSettings.CHANNEL_MEDIA, LiveScreenControlSettings.audioChannel(prefs))
    assertTrue(DescriptionTarget.SCREEN.load(prefs).media)
    assertEquals(AudioAttributes.USAGE_MEDIA, DescriptionTarget.SCREEN.load(prefs).usage)
    assertTrue(DescriptionTarget.CAMERA.load(prefs).media)
    assertEquals(AudioAttributes.USAGE_MEDIA, DescriptionTarget.CAMERA.load(prefs).usage)
  }

  @Test
  fun existingAccessibilitySettingsMigrateOnceToMediaAndPreserveLaterUserChanges() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .clear()
      .putString(AssistantVoicePrefs.PREF_STREAM, FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY)
      .putString(LiveScreenControlSettings.PREF_AUDIO_CHANNEL, LiveScreenControlSettings.CHANNEL_ACCESSIBILITY)
      .putBoolean("pref_screen_narration_media", false)
      .putBoolean("pref_camera_narration_media", false)
      .commit()

    AssistantAudioChannelMigration.ensureMigrated(prefs)

    assertTrue(prefs.getBoolean(AssistantAudioChannelMigration.PREF_MIGRATED, false))
    assertEquals(FailoverTextToSpeech.STREAM_VALUE_MEDIA, AssistantVoicePrefs.stream(context))
    assertEquals(LiveScreenControlSettings.CHANNEL_MEDIA, LiveScreenControlSettings.audioChannel(prefs))
    assertTrue(DescriptionTarget.SCREEN.load(prefs).media)
    assertTrue(DescriptionTarget.CAMERA.load(prefs).media)

    // User manually changes channels back after migration; second run must NOT overwrite them.
    prefs.edit()
      .putString(AssistantVoicePrefs.PREF_STREAM, FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY)
      .putString(LiveScreenControlSettings.PREF_AUDIO_CHANNEL, LiveScreenControlSettings.CHANNEL_ACCESSIBILITY)
      .commit()
    DescriptionTarget.SCREEN.save(prefs, DescriptionSettings(media = false))
    DescriptionTarget.CAMERA.save(prefs, DescriptionSettings(media = false))

    AssistantAudioChannelMigration.ensureMigrated(prefs)

    assertEquals(FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY, AssistantVoicePrefs.stream(context))
    assertEquals(LiveScreenControlSettings.CHANNEL_ACCESSIBILITY, LiveScreenControlSettings.audioChannel(prefs))
    assertFalse(DescriptionTarget.SCREEN.load(prefs).media)
    assertFalse(DescriptionTarget.CAMERA.load(prefs).media)
  }

  @Test
  fun storeSearchNormalizesVietnameseAndRanksTitleFirst() {
    val needle = KeyboardStoreFragment.normalizeSearchText("ban phim")
    assertEquals(0, KeyboardStoreFragment.searchMatchRank(
      needle = needle,
      title = "Bàn phím Tiếng Việt",
      id = "vietnamese_keyboard",
      author = "Meridian",
      tagline = "Gõ tiếng Việt",
      description = "",
    ))
    assertEquals(3, KeyboardStoreFragment.searchMatchRank(
      needle = KeyboardStoreFragment.normalizeSearchText("dieu khien"),
      title = "Meridian",
      id = "other",
      author = "Meridian",
      tagline = "Điều khiển điện thoại",
      description = "",
    ))
    assertEquals(-1, KeyboardStoreFragment.searchMatchRank(
      needle = KeyboardStoreFragment.normalizeSearchText("khong ton tai"),
      title = "Bàn phím Braille",
      id = "braille_keyboard",
      author = "Meridian",
      tagline = "Nhập chữ nổi",
      description = "",
    ))
  }

  @Test
  @Config(sdk = [32, 33, 34])
  fun liveScreenControlCommandRemainsDiscoverable() {
    val context = RuntimeEnvironment.getApplication()
    val label = ExtendedCommandActions.labelFor(context, ExtendedCommandActions.ACTION_LIVE_SCREEN_CONTROL)
    assertEquals("Bật hoặc tắt điều khiển màn hình trợ lý trực tuyến", label)
  }

  @Test
  @Config(sdk = [32, 33])
  fun unsupportedScreenControlCommandAnnouncesAndroidRequirementOnce() {
    val feedback = mutableListOf<String>()
    val handled = ExtendedCommandActions.perform(
      RuntimeEnvironment.getApplication(),
      ExtendedCommandActions.ACTION_LIVE_SCREEN_CONTROL,
    ) { feedback.add(it) }
    assertTrue(handled)
    assertEquals(listOf("Phiên bản Android này không được hỗ trợ. Cần Android 14 trở lên."), feedback)
  }
}
