package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.Context
import android.content.Intent
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager

object AssistantAvailability {
  const val STOP = "com.google.android.accessibility.talkback.assistant.STOP"
  @JvmStatic fun available(context: Context): Boolean = TalkBackService.isServiceActive() &&
    MeridianReaderGate.isEnabled(context) &&
    TalkBackService.getInstance()?.isYieldingToOtherScreenReader != true &&
    !PauseController.isPaused() && !DeviceLicenseManager.restricted(context)

  @JvmStatic fun changed(context: Context) {
    if (available(context)) {
      if (AssistantWakeSettings.enabled(context)) AssistantWakeService.start(context)
    } else {
      context.stopService(Intent(context, AssistantWakeService::class.java))
      if (!MeridianReaderGate.isEnabled(context)) {
        TaskAssistant.cancelForNewRequest()
        com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(context)
      }
      MeridianDirectActions.clear()
      MeridianAssistContext.clear()
      AssistantNativeRequest.cancelAll()
      context.sendBroadcast(Intent(STOP).setPackage(context.packageName))
    }
  }
}
