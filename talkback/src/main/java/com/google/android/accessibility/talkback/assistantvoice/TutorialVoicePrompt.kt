package com.google.android.accessibility.talkback.assistantvoice

import android.app.Activity
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper

object TutorialVoicePrompt {
  private val active = java.util.WeakHashMap<Activity, () -> Unit>()

  internal fun shouldOffer(licensed: Boolean, supported: Boolean, installed: Boolean, downloading: Boolean): Boolean =
    licensed && supported && !installed && !downloading

  fun continueWithOffer(activity: Activity, offer: Boolean, proceed: () -> Unit) {
    if (active.containsKey(activity)) {
      active[activity] = proceed
      return
    }
    if (!offer || !DeviceLicenseManager.isLicensed(activity)) {
      proceed()
      return
    }
    val models = AssistantVoiceModels.get(activity)
    if (!shouldOffer(true, models.isDeviceSupported(), models.isInstalled(), models.state is AssistantVoiceModels.State.Downloading)) {
      proceed()
      return
    }
    val dialog = A11yAlertDialogWrapper.materialDialogBuilder(activity)
      .setTitle("Giọng nói hướng dẫn")
      .setMessage("Bạn có muốn tải giọng nói trợ lý ngoại tuyến để nghe hướng dẫn tốt hơn không? Bạn vẫn có thể học trong khi tải.")
      .setPositiveButton("Tải xuống") { _, _ ->
        AssistantVoicePrefs.setEnabled(activity, true)
        AssistantVoicePrefs.markPrompted(activity)
        models.startDownload()
      }
      .setNegativeButton("Để sau", null)
      .setCancelable(true)
      .create()
    active[activity] = proceed
    dialog.setOnDismissListener {
      val next = active.remove(activity)
      if (!activity.isFinishing && !activity.isDestroyed) next?.invoke()
    }
    runCatching { dialog.show() }.onFailure {
      active.remove(activity)
      if (!activity.isFinishing && !activity.isDestroyed) proceed()
    }
  }
}
