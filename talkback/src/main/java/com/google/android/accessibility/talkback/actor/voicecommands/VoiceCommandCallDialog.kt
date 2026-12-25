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

package com.google.android.accessibility.talkback.actor.voicecommands

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.taskassistant.TaskAssistant
import org.json.JSONObject

/**
 * Accessibility overlay dialogs for Meridian Assistant's call, message, and contact-selection
 * flows: lets the user pick a calling/messaging platform (Phone, Zalo, Messenger, WhatsApp, SMS)
 * or pick one contact when several share a name.
 */
object VoiceCommandCallDialog {
  private var activeDialog: AlertDialog? = null

  @JvmStatic fun dismissAll() {
    activeDialog?.dismiss()
    activeDialog = null
  }

  private data class PlatformOption(
    val label: String,
    val run: () -> Unit,
  )

  /**
   * Shows the confirmation for [number] with all available calling platforms (Phone, Zalo,
   * Messenger, WhatsApp). [onDialFallback] runs when the call permission is missing and the
   * dialler was opened with the number filled in instead.
   */
  @JvmStatic
  fun show(context: Context, number: String, onDialFallback: () -> Unit) {
    showCallPlatforms(context, VoiceCommandPhoneNumbers.grouped(number), number, onDialFallback)
  }

  @JvmStatic
  fun showCallPlatforms(
    context: Context,
    displayName: String,
    number: String,
    onDialFallback: () -> Unit,
  ) {
    val options = mutableListOf<PlatformOption>()
    if (number.isNotBlank()) options.add(
      PlatformOption(context.getString(R.string.voice_platform_phone)) {
        placeCall(context, number, onDialFallback)
      }
    )
    if (VoiceCommandMessages.isAppInstalled(context, VoiceCommandMessages.App.ZALO)) {
      options.add(
        PlatformOption("Zalo") {
          launchCallApp(context, VoiceCommandMessages.App.ZALO, displayName, number)
        }
      )
    }
    if (VoiceCommandMessages.isAppInstalled(context, VoiceCommandMessages.App.MESSENGER)) {
      options.add(
        PlatformOption("Messenger") {
          launchCallApp(context, VoiceCommandMessages.App.MESSENGER, displayName, number)
        }
      )
    }
    if (VoiceCommandMessages.isAppInstalled(context, VoiceCommandMessages.App.WHATSAPP)) {
      options.add(
        PlatformOption("WhatsApp") {
          launchCallApp(context, VoiceCommandMessages.App.WHATSAPP, displayName, number)
        }
      )
    }
    if (VoiceCommandMessages.isAppInstalled(context, VoiceCommandMessages.App.TELEGRAM)) {
      options.add(PlatformOption("Telegram") {
        launchCallApp(context, VoiceCommandMessages.App.TELEGRAM, displayName, number)
      })
    }

    if (options.isEmpty()) {
      com.google.android.accessibility.talkback.appstore.PluginHostBridge.speak("Chưa tìm được liên hệ hoặc ứng dụng gọi phù hợp", false)
      return
    }
    val labels = options.map { it.label }.toTypedArray()
    runCatching {
      val dialog =
        AlertDialog.Builder(themedContext(context))
          .setTitle(context.getString(R.string.voice_call_choose_platform_title, displayName))
          .setItems(labels) { _, which -> options[which].run() }
          .setNegativeButton(R.string.voice_commands_nevermind, null)
          .create()
      showOverlay(dialog)
    }
  }

  @JvmStatic
  fun buildCallAppGoal(
    appDisplayName: String,
    displayName: String,
    number: String,
    confirmBeforeCall: Boolean,
  ): String {
    val identity = if (number.isBlank()) displayName else "$displayName, số $number"
    val tail = if (confirmBeforeCall) {
      "Xác nhận trước khi gọi và chỉ báo hoàn thành khi màn hình cho thấy đang bắt đầu cuộc gọi đúng người."
    } else {
      "Thực hiện gọi ngay khi tìm đúng người, không cần hỏi xác nhận, và chỉ báo hoàn thành khi màn hình cho thấy đang bắt đầu cuộc gọi đúng người."
    }
    return "Gọi ${JSONObject.quote(identity)} bằng $appDisplayName. " +
      "Tìm đúng người trong ứng dụng. Hỏi lại khi có nhiều người phù hợp. " + tail
  }

  @JvmStatic
  fun launchCallApp(
    context: Context,
    app: VoiceCommandMessages.App,
    displayName: String,
    number: String,
  ): Boolean {
    if (!VoiceCommandMessages.isAppInstalled(context, app)) return false
    val service = TalkBackService.getInstance() ?: return false
    val confirmBeforeCall =
      com.google.android.accessibility.talkback.taskassistant.AssistantActionSettings.confirmationsEnabled(context)
    val goal = buildCallAppGoal(VoiceCommandMessages.displayName(context, app), displayName, number, confirmBeforeCall)
    if (goal.length > 4000) {
      com.google.android.accessibility.talkback.appstore.PluginHostBridge.speak("Yêu cầu quá dài", false)
      return true
    }
    val handled = TaskAssistant.runAiFromVoice(service, goal)
    if (!handled) com.google.android.accessibility.talkback.appstore.PluginHostBridge.speak("Hãy chọn mô hình AI trong cài đặt trợ lý để tìm đúng người và thực hiện cuộc gọi", false)
    return true
  }

  /**
   * Shows all installed messaging platforms (SMS, Zalo, Messenger, WhatsApp) for [displayName]
   * and invokes [onSelected] with the chosen platform.
   */
  @JvmStatic
  fun showMessagePlatforms(
    context: Context,
    displayName: String,
    onSelected: (VoiceCommandMessages.App) -> Unit,
  ) {
    val apps = VoiceCommandMessages.availableMessageApps(context)
    val labels = apps.map { VoiceCommandMessages.displayName(context, it) }.toTypedArray()
    runCatching {
      val dialog =
        AlertDialog.Builder(themedContext(context))
          .setTitle(context.getString(R.string.voice_message_choose_platform_title, displayName))
          .setItems(labels) { _, which -> onSelected(apps[which]) }
          .setNegativeButton(R.string.voice_commands_nevermind, null)
          .create()
      showOverlay(dialog)
    }
  }

  /**
   * Shows a chooser when several contacts match a spoken name so the user can pick one with a
   * single tap instead of repeating the whole command.
   */
  @JvmStatic
  fun showContactChooser(
    context: Context,
    title: String,
    names: List<String>,
    onSelected: (String) -> Unit,
  ) {
    val items = names.toTypedArray()
    runCatching {
      val dialog =
        AlertDialog.Builder(themedContext(context))
          .setTitle(title)
          .setItems(items) { _, which -> onSelected(items[which]) }
          .setNegativeButton(R.string.voice_commands_nevermind, null)
          .create()
      showOverlay(dialog)
    }
  }

  /**
   * Places the call to [number] when the call permission is held; without it, opens the
   * dialler with the number filled in, for the user to press the call button there.
   */
  @JvmStatic
  fun placeCall(context: Context, number: String, onDialFallback: () -> Unit) {
    if (VoiceCommandPhoneNumbers.parseNumber(number) == null) return
    if (!com.google.android.accessibility.talkback.taskassistant.AssistantActionSettings.confirmationsEnabled(context)) {
      placeConfirmedCall(context, number, onDialFallback)
      return
    }
    runCatching {
      val dialog = AlertDialog.Builder(themedContext(context))
        .setTitle("Xác nhận cuộc gọi")
        .setMessage("Gọi ${VoiceCommandPhoneNumbers.grouped(number)}?")
        .setPositiveButton("Gọi") { _, _ -> placeConfirmedCall(context, number, onDialFallback) }
        .setNegativeButton(R.string.voice_commands_nevermind, null)
        .create()
      showOverlay(dialog)
    }
  }

  private fun placeConfirmedCall(context: Context, number: String, onDialFallback: () -> Unit) {
    if (!TalkBackService.isServiceActive() ||
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true ||
        com.google.android.accessibility.talkback.pause.PauseController.isPaused()) return
    val uri = Uri.parse("tel:" + Uri.encode(number))
    val granted =
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
        PackageManager.PERMISSION_GRANTED
    val intent =
      Intent(if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val started = runCatching { context.startActivity(intent) }.isSuccess
    if (!started) {
      com.google.android.accessibility.talkback.appstore.PluginHostBridge.speak("Chưa mở được ứng dụng Điện thoại", false)
      return
    }
    if (!granted) {
      onDialFallback()
    }
  }

  private fun themedContext(context: Context): Context =
    if (context is android.app.Activity) context
    else android.view.ContextThemeWrapper(context, R.style.TalkbackBaseTheme)

  /**
   * Shows a dialog as an accessibility overlay. The dialog is opened from the
   * accessibility service, whose context has no window token: a plain show() throws
   * BadTokenException and kills the process, so the overlay type is set first.
   */
  private fun showOverlay(dialog: AlertDialog) {
    dismissAll()
    activeDialog = dialog
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    runCatching { dialog.show() }.onFailure { activeDialog = null }
  }
}
