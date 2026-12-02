package com.google.android.accessibility.talkback.commands

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginManager

class CommandShortcutActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val commandValue = CommandShortcuts.authorizeShortcut(this, intent).orEmpty()
    if (commandValue.isEmpty()) {
      finish()
      return
    }

    PluginCommands.parseOpen(commandValue)?.let { pluginId ->
      if (PluginManager.isInstalled(this, pluginId)) {
        startActivity(PluginAppActivity.createIntent(this, pluginId))
      } else {
        Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
      }
      finish()
      return
    }

    val service = TalkBackService.getInstance()
    if (service == null) {
      Toast.makeText(this, R.string.commands_pin_shortcut_service_inactive, Toast.LENGTH_SHORT).show()
      finish()
      return
    }

    finish()
    Handler(Looper.getMainLooper()).postDelayed(
      {
        TalkBackService.getInstance()?.performUnifiedCommand(commandValue)
      },
      120L,
    )
  }
}
