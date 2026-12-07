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

import android.app.SearchManager
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.LauncherMacroCommands
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.commands.PluginCommands
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickControls
import com.google.android.accessibility.talkback.taskassistant.MeridianAssistContext

/**
 * Direct everyday voice commands for device hardware controls (explicit on/off for flashlight,
 * Wi-Fi, Bluetooth, mobile data, hotspot, DND, auto-rotate, battery saver, airplane mode, dark
 * theme, location), screen brightness percentage/step, explicit Google/YouTube web searches, and
 * direct launching of installed widgets, plugins, and launcher macros without requiring them to be
 * pinned on the home screen.
 *
 * Keyword lists for brightness, Google search, YouTube search, and direct widget launch are read
 * through [VoiceCommandSpeechOverrides] so users can inspect and customize them in Assistant
 * Settings.
 */
object VoiceCommandDeviceActions {

  private data class SwitchSpec(val control: QuickControl, val names: List<String>)

  @Volatile private var cachedControls: QuickControls? = null

  private fun quickControls(context: Context): QuickControls {
    cachedControls?.let { return it }
    return synchronized(this) {
      cachedControls ?: QuickControls(context.applicationContext).also { qc ->
        qc.start {}
        cachedControls = qc
      }
    }
  }

  private val switchSpecs = listOf(
    SwitchSpec(QuickControl.FLASHLIGHT, listOf("den pin", "den flash", "flashlight", "torch")),
    SwitchSpec(QuickControl.WIFI, listOf("wifi", "wi fi", "mang wifi")),
    SwitchSpec(QuickControl.BLUETOOTH, listOf("bluetooth", "bu lu tut")),
    SwitchSpec(QuickControl.MOBILE_DATA, listOf("du lieu di dong", "mang di dong", "4g", "5g", "mobile data")),
    SwitchSpec(QuickControl.HOTSPOT, listOf("diem phat song", "phat wifi", "phat song wifi", "hotspot")),
    SwitchSpec(QuickControl.DO_NOT_DISTURB, listOf("khong lam phien", "che do khong lam phien", "do not disturb")),
    SwitchSpec(QuickControl.AUTO_ROTATE, listOf("xoay man hinh", "xoay tu dong", "auto rotate")),
    SwitchSpec(QuickControl.BATTERY_SAVER, listOf("tiet kiem pin", "che do tiet kiem pin", "battery saver")),
    SwitchSpec(QuickControl.AIRPLANE_MODE, listOf("che do may bay", "may bay", "airplane mode")),
    SwitchSpec(QuickControl.DARK_THEME, listOf("giao dien toi", "che do toi", "dark mode", "dark theme")),
    SwitchSpec(QuickControl.LOCATION, listOf("dinh vi", "vi tri", "gps", "location")),
    SwitchSpec(QuickControl.NFC, listOf("nfc")),
  )

  private val onPrefixes = listOf("bat ", "mo ", "turn on ", "enable ")
  private val offPrefixes = listOf("tat ", "dong ", "turn off ", "disable ")

  private val increaseBrightness = listOf("tang do sang", "sang man hinh len", "man hinh sang hon", "brightness up")
  private val decreaseBrightness = listOf("giam do sang", "toi man hinh lai", "man hinh toi hon", "brightness down")

  private fun plain(text: String): String =
    VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))

  private fun phrases(context: Context, resId: Int): List<String> =
    (VoiceCommandSpeechOverrides.forResource(context, resId)
      ?: VoiceCommandBilingual.list(context, resId))
      .map { plain(it) }
      .filter { it.isNotEmpty() }
      .sortedByDescending { it.length }

  /**
   * Attempts to handle [command] as a direct device control, brightness setting, Google/YouTube
   * search, or direct widget/plugin/macro launch. Calls [speak] with concise localized feedback
   * and returns true if handled.
   */
  @JvmStatic
  fun tryHandleWithCompletion(
    context: Context,
    command: String,
    speak: (String) -> Unit,
    completion: VoiceCommandCompletion,
  ): Boolean = tryHandle(context, command, speak, completion)

  @JvmStatic
  @JvmOverloads
  fun tryHandle(context: Context, command: String, speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null): Boolean {
    val norm = plain(command)
    if (norm.isEmpty()) return false

    VoiceUtilityIntent.parse(command)?.let { target ->
      val intent = when (target) {
        VoiceUtilityIntent.Target.LOGS -> Intent(context,
          com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
          .putExtra(":android:show_fragment", "com.google.android.accessibility.talkback.preference.base.LogAndReportsFragment")
        VoiceUtilityIntent.Target.SUPPORT_LOG -> Intent(context, com.google.android.accessibility.talkback.licensing.SupportActivity::class.java)
          .putExtra("compose", true).putExtra("latestLog", true)
        VoiceUtilityIntent.Target.ACCESSIBILITY -> Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
        VoiceUtilityIntent.Target.CALL_RECORDER -> {
          if (!PluginManager.isInstalled(context, "meridian_recorder")) {
            speak("Hãy cài đặt plugin Ghi âm Meridian để mở phần ghi âm cuộc gọi")
            completion?.finish(false)
            return true
          }
          PluginAppActivity.createIntent(context, "meridian_recorder")
        }
      }
      val started = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
      if (!started) speak("Chưa mở được chức năng này")
      completion?.finish(started)
      return true
    }
    if (tryAssistContext(context, norm, speak, completion)) return true
    if (tryWebSearch(context, command, norm, speak, completion)) return true
    try {
      if (tryWidgetLaunch(context, command, norm, speak, completion)) return true
    } catch (_: AmbiguousMatch) {
      speak("Có nhiều chức năng gần tên này. Hãy nói tên đầy đủ")
      completion?.finish(false)
      return true
    }
    if (tryBrightness(context, command, norm, speak, completion)) return true
    if (tryDeviceSwitch(context, norm, speak, completion)) return true
    return false
  }

  /**
   * Launches an installed widget, Meridian plugin/plugin command, launcher macro, or utility app
   * directly by voice command without requiring the user to pin the widget on the home screen.
   */
  private val copyLinkPhrases = setOf(
    "sao chep link nay", "chep link nay", "sao chep duong dan nay", "chep duong dan nay",
    "copy link", "copy page link", "copy url",
  )
  private val readLinkPhrases = setOf(
    "doc link trang nay", "doc duong dan trang nay", "link trang nay la gi", "read page link",
  )

  private fun freshPageUri(): Uri? {
    val root = com.google.android.accessibility.talkback.TalkBackService.getInstance()?.rootInActiveWindow
    return try { MeridianAssistContext.freshWebUri(root?.packageName?.toString().orEmpty()) }
      finally { root?.recycle() }
  }

  private fun tryAssistContext(context: Context, norm: String, speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null): Boolean {
    if (norm in copyLinkPhrases) {
      val uri = freshPageUri()
      if (uri == null) {
        speak(context.getString(R.string.assistant_no_page_link))
        completion?.finish(false)
        return true
      }
      val copied = runCatching {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        clipboard.setPrimaryClip(ClipData.newPlainText("URL", uri.toString()))
        val clip = clipboard.primaryClip
        clip != null && clip.itemCount > 0 && clip.getItemAt(0).text?.toString() == uri.toString()
      }.getOrDefault(false)
      speak(if (copied) context.getString(R.string.assistant_copied_page_link) else "Chưa sao chép được đường dẫn")
      completion?.finish(copied)
      return true
    }
    if (norm in readLinkPhrases) {
      val uri = freshPageUri()
      speak(uri?.toString() ?: context.getString(R.string.assistant_no_page_link))
      completion?.finish(uri != null)
      return true
    }
    return false
  }

  private fun tryWidgetLaunch(
    context: Context,
    rawCommand: String,
    norm: String,
    speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null,
  ): Boolean {
    val matchedPrefix = phrases(context, R.string.voice_open_widget_prefixes)
      .firstOrNull { norm.startsWith("$it ") } ?: return false
    val rawQuery = extractTailPreservingCase(rawCommand, matchedPrefix)
    val query = plain(rawQuery)
    if (query.isEmpty()) return false

    // 1. Installed Meridian plugins & plugin commands (e.g. Recorder, QR, OCR, Guided Photo).
    val plugins = runCatching { PluginManager.listInstalledPlugins(context) }.getOrDefault(emptyList())
    val matches = plugins.sumOf { manifest ->
      (if (matchesName(query, manifest.name ?: manifest.id) || matchesName(query, manifest.id)) 1 else 0) +
        manifest.commands.count { matchesName(query, it.title) }
    }
    if (matches > 1) throw AmbiguousMatch()
    for (manifest in plugins) {
      val name = manifest.name ?: manifest.id
      if (matchesName(query, name) || matchesName(query, manifest.id)) {
        val hasAppUi =
          manifest.type == PluginManager.TYPE_APP || manifest.type == PluginManager.TYPE_WEBAPP
        if (hasAppUi) {
          val started = runCatching {
            context.startActivity(PluginAppActivity.createIntent(context, manifest.id))
          }.isSuccess
          if (started) {
            speak(context.getString(R.string.voice_widget_opened, name))
          } else speak("Chưa mở được chức năng này")
          completion?.finish(started)
          return true
        }
        completion?.finish(false)
        speak("Chức năng này chưa có giao diện để mở")
        return true
      }
      for (cmd in manifest.commands) {
        if (matchesName(query, cmd.title)) {
          if (completion != null) return false
          val handled = PluginCommands.perform(
            context,
            PluginCommands.commandValue(manifest.id, cmd.id),
            null,
            { msg -> speak(msg) },
          )
          if (!handled) speak("Chưa thực hiện được chức năng này")
          return true
        }
      }
    }

    // 2. Saved Meridian Launcher macros.
    val macros = runCatching { LauncherMacroCommands.list(context) }.getOrDefault(emptyList())
    val matchedMacro = bestMatch(query, macros) { it.name }
    if (matchedMacro != null) {
      if (completion != null && matchedMacro.kind != "voice") return false
      val handled = LauncherMacroCommands.perform(context, matchedMacro.commandValue)
      if (handled) speak(context.getString(R.string.voice_widget_opened, matchedMacro.name))
      else speak("Chưa thực hiện được chức năng này")
      completion?.finish(handled && matchedMacro.kind == "voice")
      return true
    }

    // 3. Any Android AppWidget provider installed on the phone (does NOT need to be on Home screen).
    val pm = context.packageManager
    val providers = runCatching {
      AppWidgetManager.getInstance(context).installedProviders
    }.getOrDefault(emptyList())

    data class WidgetCandidate(
      val label: String,
      val appLabel: String,
      val packageName: String,
      val configure: android.content.ComponentName?,
    )

    val widgetCandidates = providers.mapNotNull { info ->
      val pkg = info.provider?.packageName ?: return@mapNotNull null
      val widgetLabel = runCatching { info.loadLabel(pm) }.getOrNull().orEmpty().trim()
      val appLabel = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
      }.getOrNull().orEmpty().trim()
      val display = widgetLabel.ifEmpty { appLabel }
      if (display.isEmpty()) null else WidgetCandidate(display, appLabel, pkg, info.configure)
    }

    val matchedWidget = bestMatch(query, widgetCandidates) { candidate ->
      if (candidate.appLabel.isNotEmpty() && candidate.appLabel != candidate.label) {
        "${candidate.label} ${candidate.appLabel}"
      } else {
        candidate.label
      }
    }
    if (matchedWidget != null) {
      val launch = pm.getLaunchIntentForPackage(matchedWidget.packageName)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      val started = (launch != null && runCatching { context.startActivity(launch) }.isSuccess) ||
        (matchedWidget.configure != null && runCatching {
          val cfgIntent = Intent().setComponent(matchedWidget.configure)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          context.startActivity(cfgIntent)
        }.isSuccess)
      if (started) {
        speak(context.getString(R.string.voice_widget_opened, matchedWidget.label))
      } else speak("Chưa mở được chức năng này")
      completion?.finish(started)
      return true
    }

    // 4. Fallback: installed launcher app matching the utility name directly.
    val launcherApps = runCatching {
      pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        0,
      )
    }.getOrDefault(emptyList())
    val matchedApp = bestMatch(query, launcherApps) { info ->
      runCatching { info.loadLabel(pm).toString() }.getOrDefault("")
    }
    if (matchedApp != null) {
      val pkg = matchedApp.activityInfo?.packageName
      val launch = pkg?.let { pm.getLaunchIntentForPackage(it)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
      val started = launch != null && runCatching { context.startActivity(launch) }.isSuccess
      if (started) {
        val label = runCatching { matchedApp.loadLabel(pm).toString() }.getOrDefault(rawQuery)
        speak(context.getString(R.string.voice_widget_opened, label))
      } else speak("Chưa mở được chức năng này")
      completion?.finish(started)
      return true
    }

    return false
  }

  private fun matchesName(query: String, candidate: String): Boolean {
    val norm = plain(candidate)
    if (norm.isEmpty()) return false
    return norm == query
  }

  private class AmbiguousMatch : IllegalArgumentException()

  private fun <T> bestMatch(query: String, items: List<T>, labelOf: (T) -> String): T? {
    var best: T? = null
    var bestScore = 0
    for (item in items) {
      val norm = plain(labelOf(item))
      if (norm.isEmpty()) continue
      val score = when {
        norm == query -> 100
        norm.startsWith("$query ") || norm.endsWith(" $query") -> 80
        norm.contains(query) -> 60
        query.contains(norm) && norm.length >= 3 -> 40
        else -> 0
      }
      if (score > bestScore) {
        bestScore = score
        best = item
      }
    }
    if (bestScore > 0) {
      val chosen = plain(labelOf(best!!))
      if (items.count { plain(labelOf(it)) == chosen } > 1) throw AmbiguousMatch()
      val competing = items.filter { it !== best }.any {
        val name = plain(labelOf(it))
        when (bestScore) {
          100 -> name == query
          80 -> name.startsWith("$query ") || name.endsWith(" $query")
          60 -> name.contains(query)
          else -> query.contains(name) && name.length >= 3
        }
      }
      if (competing) throw AmbiguousMatch()
    }
    return best
  }

  private fun tryDeviceSwitch(context: Context, norm: String, speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null): Boolean {
    val targetOn: Boolean
    val rest: String
    val onPrefix = onPrefixes.firstOrNull { norm.startsWith(it) }
    val offPrefix = offPrefixes.firstOrNull { norm.startsWith(it) }
    when {
      onPrefix != null -> {
        targetOn = true
        rest = norm.removePrefix(onPrefix).trim()
      }
      offPrefix != null -> {
        targetOn = false
        rest = norm.removePrefix(offPrefix).trim()
      }
      else -> return false
    }
    if (rest.isEmpty()) return false
    val spec = switchSpecs.firstOrNull { it.names.any { name -> rest == name } } ?: return false

    val controls = quickControls(context)
    val label = context.getString(spec.control.title)
    val current = controls.isOn(spec.control)
    if (current != null && current == targetOn) {
      speak(
        context.getString(
          if (targetOn) R.string.voice_device_already_on else R.string.voice_device_already_off,
          label,
        )
      )
      completion?.finish(true)
      return true
    }
    val change = controls.setSwitch(spec.control, targetOn) {
      if (completion == null || completion.isPending) speak("Chưa đổi được $label. Hãy kiểm tra trong cài đặt")
      completion?.finish(false)
    }
    when (change) {
      QuickControls.Change.STARTED -> speak("Đang thay đổi $label")
      QuickControls.Change.DONE ->
        speak(
          context.getString(
            if (targetOn) R.string.voice_device_turned_on else R.string.voice_device_turned_off,
            label,
          )
        )
      QuickControls.Change.OPENED ->
        speak(context.getString(R.string.voice_device_opened_settings, label))
      QuickControls.Change.FAILED -> {
        val opened = controls.openSettings(spec.control)
        if (opened == QuickControls.Change.OPENED) {
          speak(context.getString(R.string.voice_device_opened_settings, label))
        } else {
          speak(context.getString(R.string.voice_device_unavailable, label))
        }
      }
    }
    if (change == QuickControls.Change.DONE || change == QuickControls.Change.STARTED) {
      completion?.await { controls.isOn(spec.control) == targetOn }
    } else completion?.finish(false)
    return true
  }

  private fun tryBrightness(context: Context, raw: String, norm: String, speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null): Boolean {
    val controls = quickControls(context)
    val state = controls.slider(QuickControl.BRIGHTNESS)
    VoiceBrightnessIntent.parse(raw)?.let { adjustment ->
      if (adjustment.problem != null) { speak(adjustment.problem); completion?.finish(false); return true }
      val target = adjustment.absolute ?: state?.let { (it.value + (adjustment.delta ?: 0)).coerceIn(it.min, it.max) }
        ?: return openBrightnessFallback(context, controls, speak, completion)
      return applyBrightness(context, controls, target, speak, completion)
    }

    if (increaseBrightness.any { norm == it || norm.startsWith("$it ") }) {
      val s = state ?: return openBrightnessFallback(context, controls, speak, completion)
      val target = (s.value + s.step.coerceAtLeast(10)).coerceAtMost(s.max)
      return applyBrightness(context, controls, target, speak, completion)
    }
    if (decreaseBrightness.any { norm == it || norm.startsWith("$it ") }) {
      val s = state ?: return openBrightnessFallback(context, controls, speak, completion)
      val target = (s.value - s.step.coerceAtLeast(10)).coerceAtLeast(s.min)
      return applyBrightness(context, controls, target, speak, completion)
    }

    val converted = VietnameseNumbers.convert(norm)
    for (kw in phrases(context, R.string.voice_param_brightness)) {
      if (!converted.startsWith("$kw ")) continue
      val tail = converted.removePrefix("$kw ").replace("phan tram", "").replace("%", "").trim()
      val value = tail.toIntOrNull() ?: continue
      if (value in 0..100) {
        return applyBrightness(context, controls, value, speak, completion)
      }
    }
    return false
  }

  private fun applyBrightness(
    context: Context,
    controls: QuickControls,
    percent: Int,
    speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null,
  ): Boolean {
    val change = controls.setSlider(QuickControl.BRIGHTNESS, percent) {
      if (completion == null || completion.isPending) speak("Chưa đổi được độ sáng. Hãy kiểm tra quyền cài đặt")
      completion?.finish(false)
    }
    when (change) {
      QuickControls.Change.STARTED -> speak("Đang thay đổi độ sáng")
      QuickControls.Change.DONE ->
        speak(context.getString(R.string.voice_device_brightness_set, percent))
      QuickControls.Change.OPENED ->
        speak(
          context.getString(
            R.string.voice_device_opened_settings,
            context.getString(QuickControl.BRIGHTNESS.title),
          )
        )
      QuickControls.Change.FAILED -> return openBrightnessFallback(context, controls, speak, completion)
    }
    if (change == QuickControls.Change.DONE || change == QuickControls.Change.STARTED) {
      completion?.await { controls.isSliderAt(QuickControl.BRIGHTNESS, percent) }
    } else completion?.finish(false)
    return true
  }

  private fun openBrightnessFallback(
    context: Context,
    controls: QuickControls,
    speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null,
  ): Boolean {
    val opened = controls.openSettings(QuickControl.BRIGHTNESS)
    val label = context.getString(QuickControl.BRIGHTNESS.title)
    if (opened == QuickControls.Change.OPENED) {
      speak(context.getString(R.string.voice_device_opened_settings, label))
    } else {
      speak(context.getString(R.string.voice_device_unavailable, label))
    }
    completion?.finish(false)
    return true
  }

  private fun tryWebSearch(
    context: Context,
    rawCommand: String,
    norm: String,
    speak: (String) -> Unit,
    completion: VoiceCommandCompletion? = null,
  ): Boolean {
    for (prefix in phrases(context, R.string.voice_search_youtube_prefixes)) {
      if (norm.startsWith("$prefix ")) {
        val query = extractTailPreservingCase(rawCommand, prefix)
        if (query.isEmpty()) return false
        val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = launchSearch(context, listOf(intent), completion)
        if (started) {
          speak(context.getString(R.string.voice_search_youtube_opened, query))
          return true
        }
        speak("Chưa mở được kết quả tìm kiếm")
        return true
      }
    }
    for (prefix in phrases(context, R.string.voice_search_google_prefixes)) {
      if (norm.startsWith("$prefix ")) {
        val query = extractTailPreservingCase(rawCommand, prefix)
        if (query.isEmpty()) return false
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH)
          .putExtra(SearchManager.QUERY, query)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val webIntent = Intent(
          Intent.ACTION_VIEW,
          Uri.parse("https://www.google.com/search?q=" + Uri.encode(query)),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = launchSearch(context, listOf(searchIntent, webIntent), completion)
        if (started) {
          speak(context.getString(R.string.voice_search_google_opened, query))
          return true
        }
        speak("Chưa mở được kết quả tìm kiếm")
        return true
      }
    }
    return false
  }

  private fun launchSearch(context: Context, intents: List<Intent>, completion: VoiceCommandCompletion?): Boolean {
    for (intent in intents) {
      val target = intent.resolveActivity(context.packageManager)?.packageName
      if (runCatching { context.startActivity(intent) }.isFailure) continue
      if (completion != null) {
        if (completion.requireSearchResults || target.isNullOrBlank() || target == "android") completion.finish(false)
        else completion.await {
          val root = com.google.android.accessibility.talkback.TalkBackService.getInstance()?.rootInActiveWindow
          try { root?.packageName?.toString() == target } finally { root?.recycle() }
        }
      }
      return true
    }
    completion?.finish(false)
    return false
  }

  /** Strips the first N words corresponding to [normPrefix] from [rawCommand] while preserving accents. */
  private fun extractTailPreservingCase(rawCommand: String, normPrefix: String): String {
    val prefixWords = normPrefix.split(' ').filter { it.isNotEmpty() }.size
    val rawWords = rawCommand.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (rawWords.size <= prefixWords) return ""
    return rawWords.drop(prefixWords).joinToString(" ").trim()
  }
}

