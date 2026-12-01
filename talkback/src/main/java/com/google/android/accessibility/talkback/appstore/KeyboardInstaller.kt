package com.google.android.accessibility.talkback.appstore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File

internal object KeyboardInstaller {
  private const val ACTION_STATUS = "io.meridian.keyboards.INSTALL_STATUS"
  private const val TAG = "KeyboardInstaller"

  fun install(context: Context, module: KeyboardModule, file: File) =
    commit(context) { write(it, "${module.splitName}.apk", file) }

  fun remove(context: Context, module: KeyboardModule) =
    commit(context) {
      check(module.isInstalled(context) && !module.isSelected(context))
      module.setComponentsAvailable(context, false)
      it.removeSplit(module.splitName)
    }

  fun write(session: PackageInstaller.Session, name: String, file: File) {
    session.openWrite(name, 0, file.length()).use { output ->
      file.inputStream().use { it.copyTo(output) }
      session.fsync(output)
    }
  }

  private fun commit(context: Context, stage: (PackageInstaller.Session) -> Unit) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING)
    params.setAppPackageName(context.packageName)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
    }
    val sessionId = installer.createSession(params)
    var committed = false
    try {
      installer.openSession(sessionId).use { session ->
        write(session, "base.apk", File(context.applicationInfo.sourceDir))
        stage(session)
        val callback = Intent(context, KeyboardInstallReceiver::class.java).setAction(ACTION_STATUS)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        session.commit(PendingIntent.getBroadcast(context, sessionId, callback, flags).intentSender)
        committed = true
      }
    } finally {
      if (!committed) runCatching { installer.abandonSession(sessionId) }
    }
  }

  fun receive(context: Context, intent: Intent) {
    if (intent.action != ACTION_STATUS) return
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (confirmation == null) {
          KeyboardStore.complete(context, false)
        } else {
          KeyboardStore.confirmation.value = confirmation
        }
      }
      PackageInstaller.STATUS_SUCCESS -> KeyboardStore.complete(context, true)
      else -> {
        LogUtils.w(
          TAG,
          "Keyboard installation returned %d: %s",
          status,
          intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        )
        KeyboardStore.complete(context, false)
      }
    }
  }
}

class KeyboardInstallReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) = KeyboardInstaller.receive(context, intent)
}
