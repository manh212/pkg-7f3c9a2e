package com.google.android.accessibility.talkback.commands

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginCommandHost
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.taskassistant.AssistantRadioPlayback
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.Consumer

object PluginCommands {
  private const val TAG = "PluginCommands"
  private const val COMMAND_TIMEOUT_SECONDS = 5L
  const val PREFIX_OPEN = "PLUGIN_OPEN:"
  const val PREFIX_CMD = "PLUGIN_CMD:"

  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
  internal fun needsInput(pluginId: String): Boolean = pluginId != "meridian_lyrics"

  private val lyricsExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "meridian-lyric-command").apply { isDaemon = true }
  }
  private val commandExecutor =
    Executors.newCachedThreadPool { runnable ->
      Thread(runnable, "meridian-plugin-cmd").apply { isDaemon = true }
    }

  @JvmStatic
  fun isCommand(value: String?): Boolean =
    value != null && (value.startsWith(PREFIX_OPEN) || value.startsWith(PREFIX_CMD))

  @JvmStatic
  fun isOpenCommand(value: String?): Boolean = value?.startsWith(PREFIX_OPEN) == true

  @JvmStatic
  fun openValue(pluginId: String): String = "$PREFIX_OPEN$pluginId"

  @JvmStatic
  fun commandValue(pluginId: String, commandId: String): String = "$PREFIX_CMD$pluginId/$commandId"

  @JvmStatic
  fun parseOpen(value: String?): String? {
    if (value == null || !value.startsWith(PREFIX_OPEN)) return null
    return value.substring(PREFIX_OPEN.length).takeIf { it.isNotEmpty() }
  }

  @JvmStatic
  fun parseCommand(value: String?): Pair<String, String>? {
    if (value == null || !value.startsWith(PREFIX_CMD)) return null
    val rest = value.substring(PREFIX_CMD.length)
    val slash = rest.indexOf('/')
    if (slash <= 0 || slash == rest.length - 1) return null
    return rest.substring(0, slash) to rest.substring(slash + 1)
  }

  @JvmStatic
  fun categories(context: Context): List<Commands.Category> {
    val result = mutableListOf<Commands.Category>()
    for (manifest in PluginManager.listInstalledPlugins(context)) {
      val hasAppUi =
        manifest.type == PluginManager.TYPE_APP || manifest.type == PluginManager.TYPE_WEBAPP
      if (!hasAppUi && manifest.commands.isEmpty()) continue
      val appName = manifest.name ?: manifest.id
      val cmds = mutableListOf<Commands.Command>()
      if (hasAppUi) {
        cmds.add(
          Commands.Command(
            value = openValue(manifest.id),
            label = context.getString(R.string.plugin_command_open_app_fmt, appName),
            keyboardAction = null,
          )
        )
      }
      for (spec in manifest.commands) {
        cmds.add(
          Commands.Command(
            value = commandValue(manifest.id, spec.id),
            label = spec.title,
            keyboardAction = null,
          )
        )
      }
      if (cmds.isNotEmpty()) {
        result.add(
          Commands.Category(
            titleRes = 0,
            commands = cmds,
            titleText = appName,
            id = "plugin:${manifest.id}",
          )
        )
      }
    }
    return result
  }

  @JvmStatic
  fun label(context: Context, value: String?): String? {
    parseOpen(value)?.let { pluginId ->
      val manifest = PluginManager.readManifest(context, pluginId) ?: return null
      val appName = manifest.name ?: manifest.id
      return context.getString(R.string.plugin_command_open_app_fmt, appName)
    }
    parseCommand(value)?.let { (pluginId, cmdId) ->
      val manifest = PluginManager.readManifest(context, pluginId) ?: return null
      return manifest.commands.firstOrNull { it.id == cmdId }?.title
    }
    return null
  }

  @JvmStatic
  fun extractNodeText(node: AccessibilityNodeInfoCompat?): String? {
    if (node == null) return null
    val text = node.text?.toString()?.trim()
    if (!text.isNullOrEmpty()) return text
    val desc = node.contentDescription?.toString()?.trim()
    if (!desc.isNullOrEmpty()) return desc
    return null
  }

  @JvmStatic
  fun perform(
    context: Context,
    action: String?,
    focusedText: String?,
    speak: Consumer<String>,
  ): Boolean {
    parseOpen(action)?.let { pluginId ->
      if (!PluginManager.isInstalled(context, pluginId)) {
        return true
      }
      runCatching { context.startActivity(PluginAppActivity.createIntent(context, pluginId)) }
        .onFailure {
          LogUtils.e(TAG, it, "Failed to launch plugin activity %s", pluginId)
          speak.accept(context.getString(R.string.plugin_app_load_failed))
        }
      return true
    }
    parseCommand(action)?.let { (pluginId, cmdId) ->
      if (!PluginManager.isInstalled(context, pluginId)) {
        return true
      }
      val appContext = context.applicationContext ?: context
      val input = needsInput(pluginId)
      val clipboardText = if (input) runCatching { readClipboardText(appContext) }.getOrNull() else null
      val executor = if (input) commandExecutor else lyricsExecutor
      val failMsg = appContext.getString(R.string.plugin_app_load_failed)
      executor.execute {
        val innerFuture =
          commandExecutor.submit<String?> {
            val manifest = PluginManager.readManifest(appContext, pluginId) ?: return@submit null
            val spec =
              manifest.commands.firstOrNull { it.id == cmdId } ?: return@submit null
            val loaded =
              PluginManager.loadClassOrNull(appContext, pluginId, spec.actionClass)
                ?: return@submit null
            val host =
              loaded.getDeclaredConstructor().newInstance() as? PluginCommandHost
                ?: return@submit null
            host.execute(appContext, if (input) focusedText else null, clipboardText)?.trim()
          }
        val output =
          try {
            innerFuture.get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          } catch (e: TimeoutException) {
            innerFuture.cancel(true)
            LogUtils.e(TAG, "Plugin command %s/%s timed out", pluginId, cmdId)
            failMsg
          } catch (t: Throwable) {
            LogUtils.e(TAG, t, "Failed to run plugin command %s/%s", pluginId, cmdId)
            failMsg
          }
        if (!output.isNullOrEmpty() && !AssistantRadioPlayback.silenceLegacyShortcut(pluginId, cmdId, output)) {
          mainHandler.post { speak.accept(output) }
        }
      }
      return true
    }
    return false
  }

  private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
  }
}
