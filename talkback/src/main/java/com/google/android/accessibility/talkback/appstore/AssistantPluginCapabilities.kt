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

package com.google.android.accessibility.talkback.appstore

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.dictation.SandflyDictation
import com.google.android.accessibility.talkback.monitor.FullScreenMonitor
import com.google.android.accessibility.talkback.monitor.MonitorConfig
import com.google.android.accessibility.talkback.monitor.MonitorHistory
import com.google.android.accessibility.talkback.monitor.MonitorMode
import com.google.android.accessibility.talkback.monitor.MonitorRegion
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickControls
import com.google.android.accessibility.talkback.taskassistant.TaskAiCatalog
import com.google.android.accessibility.talkback.taskassistant.TaskAssistant
import com.google.android.accessibility.talkback.taskassistant.TaskPlanner
import com.google.android.accessibility.talkback.taskassistant.TaskProtocol
import com.google.android.accessibility.utils.widget.DialogUtils
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * Full-power host capability backend exposed via [PluginHostBridge] to dynamically loaded plugins
 * (especially {@code meridian_assistant.mpk}) so future assistant upgrades never require a main
 * Meridian APK release.
 */
internal object AssistantPluginCapabilities {
  @Volatile private var cachedControls: QuickControls? = null
  @Volatile private var cachedPlanner: TaskPlanner? = null
  private val mainHandler = Handler(Looper.getMainLooper())

  private fun controls(context: Context): QuickControls {
    cachedControls?.let { return it }
    return synchronized(this) {
      cachedControls ?: QuickControls(context.applicationContext).also { qc ->
        qc.start {}
        cachedControls = qc
      }
    }
  }

  private fun planner(context: Context): TaskPlanner {
    cachedPlanner?.let { return it }
    return synchronized(this) {
      cachedPlanner ?: TaskPlanner(context.applicationContext).also { cachedPlanner = it }
    }
  }

  @JvmStatic
  fun getRootInActiveWindow(): AccessibilityNodeInfo? =
    TalkBackService.getInstance()?.rootInActiveWindow

  @JvmStatic
  fun getAccessibilityWindows(): List<AccessibilityWindowInfo> =
    TalkBackService.getInstance()?.windows ?: emptyList()

  @JvmStatic
  fun getActivePackageName(): String? =
    TalkBackService.getInstance()?.rootInActiveWindow?.packageName?.toString()

  @JvmStatic
  fun getFocusedNodeText(): String {
    val root = TalkBackService.getInstance()?.rootInActiveWindow ?: return ""
    val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
      ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
      ?: return ""
    return listOfNotNull(focused.text?.toString(), focused.contentDescription?.toString())
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .joinToString(", ")
  }

  @JvmStatic
  fun captureScreenText(): String {
    val root = TalkBackService.getInstance()?.rootInActiveWindow ?: return ""
    val lines = LinkedHashSet<String>()
    fun walk(node: AccessibilityNodeInfo?, depth: Int) {
      if (node == null || depth > 24 || lines.size >= 160) return
      if (node.isVisibleToUser) {
        val text = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .distinct()
          .joinToString(" - ")
        if (text.isNotEmpty()) lines.add(text)
      }
      for (i in 0 until node.childCount) {
        walk(node.getChild(i), depth + 1)
      }
    }
    walk(root, 0)
    return lines.joinToString("\n")
  }

  @JvmStatic
  fun clickNodeByLabel(label: String, longClick: Boolean): Boolean {
    val root = TalkBackService.getInstance()?.rootInActiveWindow ?: return false
    val wanted = label.trim()
    if (wanted.isEmpty()) return false
    val bestNodes = LinkedHashSet<AccessibilityNodeInfo>()
    var bestScore = 0
    val action = if (longClick) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK

    fun clickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
      var cur = node
      var hops = 0
      while (cur != null && hops < 6) {
        if ((longClick && cur.isLongClickable) || (!longClick && cur.isClickable)) return cur
        cur = cur.parent
        hops++
      }
      return node
    }

    fun walk(node: AccessibilityNodeInfo?, depth: Int) {
      if (node == null || depth > 24) return
      if (node.isVisibleToUser) {
        val score = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
          .maxOfOrNull { TaskProtocol.labelScore(wanted, it) } ?: 0
        if (score > bestScore) {
          bestScore = score
          bestNodes.clear()
          clickableAncestor(node)?.let(bestNodes::add)
        } else if (score > 0 && score == bestScore) {
          clickableAncestor(node)?.let(bestNodes::add)
        }
      }
      for (i in 0 until node.childCount) {
        walk(node.getChild(i), depth + 1)
      }
    }
    walk(root, 0)
    return bestNodes.singleOrNull()?.performAction(action) == true
  }

  @JvmStatic
  fun getDeviceSwitchState(context: Context, controlName: String): Boolean? {
    val control = runCatching { QuickControl.valueOf(controlName.uppercase()) }.getOrNull() ?: return null
    return controls(context).isOn(control)
  }

  @JvmStatic
  fun setDeviceSwitch(context: Context, controlName: String, on: Boolean): String {
    val control = runCatching { QuickControl.valueOf(controlName.uppercase()) }.getOrNull() ?: return "FAILED"
    return controls(context).setSwitch(control, on) {}.name
  }

  @JvmStatic
  fun getDeviceSliderValue(context: Context, controlName: String): Int {
    val control = runCatching { QuickControl.valueOf(controlName.uppercase()) }.getOrNull() ?: return -1
    return controls(context).slider(control)?.value ?: -1
  }

  @JvmStatic
  fun setDeviceSliderValue(context: Context, controlName: String, value: Int): String {
    val control = runCatching { QuickControl.valueOf(controlName.uppercase()) }.getOrNull() ?: return "FAILED"
    return controls(context).setSlider(control, value) {}.name
  }

  @JvmStatic
  fun openDeviceControlSettings(context: Context, controlName: String): Boolean {
    val control = runCatching { QuickControl.valueOf(controlName.uppercase()) }.getOrNull() ?: return false
    return controls(context).openSettings(control) == QuickControls.Change.OPENED
  }

  @JvmStatic
  fun listenIfReady(onResult: Consumer<String?>): Runnable? =
    if (!MeridianReaderGate.isEnabled(TalkBackService.getInstance())) null
    else SandflyDictation.instance?.listenIfReady { text -> mainHandler.post { onResult.accept(text.takeIf { MeridianReaderGate.isEnabled(TalkBackService.getInstance()) }) } }

  @JvmStatic
  fun listenForSpeech(onResult: Consumer<String?>): Boolean =
    MeridianReaderGate.isEnabled(TalkBackService.getInstance()) &&
      SandflyDictation.listen { text -> mainHandler.post { onResult.accept(text.takeIf { MeridianReaderGate.isEnabled(TalkBackService.getInstance()) }) } }

  @JvmStatic
  fun cancelSpeechListening() {
    SandflyDictation.cancel()
  }

  @JvmStatic
  fun runOfflineTask(goal: String): Boolean {
    val service = TalkBackService.getInstance() ?: return false
    return TaskAssistant.runOfflineFromVoice(service, goal)
  }

  @JvmStatic
  fun runAiTask(goal: String): Boolean {
    val service = TalkBackService.getInstance() ?: return false
    return TaskAssistant.runAiFromVoice(service, goal)
  }

  @JvmStatic
  fun askAiText(context: Context, prompt: String, onResult: BiConsumer<String?, String?>) {
    if (!MeridianReaderGate.isEnabled(context)) {
      mainHandler.post { onResult.accept(null, "AI không khả dụng khi trình đọc màn hình Meridian đang tắt.") }
      return
    }
    val choice = TaskAiCatalog.selected(context)
    val problem = TaskAiCatalog.problem(context)
    if (choice == null || problem != null) {
      mainHandler.post { onResult.accept(null, problem ?: "Chưa cấu hình AI") }
      return
    }
    planner(context).request(prompt, choice) { res ->
      mainHandler.post {
        if (!MeridianReaderGate.isEnabled(context)) onResult.accept(null, "AI đã dừng.")
        else res.onSuccess { answer -> onResult.accept(answer, null) }
          .onFailure { err -> onResult.accept(null, err.message ?: err.javaClass.simpleName) }
      }
    }
  }

  @JvmStatic
  fun getClipboardText(context: Context): String {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return ""
    val clip = cm.primaryClip ?: return ""
    return if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString().orEmpty() else ""
  }

  @JvmStatic
  fun setClipboardText(context: Context, text: String): Boolean {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
    cm.setPrimaryClip(ClipData.newPlainText("Meridian", text))
    return true
  }

  @JvmStatic
  fun getInstalledApps(context: Context): List<String> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
      .mapNotNull { info ->
        val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
        val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault(pkg)
        "$label|$pkg"
      }
      .distinct()
  }

  @JvmStatic
  fun launchApp(context: Context, packageName: String): Boolean {
    val intent = context.packageManager.getLaunchIntentForPackage(packageName)
      ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
    return runCatching { context.startActivity(intent) }.isSuccess
  }

  @JvmStatic
  fun searchContacts(context: Context, query: String): List<String> {
    if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
      return emptyList()
    }
    val wanted = query.trim()
    val results = mutableListOf<String>()
    val projection = arrayOf(
      ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
      ContactsContract.CommonDataKinds.Phone.NUMBER,
    )
    runCatching {
      context.contentResolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        projection,
        null,
        null,
        null,
      )?.use { cursor ->
        val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        while (cursor.moveToNext()) {
          val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().trim() else ""
          val num = if (numCol >= 0) cursor.getString(numCol).orEmpty().trim() else ""
          if (name.isEmpty() || num.isEmpty()) continue
          if (wanted.isEmpty() || TaskProtocol.labelScore(wanted, name) > 0) {
            results.add("$name|$num")
            if (results.size >= 30) break
          }
        }
      }
    }
    return results.distinct()
  }

  @JvmStatic
  fun placeCall(context: Context, number: String): Boolean {
    val uri = Uri.parse("tel:" + Uri.encode(number.trim()))
    val canCall = context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val intent = Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
  }

  @JvmStatic
  fun showOverlayChooser(
    context: Context,
    title: String,
    items: List<String>,
    onSelected: Consumer<Int>,
  ) {
    mainHandler.post {
      runCatching {
        val service = TalkBackService.getInstance()
        val hostCtx: Context = service ?: context
        val uiCtx: Context =
          if (hostCtx is android.app.Activity) hostCtx
          else android.view.ContextThemeWrapper(hostCtx, R.style.TalkbackBaseTheme)
        val dialog = AlertDialog.Builder(uiCtx)
          .setTitle(title)
          .setItems(items.toTypedArray()) { _, which -> onSelected.accept(which) }
          .setNegativeButton(R.string.voice_commands_nevermind, null)
          .create()
        if (hostCtx !is android.app.Activity) {
          dialog.window?.let(DialogUtils::setWindowTypeToDialog)
        }
        dialog.show()
      }
    }
  }

  @JvmStatic
  fun setMonitorMode(context: Context, modeName: String): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val mode = MonitorMode.of(modeName.trim().uppercase())
    MonitorConfig.setDefaultMode(prefs, mode)
    return MonitorConfig.modeLabel(context, mode)
  }

  @JvmStatic
  fun setMonitorRegion(context: Context, regionName: String): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val region = MonitorRegion.of(regionName.trim().uppercase())
    MonitorConfig.setDefaultRegion(prefs, region)
    return MonitorConfig.regionLabel(context, region)
  }

  @JvmStatic
  fun setMonitorOption(context: Context, option: String, enabled: Boolean): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    when (option.trim().lowercase()) {
      "manual" -> FullScreenMonitor.setManualEnabled(context, enabled)
      "read_joiner" -> prefs.edit().putBoolean(FullScreenMonitor.KEY_READ_JOINER, enabled).apply()
      "read_viewers" -> prefs.edit().putBoolean(FullScreenMonitor.KEY_READ_VIEWERS, enabled).apply()
      "filter_noise" -> prefs.edit().putBoolean(FullScreenMonitor.KEY_FILTER_NOISE, enabled).apply()
      "ignore_short" -> prefs.edit().putBoolean(FullScreenMonitor.KEY_IGNORE_SHORT, enabled).apply()
      "clean_author" -> prefs.edit().putBoolean(FullScreenMonitor.KEY_CLEAN_AUTHOR, enabled).apply()
      "interrupt_subtitle" ->
        prefs.edit().putBoolean(MonitorConfig.KEY_INTERRUPT_SUBTITLE, enabled).apply()
      "auto_translate" ->
        prefs.edit().putBoolean(MonitorConfig.KEY_AUTO_TRANSLATE, enabled).apply()
      "defer_notifications" ->
        prefs.edit().putBoolean(MonitorConfig.KEY_DEFER_NOTIFICATIONS, enabled).apply()
      else -> return false
    }
    return true
  }

  @JvmStatic
  fun addMonitorVipKeyword(context: Context, keyword: String): Boolean =
    MonitorConfig.addVipKeyword(context, keyword)

  @JvmStatic
  fun removeMonitorVipKeyword(context: Context, keyword: String): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val before = MonitorConfig.vipKeywords(prefs).size
    MonitorConfig.removeVipKeyword(prefs, keyword)
    return MonitorConfig.vipKeywords(prefs).size < before
  }

  @JvmStatic
  fun getMonitorHistory(count: Int): List<String> =
    MonitorHistory.recentTexts(count)
}
