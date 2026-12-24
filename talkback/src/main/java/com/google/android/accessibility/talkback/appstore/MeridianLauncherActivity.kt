package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ResultReceiver
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.update.UpdatesFragment
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.update.UpdateProcessManager
import com.google.android.accessibility.talkback.commands.CommandsFragment
import com.google.android.accessibility.talkback.ipc.IpcService
import com.google.android.accessibility.talkback.notificationlist.NotificationListActivity
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings
import com.google.android.accessibility.talkback.report.CrashLog
import com.google.android.accessibility.utils.preference.PreferencesActivity
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Static Home launcher shell Activity (`CATEGORY_HOME`, disabled by default in AndroidManifest.xml)
 * enabled only when the `meridian_launcher` `.mpk` plugin is installed from Meridian Store.
 *
 * Runs in the `:meridian_launcher` process. Reader features are reached through IPC.
 */
class MeridianLauncherActivity : Activity(), MeridianLauncherImportHost, MeridianLauncherRuntimeHost {
  private data class PendingRuntimeRequest(
    val command: Int,
    val fields: Bundle,
    val receiver: ResultReceiver?,
  )

  private var waitingForPackage = false
  private var blockedForReader = false
  private var releaseReaderWatch: Runnable? = null
  private val checkPendingPackage = object : Runnable {
    override fun run() {
      if (isFinishing || isDestroyed || !waitingForPackage) return
      if (PendingPluginUpdates.isAwaiting(this@MeridianLauncherActivity, MeridianLauncherIntegration.PLUGIN_ID)) {
        mainHandler.postDelayed(this, 1000L)
      } else {
        waitingForPackage = false
        recreate()
      }
    }
  }
  private var appHost: MeridianLauncherHost? = null
  private val packageReload = LauncherPackageReload()
  private var importConnection: ServiceConnection? = null
  private var runtimeMessenger: Messenger? = null
  private var runtimeBound = false
  private var quiescingForSelfUpdate = false
  private var resumedWhileKeyguardLocked = false
  private val mainHandler = Handler(Looper.getMainLooper())
  private val deferredBindRunnable = Runnable {
    if (!isFinishing && !isDestroyed && !quiescingForSelfUpdate) {
      bindRuntimeService()
    }
  }
  private val prepareUpdateReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action == UpdateProcessManager.ACTION_PREPARE_SELF_UPDATE) {
        quiescingForSelfUpdate = true
        mainHandler.removeCallbacks(deferredBindRunnable)
        failPendingRuntimeRequests()
        unbindRuntimeService()
      }
    }
  }
  private var prepareUpdateReceiverRegistered = false
  private val pendingRuntimeRequests = ArrayDeque<PendingRuntimeRequest>()
  private val runtimeConnection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
      runtimeMessenger = Messenger(binder)
      flushPendingRuntimeRequests()
    }

    override fun onServiceDisconnected(name: ComponentName) {
      runtimeMessenger = null
      failPendingRuntimeRequests()
    }

    override fun onBindingDied(name: ComponentName) {
      unbindRuntimeService()
      failPendingRuntimeRequests()
    }

    override fun onNullBinding(name: ComponentName) {
      unbindRuntimeService()
      failPendingRuntimeRequests()
    }
  }
  private val launcherPreferences by lazy { getSharedPreferences("meridian_launcher", MODE_PRIVATE) }
  private val keySettingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key != null && LauncherRuntimeBridge.isSetting(key)) syncLauncherKeys()
  }

  override fun syncLauncherKeys() {
    val fields = Bundle()
    launcherPreferences.all.forEach { (key, value) ->
      if (LauncherRuntimeBridge.isSetting(key)) {
        when (value) {
          is Boolean -> fields.putBoolean(key, value)
          is Float -> fields.putFloat(key, value)
          is String -> fields.putString(key, value)
        }
      }
    }
    requestRuntime(LauncherRuntimeBridge.SYNC, fields)
  }

  override fun getLauncherRuntimeState(receiver: ResultReceiver) {
    requestRuntime(LauncherRuntimeBridge.STATE, Bundle(), receiver)
  }

  override fun getLauncherSummary(receiver: ResultReceiver) {
    requestRuntime(LauncherRuntimeBridge.STATE, Bundle().apply {
      putBoolean(LauncherRuntimeBridge.KEY_COUNTS_ONLY, true)
    }, receiver)
  }

  override fun recordLauncherAction(packageName: String, name: String, receiver: ResultReceiver) {
    val fields = Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_PACKAGE, packageName)
      putString(LauncherRuntimeBridge.KEY_NAME, name)
    }
    requestRuntime(LauncherRuntimeBridge.RECORD, fields, receiver)
  }

  override fun playLauncherAction(packageName: String, className: String, name: String, steps: String) {
    val fields = Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_PACKAGE, packageName)
      putString(LauncherRuntimeBridge.KEY_CLASS, className)
      putString(LauncherRuntimeBridge.KEY_NAME, name)
      putString(LauncherRuntimeBridge.KEY_STEPS, steps)
    }
    requestRuntime(LauncherRuntimeBridge.PLAY, fields)
  }

  override fun dismissLauncherNotification(key: String?) {
    requestRuntime(LauncherRuntimeBridge.DISMISS, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_NAME, key)
    })
  }

  override fun openLauncherSystemPanel(quickSettings: Boolean) {
    requestRuntime(LauncherRuntimeBridge.OPEN_PANEL, Bundle().apply {
      putBoolean(LauncherRuntimeBridge.KEY_NAME, quickSettings)
    })
  }

  override fun runMeridianCommand(commandValue: String?) {
    if (commandValue.isNullOrEmpty()) return
    requestRuntime(LauncherRuntimeBridge.RUN_COMMAND, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_NAME, commandValue)
    })
  }

  override fun searchMeridianCommands(query: String?, receiver: ResultReceiver?) {
    if (receiver == null) return
    requestRuntime(LauncherRuntimeBridge.SEARCH_COMMANDS, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_NAME, query?.take(120))
    }, receiver)
  }

  override fun openMeridianCommands(): Boolean = runCatching {
    startActivity(Intent(this, TalkBackSubSettings::class.java).apply {
      putExtra(PreferencesActivity.FRAGMENT_NAME, CommandsFragment::class.java.name)
    })
  }.isSuccess

  override fun syncLauncherMacros(macrosJson: String?) {
    requestRuntime(LauncherRuntimeBridge.SYNC_MACROS, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_STEPS, macrosJson.orEmpty())
    })
  }

  override fun toggleAppDirectTouch(packageName: String?, receiver: ResultReceiver?) {
    if (packageName.isNullOrEmpty()) {
      receiver?.send(0, null)
      return
    }
    requestRuntime(LauncherRuntimeBridge.TOGGLE_DIRECT_TOUCH, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_PACKAGE, packageName)
    }, receiver)
  }

  override fun openAppAccessibilitySettings(packageName: String?, target: String?) {
    requestRuntime(LauncherRuntimeBridge.OPEN_A11Y_SETTINGS, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_PACKAGE, packageName.orEmpty())
      putString(LauncherRuntimeBridge.KEY_NAME, target.orEmpty())
    })
  }

  override fun recognizeQrImage(imagePath: String?, receiver: ResultReceiver?) {
    if (imagePath.isNullOrEmpty()) {
      receiver?.send(0, null)
      return
    }
    requestRuntime(LauncherRuntimeBridge.RECOGNIZE_QR, Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_NAME, imagePath)
    }, receiver)
  }

  private fun bindRuntimeService(): Boolean {
    if (runtimeBound) return true
    if (quiescingForSelfUpdate) return false
    val quiesceMs = UpdateProcessManager.postUpdateQuiesceRemainingMs(this)
    if (quiesceMs > 0L) {
      mainHandler.removeCallbacks(deferredBindRunnable)
      mainHandler.postDelayed(deferredBindRunnable, quiesceMs)
      return true
    }
    val bound = runCatching {
      bindService(Intent(this, IpcService::class.java), runtimeConnection, Context.BIND_AUTO_CREATE)
    }.onFailure { LogUtils.w(TAG, "Cannot bind launcher runtime: %s", it.javaClass.simpleName) }
      .getOrDefault(false)
    runtimeBound = bound
    return bound
  }

  private fun unbindRuntimeService() {
    runtimeMessenger = null
    if (runtimeBound) {
      runtimeBound = false
      runCatching { unbindService(runtimeConnection) }
    }
  }

  private fun sendRuntimeMessage(messenger: Messenger, req: PendingRuntimeRequest): Boolean =
    try {
      val message = Message.obtain(null, IpcService.MSG_LAUNCHER_RUNTIME, req.command, 0)
      message.data.putBundle(IpcService.EXTRA_LAUNCHER_RUNTIME_FIELDS, req.fields)
      if (req.receiver != null) IpcService.putLauncherResult(message.data, req.receiver)
      messenger.send(message)
      true
    } catch (e: Exception) {
      LogUtils.w(TAG, "Cannot send launcher request: %s", e.javaClass.simpleName)
      req.receiver?.send(0, null)
      false
    }

  private fun flushPendingRuntimeRequests() {
    val messenger = runtimeMessenger ?: return
    while (pendingRuntimeRequests.isNotEmpty()) {
      val req = pendingRuntimeRequests.removeFirst()
      if (!sendRuntimeMessage(messenger, req)) {
        unbindRuntimeService()
        failPendingRuntimeRequests()
        return
      }
    }
  }

  private fun failPendingRuntimeRequests() {
    while (pendingRuntimeRequests.isNotEmpty()) {
      pendingRuntimeRequests.removeFirst().receiver?.send(0, null)
    }
  }

  private fun requestRuntime(command: Int, fields: Bundle, receiver: ResultReceiver? = null) {
    val req = PendingRuntimeRequest(command, fields, receiver)
    val messenger = runtimeMessenger
    if (messenger != null) {
      if (!sendRuntimeMessage(messenger, req)) {
        runtimeMessenger = null
        unbindRuntimeService()
      }
      return
    }
    if (pendingRuntimeRequests.size >= 16) {
      pendingRuntimeRequests.removeFirst().receiver?.send(0, null)
    }
    pendingRuntimeRequests.addLast(req)
    if (!bindRuntimeService()) {
      failPendingRuntimeRequests()
    }
  }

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
          IpcService.putLauncherResult(message.data, result)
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

  private var backInvokedCallback: OnBackInvokedCallback? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val cb = OnBackInvokedCallback {
        val handled = runCatching { appHost?.onBackPressed() ?: false }.getOrDefault(false)
        if (!handled) finish()
      }
      backInvokedCallback = cb
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        cb,
      )
    }
    if (!MeridianLauncherIntegration.isAvailable(this)) {
      finish()
      return
    }
    if (!MeridianReaderGate.canStart(this, MeridianLauncherIntegration.PLUGIN_ID)) {
      blockedForReader = true
      MeridianReaderGate.check(this)
      setContentView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (24 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        addView(TextView(this@MeridianLauncherActivity).apply {
          text = MeridianReaderGate.DISABLED_MESSAGE
        })
        addView(Button(this@MeridianLauncherActivity).apply {
          text = getString(R.string.talkback_preferences_title)
          setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
          }
        })
      })
      return
    }
    if (MeridianReaderGate.closeOnDisable(MeridianLauncherIntegration.PLUGIN_ID)) {
      releaseReaderWatch = MeridianReaderGate.watch(this) {
        if (!isFinishing && !isDestroyed) {
          MeridianReaderGate.check(this)
          recreate()
        }
      }
    }
    if (PendingPluginUpdates.isAwaiting(this, MeridianLauncherIntegration.PLUGIN_ID)) {
      waitingForPackage = true
      setContentView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (24 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        addView(TextView(this@MeridianLauncherActivity).apply {
          setText(R.string.plugin_update_launcher_pending)
        })
        addView(Button(this@MeridianLauncherActivity).apply {
          setText(R.string.title_pref_updates)
          setOnClickListener {
            startActivity(Intent(this@MeridianLauncherActivity, TalkBackPreferencesActivity::class.java).apply {
              putExtra(PreferencesActivity.FRAGMENT_NAME, UpdatesFragment::class.java.name)
            })
          }
        })
      })
      return
    }
    try {
      val version = PluginManager.installedVersion(this, MeridianLauncherIntegration.PLUGIN_ID)
      val instance = MeridianLauncherIntegration.createHost(this)
      if (instance == null) {
        failAndFinish()
        return
      }
      appHost = instance
      packageReload.loaded(version)
      val view = instance.onCreateView(this, savedInstanceState)
      if (view.parent == null) setContentView(view)
      launcherPreferences.registerOnSharedPreferenceChangeListener(keySettingsListener)
      ContextCompat.registerReceiver(
        this,
        prepareUpdateReceiver,
        IntentFilter(UpdateProcessManager.ACTION_PREPARE_SELF_UPDATE),
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
      prepareUpdateReceiverRegistered = true
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start meridian_launcher plugin")
      CrashLog.recordLauncherFailure(this, t)
      failAndFinish()
      return
    }
    runCatching { syncLauncherKeys() }.onFailure {
      LogUtils.e(TAG, it, "Failed to sync launcher settings")
    }
  }

  private fun reloadUpdatedPackage(): Boolean {
    if (isFinishing || isDestroyed || appHost == null) return false
    val installed = PluginManager.installedVersion(this, MeridianLauncherIntegration.PLUGIN_ID)
    if (packageReload.request(installed)) recreate()
    return packageReload.pending
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (reloadUpdatedPackage()) return
    runCatching { appHost?.onNewIntent(intent) }
  }

  override fun onStart() {
    super.onStart()
    if (blockedForReader) return
    bindRuntimeService()
    if (waitingForPackage) {
      mainHandler.removeCallbacks(checkPendingPackage)
      mainHandler.post(checkPendingPackage)
    }
  }

  override fun onResume() {
    super.onResume()
    if (blockedForReader) {
      if (MeridianReaderGate.canStart(this, MeridianLauncherIntegration.PLUGIN_ID)) recreate()
      return
    }
    if (!MeridianReaderGate.canStart(this, MeridianLauncherIntegration.PLUGIN_ID)) {
      MeridianReaderGate.check(this)
      recreate()
      return
    }
    if (reloadUpdatedPackage()) return
    resumedWhileKeyguardLocked =
      getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    if (quiescingForSelfUpdate) {
      quiescingForSelfUpdate = false
      bindRuntimeService()
    }
    runCatching { appHost?.onResume() }
  }

  override fun onPause() {
    runCatching { appHost?.onPause() }
    super.onPause()
  }

  override fun onStop() {
    mainHandler.removeCallbacks(checkPendingPackage)
    mainHandler.removeCallbacks(deferredBindRunnable)
    failPendingRuntimeRequests()
    unbindRuntimeService()
    super.onStop()
  }

  override fun onDestroy() {
    releaseReaderWatch?.run()
    releaseReaderWatch = null
    mainHandler.removeCallbacks(checkPendingPackage)
    mainHandler.removeCallbacks(deferredBindRunnable)
    if (prepareUpdateReceiverRegistered) {
      prepareUpdateReceiverRegistered = false
      runCatching { unregisterReceiver(prepareUpdateReceiver) }
    }
    closeImportConnection()
    launcherPreferences.unregisterOnSharedPreferenceChangeListener(keySettingsListener)
    failPendingRuntimeRequests()
    unbindRuntimeService()
    runCatching { appHost?.onDestroy() }
    appHost = null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      backInvokedCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
      backInvokedCallback = null
    }
    super.onDestroy()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus && reloadUpdatedPackage()) return
    if (hasFocus && resumedWhileKeyguardLocked &&
      getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
    ) {
      resumedWhileKeyguardLocked = false
      LauncherBadgeReceiver.notifyLauncher(this)
    }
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
