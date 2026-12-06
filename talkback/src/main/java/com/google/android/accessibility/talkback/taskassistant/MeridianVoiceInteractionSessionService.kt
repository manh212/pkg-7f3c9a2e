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

import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration

class MeridianVoiceInteractionSessionService : VoiceInteractionSessionService() {
  override fun onNewSession(args: Bundle?): VoiceInteractionSession = MeridianVoiceInteractionSession(this)
}

class MeridianVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
  private val main = Handler(Looper.getMainLooper())
  private var token = 0L
  private var dispatched = false
  private var shown = false
  private val launch = Runnable { dispatch() }
  private fun locked(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

  override fun onPrepareShow(args: Bundle?, showFlags: Int) {
    super.onPrepareShow(args, showFlags)
    setUiEnabled(false)
    main.removeCallbacksAndMessages(null)
    token = MeridianAssistContext.begin()
    MeridianDirectActions.clear()
    dispatched = false
    shown = false
  }

  override fun onHandleAssist(state: AssistState) {
    if (Build.VERSION.SDK_INT >= 29 && !locked() && state.index == 0) {
      MeridianAssistContext.updateAssist(state.assistStructure, state.assistContent, token)
      val packageName = state.assistStructure?.activityComponent?.packageName.orEmpty()
      MeridianDirectActions.discover(this, state.activityId, packageName, token)
      if (shown) main.post(launch)
    }
  }

  @Suppress("DEPRECATION")
  override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
    if (!locked()) MeridianAssistContext.updateAssist(structure, content, token)
    if (shown) main.post(launch)
  }

  override fun onHandleScreenshot(screenshot: Bitmap?) {
    if (!locked()) MeridianAssistContext.updateScreenshot(screenshot, token)
  }

  override fun onShow(args: Bundle?, showFlags: Int) {
    super.onShow(args, showFlags)
    shown = true
    if (showFlags and SHOW_SOURCE_ACTIVITY != 0) dispatched = true
    else main.postDelayed(launch, if (showFlags and SHOW_WITH_ASSIST != 0 && !locked()) 500L else 0L)
    val invocation = token
    main.postDelayed({ if (shown && token == invocation) hide() }, 60_000L)
  }

  private fun dispatch() {
    if (!shown || dispatched || token != MeridianAssistContext.token()) return
    if (!AssistantAvailability.available(context)) { hide(); return }
    dispatched = true
    main.removeCallbacks(launch)
    val service = TalkBackService.getInstance()
    if (locked() || service == null || !TalkBackService.isServiceActive()) {
      if (locked()) MeridianAssistContext.clear()
      startAssistantActivity(Intent(context, AssistantConversationActivity::class.java).putExtra("listen", true))
    } else if (!service.startAssistantVoiceListening()) MeridianAssistantIntegration.triggerAssistant(context, null)
  }

  override fun onDirectActionsInvalidated(activityId: ActivityId) {
    if (Build.VERSION.SDK_INT >= 29 && !locked()) MeridianDirectActions.refresh(this, activityId, token)
  }

  override fun onRequestConfirmation(request: ConfirmationRequest) {
    if (!AssistantAvailability.available(context) || locked()) { request.sendConfirmationResult(false, null); return }
    AssistantNativeRequest.present(this, request, request.voicePrompt?.getVoicePromptAt(0)?.toString().orEmpty().ifBlank { "Yêu cầu từ ứng dụng" }, listOf("Đồng ý", "Không")) { index ->
      request.sendConfirmationResult(index == 0 && !locked(), null)
    }
  }

  override fun onRequestPickOption(request: PickOptionRequest) {
    if (!AssistantAvailability.available(context) || locked() || request.options.size !in 1..20) { request.cancel(); return }
    AssistantNativeRequest.present(this, request, request.voicePrompt?.getVoicePromptAt(0)?.toString().orEmpty().ifBlank { "Yêu cầu từ ứng dụng" }, request.options.map { it.label.toString() }) { index ->
      if (index == null || locked()) request.cancel()
      else request.sendPickOptionResult(arrayOf(request.options[index]), null)
    }
  }

  override fun onRequestCompleteVoice(request: CompleteVoiceRequest) {
    if (!AssistantAvailability.available(context) || locked()) { request.cancel(); return }
    AssistantNativeRequest.present(this, request, request.voicePrompt?.getVoicePromptAt(0)?.toString().orEmpty().ifBlank { "Yêu cầu từ ứng dụng" }, listOf("Đóng")) { _ -> request.sendCompleteResult(null) }
  }

  override fun onRequestAbortVoice(request: AbortVoiceRequest) {
    if (!AssistantAvailability.available(context) || locked()) { request.cancel(); return }
    AssistantNativeRequest.present(this, request, request.voicePrompt?.getVoicePromptAt(0)?.toString().orEmpty().ifBlank { "Yêu cầu từ ứng dụng" }, listOf("Đóng")) { _ -> request.sendAbortResult(null) }
  }

  override fun onRequestCommand(request: CommandRequest) { request.cancel() }
  override fun onCancelRequest(request: Request) { AssistantNativeRequest.cancel(request) }
  override fun onLockscreenShown() { clear(); super.onLockscreenShown() }
  override fun onHide() { clear(); super.onHide() }
  override fun onDestroy() { clear(); super.onDestroy() }
  private fun clear() {
    shown = false
    main.removeCallbacksAndMessages(null)
    MeridianDirectActions.clear()
    AssistantNativeRequest.cancelAll()
    MeridianAssistContext.clear()
  }
}
