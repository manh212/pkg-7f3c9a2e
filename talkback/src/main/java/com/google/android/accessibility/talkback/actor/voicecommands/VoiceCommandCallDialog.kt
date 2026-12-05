/*
 * Copyright 2026 SandFly contributors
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
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R

/**
 * Accessibility overlay dialogs for Meridian Assistant's call, message, and contact-selection
 * flows: lets the user pick a calling/messaging platform (Phone, Zalo, Messenger, WhatsApp, SMS)
 * or pick one contact when several share a name.
 */
object VoiceCommandCallDialog {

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

  /**
   * Shows all available calling platforms for [displayName] ([number]): Phone is always included,
   * followed by installed calling apps (Zalo, Messenger, WhatsApp).
   */
  @JvmStatic
  fun showCallPlatforms(
    context: Context,
    displayName: String,
    number: String,
    onDialFallback: () -> Unit,
  ) {
    val options = mutableListOf<PlatformOption>()
    options.add(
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

    val labels = options.map { it.label }.toTypedArray()
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(context.getString(R.string.voice_call_choose_platform_title, displayName))
        .setItems(labels) { _, which -> options[which].run() }
        .setNegativeButton(R.string.voice_commands_nevermind, null)
        .create()
    showOverlay(dialog)
  }

  /**
   * Launches a call directly through [app] when the user explicitly named it (e.g. "gọi An qua
   * Zalo"), returning true if an activity was started.
   */
  @JvmStatic
  fun launchCallApp(
    context: Context,
    app: VoiceCommandMessages.App,
    displayName: String,
    number: String,
  ): Boolean {
    if (app == VoiceCommandMessages.App.MESSENGER) {
      copyToClipboard(context, displayName)
    }
    val intents = VoiceCommandMessages.callIntentsFor(context, app, number)
    for (intent in intents) {
      val started = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }.isSuccess
      if (started) return true
    }
    return false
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
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(context.getString(R.string.voice_message_choose_platform_title, displayName))
        .setItems(labels) { _, which -> onSelected(apps[which]) }
        .setNegativeButton(R.string.voice_commands_nevermind, null)
        .create()
    showOverlay(dialog)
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
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(title)
        .setItems(items) { _, which -> onSelected(items[which]) }
        .setNegativeButton(R.string.voice_commands_nevermind, null)
        .create()
    showOverlay(dialog)
  }

  /**
   * Places the call to [number] when the call permission is held; without it, opens the
   * dialler with the number filled in, for the user to press the call button there.
   */
  @JvmStatic
  fun placeCall(context: Context, number: String, onDialFallback: () -> Unit) {
    val uri = Uri.parse("tel:" + Uri.encode(number))
    val granted =
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
        PackageManager.PERMISSION_GRANTED
    val intent =
      Intent(if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    if (!granted) {
      onDialFallback()
    }
  }

  private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
  }

  /**
   * Shows a dialog as an accessibility overlay. The dialog is opened from the
   * accessibility service, whose context has no window token: a plain show() throws
   * BadTokenException and kills the process, so the overlay type is set first.
   */
  private fun showOverlay(dialog: AlertDialog) {
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    dialog.show()
  }
}
