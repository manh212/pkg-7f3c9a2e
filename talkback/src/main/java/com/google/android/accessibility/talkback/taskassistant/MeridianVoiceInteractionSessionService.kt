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

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration

/** Creates [MeridianVoiceInteractionSession] instances when the system triggers Assist. */
class MeridianVoiceInteractionSessionService : VoiceInteractionSessionService() {
  override fun onNewSession(args: Bundle?): VoiceInteractionSession =
    MeridianVoiceInteractionSession(this)
}

/**
 * Handles system assist triggers (power button, corner swipe, headset, lock screen): captures
 * system-supplied screenshot/URL/structure into [MeridianAssistContext] and immediately starts
 * Meridian's unified voice assistant listener without leaving the current app.
 */
class MeridianVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
  private val mainHandler = Handler(Looper.getMainLooper())

  override fun onHandleAssist(state: AssistState) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      MeridianAssistContext.updateAssist(state.assistStructure, state.assistContent)
    }
  }

  @Suppress("DEPRECATION")
  override fun onHandleAssist(
    data: Bundle?,
    structure: AssistStructure?,
    content: AssistContent?,
  ) {
    MeridianAssistContext.updateAssist(structure, content)
  }

  override fun onHandleScreenshot(screenshot: Bitmap?) {
    MeridianAssistContext.updateScreenshot(screenshot)
  }

  override fun onShow(args: Bundle?, showFlags: Int) {
    super.onShow(args, showFlags)
    val service = TalkBackService.getInstance()
    if (service != null) {
      // Close the empty system session window first so focus and audio return cleanly to Meridian.
      hide()
      mainHandler.post {
        if (!service.startAssistantVoiceListening()) {
          MeridianAssistantIntegration.triggerAssistant(context, null)
        }
      }
    } else {
      hide()
      runCatching {
        context.startActivity(
          Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
      }
    }
  }
}
