package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.google.android.accessibility.talkback.R
import java.security.MessageDigest
import java.util.UUID

object CommandShortcuts {
  const val ACTION_RUN_COMMAND = "com.google.android.accessibility.talkback.ACTION_RUN_COMMAND"
  const val EXTRA_COMMAND_VALUE = "meridian_command_value"
  const val EXTRA_COMMAND_LABEL = "meridian_command_label"
  const val EXTRA_SHORTCUT_TOKEN = "meridian_shortcut_token"

  private const val PREFS_NAME = "meridian_command_shortcuts"

  @JvmStatic
  fun pinCommand(context: Context, commandValue: String, commandLabel: String) {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
      Toast.makeText(context, R.string.commands_pin_shortcut_unsupported, Toast.LENGTH_SHORT).show()
      return
    }
    val token = UUID.randomUUID().toString()
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(token, commandValue)
      .apply()
    val launchIntent =
      Intent(context, CommandShortcutActivity::class.java).apply {
        action = ACTION_RUN_COMMAND
        putExtra(EXTRA_COMMAND_VALUE, commandValue)
        putExtra(EXTRA_COMMAND_LABEL, commandLabel)
        putExtra(EXTRA_SHORTCUT_TOKEN, token)
      }
    val iconRes =
      context.applicationInfo.icon.takeIf { it != 0 } ?: R.drawable.ic_gesture_googblue_24dp
    val shortcut =
      ShortcutInfoCompat.Builder(context, shortcutId(commandValue))
        .setShortLabel(commandLabel)
        .setLongLabel(commandLabel)
        .setIcon(IconCompat.createWithResource(context, iconRes))
        .setIntent(launchIntent)
        .build()
    val requested = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    if (requested) {
      Toast.makeText(
          context,
          context.getString(R.string.commands_pin_shortcut_requested, commandLabel),
          Toast.LENGTH_SHORT,
        )
        .show()
    } else {
      Toast.makeText(context, R.string.commands_pin_shortcut_unsupported, Toast.LENGTH_SHORT).show()
    }
  }

  internal fun authorizeShortcut(context: Context, intent: Intent?): String? {
    if (intent?.action != ACTION_RUN_COMMAND) return null
    val commandValue = intent.getStringExtra(EXTRA_COMMAND_VALUE)?.trim().orEmpty()
    val token = intent.getStringExtra(EXTRA_SHORTCUT_TOKEN)?.trim().orEmpty()
    if (commandValue.isEmpty() || token.isEmpty()) return null
    val authorized =
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(token, null)
    return commandValue.takeIf { it == authorized }
  }

  private fun shortcutId(commandValue: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(commandValue.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
    return "meridian_cmd_$hex"
  }
}
