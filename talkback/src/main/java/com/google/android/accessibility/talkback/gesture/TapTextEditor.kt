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

package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.accessibility.utils.widget.AccessibleSpinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.commands.CommandBindings
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.widget.DialogUtils
import java.util.function.Consumer

/**
 * Compact, unified dialog and quick-add flow for "Tự nhấn trên màn hình":
 * Users can type steps, paste multi-line text from "Sao chép nối thêm", pick the focused item,
 * or record taps directly on screen — all into the same step list, run by the same engine.
 */
object TapTextEditor {

  /** Shows the dialog, and calls [onSave] with the composed action value when it is saved. */
  @JvmStatic
  fun show(context: Context, initial: String?, onSave: Consumer<String>): AlertDialog {
    val parsed = TapTextActions.parse(initial)
    val density = context.resources.displayMetrics.density
    val pad = (16 * density).toInt()
    val layout = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, pad, pad, pad)
    }

    val label = EditText(context).apply {
      setSingleLine(false)
      minLines = 2
      maxLines = 6
      setHint(R.string.tap_text_label_hint)
      inputType =
        InputType.TYPE_CLASS_TEXT or
          InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
          InputType.TYPE_TEXT_FLAG_MULTI_LINE
      setText(parsed?.labels?.joinToString("\n").orEmpty())
      setSelection(text?.length ?: 0)
    }
    layout.addView(label, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    val activeService = TalkBackService.getInstance()
    lateinit var dialog: AlertDialog
    val pressLabel = TextView(context).apply { setText(R.string.tap_text_press_type) }
    val press = AccessibleSpinner(context).apply {
      adapter = ArrayAdapter(
        context,
        android.R.layout.simple_spinner_item,
        arrayOf(
          context.getString(R.string.tap_text_tap),
          context.getString(R.string.tap_text_long_press),
        ),
      ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
      setSelection(if (parsed?.longPress == true) 1 else 0)
    }

    if (activeService != null) {
      val recordButton = Button(context).apply {
        setText(R.string.tap_text_record_steps)
        setOnClickListener {
          val existingLines =
            label.text.toString().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
          val wantLongPress = press.selectedItemPosition == 1
          val startedFromActivity = context !is AccessibilityService
          val sourceActivity = findActivity(context)
          dialog.dismiss()
          if (startedFromActivity) {
            // Leave Settings cleanly so the user can open the target app immediately;
            // recording won't auto-finish on Home until at least 1 step is captured.
            activeService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
          }
          TapTextSequenceRunner.startRecordingAnywhere(activeService, targetPkg = null) { steps ->
            val recorded = steps.mapNotNull { it.label.takeIf { s -> s.isNotBlank() } }
            if (recorded.isEmpty()) {
              say(activeService, activeService.getString(R.string.tap_text_record_empty))
            } else {
              val combined = existingLines + recorded
              val composedInitial = TapTextActions.valueOf(combined, wantLongPress)
              val safeSave = Consumer<String> { finalValue ->
                val canUseOriginal =
                  !startedFromActivity ||
                    (sourceActivity != null && !sourceActivity.isFinishing && !sourceActivity.isDestroyed)
                val delivered = if (canUseOriginal) {
                  runCatching {
                    onSave.accept(finalValue)
                    true
                  }.getOrDefault(false)
                } else {
                  false
                }
                if (!delivered) {
                  val pkg = SmartContextGestures.currentPackage(activeService)
                  chooseScopeAndSlot(activeService, pkg) { perApp, slot ->
                    saveTapText(activeService, pkg, perApp, slot, finalValue)
                  }
                }
              }
              show(activeService, composedInitial, safeSave)
            }
          }
        }
      }
      layout.addView(recordButton, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    val focused = activeService?.let { SmartContextGestures.focusedText(it) }.orEmpty()
    if (focused.isNotEmpty()) {
      val pick = Button(context).apply {
        setText(R.string.tap_text_pick_from_screen)
        setOnClickListener {
          val current = label.text.toString()
          if (current.isBlank()) {
            label.setText(focused)
          } else {
            label.setText(current.trimEnd() + "\n" + focused)
          }
          label.setSelection(label.text?.length ?: 0)
        }
      }
      layout.addView(pick, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    layout.addView(pressLabel)
    layout.addView(press, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    val scroll = ScrollView(context).apply { addView(layout) }
    dialog = MaterialComponentUtils.alertDialogBuilder(context)
      .setTitle(R.string.tap_text_title)
      .setView(scroll)
      .setPositiveButton(R.string.smart_context_save, null)
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
        val labels = label.text.toString().split('\n')
          .map { it.trim() }
          .filter { it.isNotEmpty() }
        if (labels.isEmpty()) {
          label.error = context.getString(R.string.tap_text_label_required)
          return@setOnClickListener
        }
        onSave.accept(TapTextActions.valueOf(labels, press.selectedItemPosition == 1))
        dialog.dismiss()
      }
    }
    val talkBack = context as? TalkBackService
    if (talkBack != null) {
      talkBack.cacheFocusForDialog(null)
      talkBack.registerDialog(dialog, /* hasEditText= */ true)
      dialog.setOnDismissListener {
        talkBack.unregisterDialog(dialog)
        talkBack.restoreFocusOnNextWindow()
      }
    }
    if (context is AccessibilityService) {
      dialog.window?.let(DialogUtils::setWindowTypeToDialog)
    }
    dialog.show()
    label.requestFocus()
    return dialog
  }

  /**
   * Quick-add from anywhere on the device:
   * - If a recording session is active, finishes recording immediately and opens the editor.
   * - When recording is chosen, starts recording immediately on the current screen (no upfront
   *   scope/gesture popups); after recording finishes, opens the editor and then saves to the
   *   chosen scope & gesture.
   */
  @JvmStatic
  fun quickAdd(service: TalkBackService) {
    if (TapTextSequenceRunner.isRecording()) {
      TapTextSequenceRunner.finishRecording()
      return
    }
    val text = SmartContextGestures.focusedText(service)
    val packageName = SmartContextGestures.currentPackage(service)
    if (text.isBlank()) {
      startImmediateQuickRecord(service, packageName)
      return
    }
    val choices = arrayOf(
      service.getString(R.string.tap_text_quick_record),
      service.getString(R.string.tap_text_quick_single),
    )
    display(
      service,
      MaterialComponentUtils.alertDialogBuilder(service)
        .setTitle(R.string.tap_text_add)
        .setItems(choices) { _, which ->
          if (which == 0) {
            startImmediateQuickRecord(service, packageName)
          } else {
            chooseScopeAndSlot(service, packageName) { perApp, slot ->
              show(service, initialForSlot(service, packageName, perApp, slot, text)) { composed ->
                saveTapText(service, packageName, perApp, slot, composed)
              }
            }
          }
        },
    )
  }

  private fun startImmediateQuickRecord(service: TalkBackService, originPackage: String) {
    TapTextSequenceRunner.startRecordingAnywhere(service, targetPkg = null) { steps ->
      val labels = steps.mapNotNull { it.label.takeIf { s -> s.isNotBlank() } }
      if (labels.isEmpty()) {
        say(service, service.getString(R.string.tap_text_record_empty))
      } else {
        show(service, TapTextActions.valueOf(labels, false)) { finalValue ->
          chooseScopeAndSlot(service, originPackage) { perApp, slot ->
            saveTapText(service, originPackage, perApp, slot, finalValue)
          }
        }
      }
    }
  }

  private fun chooseScopeAndSlot(
    service: TalkBackService,
    packageName: String,
    then: (perApp: Boolean, slot: CommandBindings.GestureSlot) -> Unit,
  ) {
    val scopes = ArrayList<Pair<String, Boolean>>()
    if (packageName.isNotEmpty()) {
      scopes.add(service.getString(R.string.tap_text_scope_current_app) to true)
    }
    scopes.add(service.getString(R.string.tap_text_scope_device) to false)
    display(
      service,
      MaterialComponentUtils.alertDialogBuilder(service)
        .setTitle(R.string.tap_text_add)
        .setItems(scopes.map { it.first }.toTypedArray()) { _, choice ->
          val perApp = scopes[choice].second
          chooseSlot(service) { slot -> then(perApp, slot) }
        },
    )
  }

  private fun chooseSlot(
    service: TalkBackService,
    then: (CommandBindings.GestureSlot) -> Unit,
  ) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val slots = gestureSlots(service)
    val names = slots.map { slot ->
      val current = slot.value(service, prefs)
      "${slot.name}: ${Commands.label(service, current) ?: current}"
    }.toTypedArray()
    display(
      service,
      MaterialComponentUtils.alertDialogBuilder(service)
        .setTitle(R.string.tap_text_choose_gesture)
        .setItems(names) { _, index -> then(slots[index]) },
    )
  }

  private fun initialForSlot(
    service: TalkBackService,
    packageName: String,
    perApp: Boolean,
    slot: CommandBindings.GestureSlot,
    focusedText: String,
  ): String {
    val existing = TapTextActions.parse(currentSlotValue(service, packageName, perApp, slot))
    return if (existing == null) {
      TapTextActions.valueOf(focusedText, false)
    } else {
      TapTextActions.valueOf(existing.labels + focusedText, existing.longPress)
    }
  }

  private fun currentSlotValue(
    service: TalkBackService,
    packageName: String,
    perApp: Boolean,
    slot: CommandBindings.GestureSlot,
  ): String? {
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val baseKey = GestureShortcutMapping.getPrefKeyWithGestureSet(slot.key, 0)
    if (perApp) {
      return AppGestures.read(prefs)[packageName]?.gestures?.get(baseKey)
    }
    val activeId = GestureProfiles.activeId(prefs)
    if (activeId.isEmpty()) {
      return slot.value(service, prefs)
    }
    return prefs.getString(GestureProfiles.rowKey(activeId, baseKey), null)
      ?: slot.value(service, prefs)
  }

  private fun gestureSlots(service: TalkBackService): List<CommandBindings.GestureSlot> {
    val manager = PreferenceManager(service)
    val screen = manager.inflateFromResource(service, R.xml.gesture_preferences, null)
    return CommandBindings.gestures(service, screen)
  }

  private fun saveTapText(
    service: TalkBackService,
    packageName: String,
    perApp: Boolean,
    slot: CommandBindings.GestureSlot,
    value: String,
  ) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val baseKey = GestureShortcutMapping.getPrefKeyWithGestureSet(slot.key, 0)
    if (perApp) {
      val all = AppGestures.read(prefs)
      val app = all[packageName]
      val name = app?.name ?: NotificationReader.appName(service, packageName)
      val gestures = app?.gestures.orEmpty() + (baseKey to value)
      AppGestures.write(
        prefs,
        all + (packageName to AppGestures.App(name, gestures, app?.keys.orEmpty())),
      )
      AppGestures.load(prefs)
    } else {
      val activeId = GestureProfiles.activeId(prefs)
      val key = if (activeId.isEmpty()) baseKey else GestureProfiles.rowKey(activeId, baseKey)
      GestureListPreference.save(service, key, value)
    }
  }

  private fun findActivity(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
      if (current is Activity) return current
      current = current.baseContext
    }
    return null
  }

  private fun display(context: Context, builder: AlertDialog.Builder): AlertDialog {
    val dialog = builder.create()
    val talkBack = context as? TalkBackService
    if (talkBack != null) {
      talkBack.cacheFocusForDialog(null)
      talkBack.registerDialog(dialog, /* hasEditText= */ false)
      dialog.setOnDismissListener {
        talkBack.unregisterDialog(dialog)
        talkBack.restoreFocusOnNextWindow()
      }
    }
    if (context is AccessibilityService) {
      dialog.window?.let(DialogUtils::setWindowTypeToDialog)
    }
    dialog.show()
    return dialog
  }

  private fun say(service: TalkBackService, message: String) {
    service.speechController?.speak(
      message,
      Performance.EVENT_ID_UNTRACKED,
      SpeechController.SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_QUEUE).setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
    )
  }
}
