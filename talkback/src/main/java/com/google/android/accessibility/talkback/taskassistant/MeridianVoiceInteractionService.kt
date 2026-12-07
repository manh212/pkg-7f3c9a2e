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

package com.google.android.accessibility.talkback.taskassistant

import android.content.ComponentName
import android.content.Context
import android.service.voice.VoiceInteractionService

/**
 * Registers Meridian Assistant as an Android system digital assistant so users can invoke it via
 * power-button long press, corner swipe, home long press, or Bluetooth headset buttons (including
 * from the lock screen).
 */
class MeridianVoiceInteractionService : VoiceInteractionService() {

  override fun onReady() {
    super.onReady()
    active = this
    if (AssistantAvailability.available(this) && AssistantWakeSettings.enabled(this)) AssistantWakeService.start(this)
  }

  override fun onLaunchVoiceAssistFromKeyguard() {
    if (!AssistantAvailability.available(this)) return
    MeridianAssistContext.begin()
    startActivity(android.content.Intent(this, AssistantConversationActivity::class.java)
      .putExtra("listen", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
  }

  override fun onShutdown() {
    if (active === this) active = null
    stopService(android.content.Intent(this, AssistantWakeService::class.java))
    MeridianAssistContext.clear()
    super.onShutdown()
  }

  override fun onDestroy() {
    if (active === this) active = null
    super.onDestroy()
  }

  companion object {
    @Volatile private var active: MeridianVoiceInteractionService? = null
    fun wake() {
      val service = active ?: return
      if (!AssistantAvailability.available(service)) return
      val locked = service.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
      val flags = if (locked) 0 else android.service.voice.VoiceInteractionSession.SHOW_WITH_ASSIST or
        android.service.voice.VoiceInteractionSession.SHOW_WITH_SCREENSHOT
      runCatching { service.showSession(null, flags) }
    }

    @JvmStatic
    fun isDefaultAssistant(context: Context): Boolean {
      if (android.os.Build.VERSION.SDK_INT >= 29 && runCatching {
          context.getSystemService(android.app.role.RoleManager::class.java)
            ?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) == true
        }.getOrDefault(false)) return true
      val selected = listOf("assistant", "voice_interaction_service").mapNotNull { key ->
        runCatching { android.provider.Settings.Secure.getString(context.contentResolver, key) }
          .getOrNull()?.let(ComponentName::unflattenFromString)
      }
      if (selected.any { it.packageName == context.packageName && it.className in setOf(
          MeridianVoiceInteractionService::class.java.name, MeridianAssistActivity::class.java.name) }) return true
      return runCatching {
        isActiveService(context.applicationContext,
          ComponentName(context.applicationContext, MeridianVoiceInteractionService::class.java))
      }.getOrDefault(false)
    }
  }
}
