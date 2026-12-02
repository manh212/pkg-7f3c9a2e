package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.ResultReceiver
import android.view.KeyEvent
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.ipc.IpcService
import com.google.android.accessibility.talkback.notificationlist.NotificationListActivity
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Static Home launcher shell Activity (`CATEGORY_HOME`, disabled by default in AndroidManifest.xml)
 * enabled only when the `meridian_launcher` `.mpk` plugin is installed from Meridian Store.
 *
 * Runs in an isolated `:meridian_launcher` process so launcher crashes never disrupt TalkBack.
 */
class MeridianLauncherActivity : Activity(), MeridianLauncherImportHost {
  private var appHost: MeridianLauncherHost? = null
  private var importConnection: ServiceConnection? = null

  override fun openMeridianNotifications(): Boolean {
    if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false
    return runCatching {
      startActivity(Intent(this, NotificationListActivity::class.java))
    }.isSuccess
  }

  override fun importLayout(previousLauncher: ComponentName, receiver: ResultReceiver) {
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val isHome = packageManager.queryIntentActivities(home, 0).any {
      val activity = it.activityInfo
      activity.packageName == previousLauncher.packageName && activity.name == previousLauncher.className
    }
    if (!isHome || packageName == previousLauncher.packageName || importConnection != null) {
      receiver.send(MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
      return
    }
    val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (importConnection !== this) return
        val connection = this
        val result = object : ResultReceiver(Handler(Looper.getMainLooper())) {
          override fun onReceiveResult(code: Int, data: Bundle?) {
            if (importConnection !== connection) return
            if (code != MeridianLauncherImportHost.RESULT_READY) {
              closeImportConnection()
              receiver.send(code, data)
              return
            }
            try {
              startActivity(home.setComponent(previousLauncher).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
              LogUtils.w(TAG, "Cannot open previous launcher: %s", e.javaClass.simpleName)
              closeImportConnection()
              receiver.send(MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
            }
          }
        }
        try {
          val message = Message.obtain(null, IpcService.MSG_IMPORT_LAUNCHER_LAYOUT)
          message.data.putString(IpcService.EXTRA_IMPORT_LAUNCHER_PACKAGE, previousLauncher.packageName)
          message.data.putParcelable(IpcService.EXTRA_IMPORT_LAUNCHER_RESULT, result)
          Messenger(binder).send(message)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Cannot start launcher layout import: %s", e.javaClass.simpleName)
          closeImportConnection()
          receiver.send(MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
        }
      }

      override fun onServiceDisconnected(name: ComponentName) {
        if (importConnection !== this) return
        closeImportConnection()
        receiver.send(MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
      }

      override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

      override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }
    if (bindService(Intent(this, IpcService::class.java), connection, Context.BIND_AUTO_CREATE)) {
      importConnection = connection
    } else {
      receiver.send(MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
    }
  }

  private fun closeImportConnection() {
    importConnection?.let(::unbindService)
    importConnection = null
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    installCrashGuard()
    super.onCreate(savedInstanceState)
    try {
      val instance = MeridianLauncherIntegration.createHost(this)
      if (instance == null) {
        failAndFinish()
        return
      }
      appHost = instance
      val view = instance.onCreateView(this, savedInstanceState)
      if (view.parent == null) setContentView(view)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start meridian_launcher plugin")
      failAndFinish()
    }
  }

  private fun installCrashGuard() {
    Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
      LogUtils.e(TAG, throwable, "Uncaught exception in :meridian_launcher process")
      runCatching { finish() }
      Process.killProcess(Process.myPid())
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    runCatching { appHost?.onNewIntent(intent) }
  }

  override fun onResume() {
    super.onResume()
    runCatching { appHost?.onResume() }
  }

  override fun onPause() {
    runCatching { appHost?.onPause() }
    super.onPause()
  }

  override fun onDestroy() {
    closeImportConnection()
    runCatching { appHost?.onDestroy() }
    appHost = null
    super.onDestroy()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    runCatching { appHost?.onWindowFocusChanged(hasFocus) }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    val handled =
      runCatching { appHost?.onKeyDown(keyCode, event) ?: false }
        .getOrDefault(false)
    return if (handled) true else super.onKeyDown(keyCode, event)
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    val handled = runCatching { appHost?.onBackPressed() ?: false }.getOrDefault(false)
    if (!handled) {
      @Suppress("DEPRECATION")
      super.onBackPressed()
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    @Suppress("DEPRECATION")
    super.onActivityResult(requestCode, resultCode, data)
    runCatching { appHost?.onActivityResult(requestCode, resultCode, data) }
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    private const val TAG = "MeridianLauncherActivity"
  }
}
