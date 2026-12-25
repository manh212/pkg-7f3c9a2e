package com.google.android.accessibility.talkback.appstore

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.net.Uri
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.os.Process
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File

open class PluginAppActivity : Activity() {
  protected open val fixedPluginId: String? = null
  private var casioRevision: CasioPackage.Revision? = null
  private var casioPackageChange: BroadcastReceiver? = null
  private var activeId: String? = null
  private var releaseReaderWatch: Runnable? = null
  private var appHost: PluginAppHost? = null
  private var backInvokedCallback: OnBackInvokedCallback? = null
  private var webView: WebView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    if (fixedPluginId == null) installCrashGuard()
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val cb = OnBackInvokedCallback { handleBackPress() }
      backInvokedCallback = cb
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        cb,
      )
    }
    val pluginId =
      intent.getStringExtra(EXTRA_PLUGIN_ID)?.trim()?.takeIf { it.isNotEmpty() }
        ?: intent.data?.host?.trim().orEmpty()
    if (pluginId.isEmpty() || !acceptsPlugin(pluginId) || !PluginManager.isInstalled(this, pluginId)) {
      finish()
      return
    }
    if (!MeridianReaderGate.checkStart(this, pluginId)) {
      finish()
      return
    }
    if (pluginId == CasioPackage.ID && fixedPluginId == null) {
      startActivity(createIntent(this, pluginId))
      if (isTaskRoot) finishAndRemoveTask() else finish()
      return
    }
    PluginTaskRouter.appIntent(this, pluginId, intent)?.let { target ->
      startActivity(target)
      finish()
      return
    }
    activeId = pluginId
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, pluginId)
    if (pluginId == PhoneIntegration.PLUGIN_ID) {
      PhoneIntegration.syncPhone(this)
      runCatching { startActivity(PhoneIntegration.createLaunchIntent(this)) }
        .onFailure {
          LogUtils.e(TAG, it, "Failed to launch meridian_phone MainActivity")
          failAndFinish()
          return
        }
      finish()
      return
    }
    if (pluginId == RecorderIntegration.PLUGIN_ID) {
      RecorderIntegration.syncRecorder(this)
      runCatching { startActivity(RecorderIntegration.createLaunchIntent(this)) }
        .onFailure {
          LogUtils.e(TAG, it, "Failed to launch meridian_recorder MainActivity")
          failAndFinish()
          return
        }
      finish()
      return
    }
    val manifest = PluginManager.readManifest(this, pluginId)
    if (manifest == null) {
      finish()
      return
    }
    val label = manifest.name ?: pluginId
    title = label
    runCatching { setTaskDescription(ActivityManager.TaskDescription(label)) }

    when (manifest.type) {
      PluginManager.TYPE_APP -> startNativeApp(pluginId, manifest, savedInstanceState)
      PluginManager.TYPE_WEBAPP -> startWebApp(pluginId, manifest)
      else -> failAndFinish()
    }
  }

  private fun installCrashGuard() {
    Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
      LogUtils.e(TAG, throwable, "Uncaught exception in isolated plugin process")
      runCatching { finishAndRemoveTask() }
      Process.killProcess(Process.myPid())
    }
  }

  private fun startNativeApp(
    pluginId: String,
    manifest: PluginManager.Manifest,
    savedInstanceState: Bundle?,
  ) {
    val entryClass = manifest.entryClass
    if (entryClass.isNullOrBlank()) {
      failAndFinish()
      return
    }
    val loaded = if (fixedPluginId == CasioPackage.ID) {
      if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allowsPlugin(this, CasioPackage.ID, null)) {
        null
      } else {
        val required = CasioPackage.revision(this)
        casioRevision = required
        required?.let { CasioPackage.load(this, it) }
      }
    } else {
      PluginManager.loadClassOrNull(this, pluginId, entryClass)
    }
    if (loaded == null) {
      failAndFinish()
      return
    }
    try {
      val instance = loaded.getDeclaredConstructor().newInstance() as? PluginAppHost
      if (instance == null) {
        failAndFinish()
        return
      }
      appHost = instance
      setContentView(instance.onCreateView(this, savedInstanceState))
      if (fixedPluginId == CasioPackage.ID) watchCasioPackage()
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start native plugin app %s", pluginId)
      failAndFinish()
    }
  }

  internal fun acceptsPlugin(pluginId: String?): Boolean =
    fixedPluginId == null || fixedPluginId == pluginId

  private fun checkCasioRevision(): Boolean {
    if (fixedPluginId != CasioPackage.ID || casioRevision == null) return !isFinishing
    if (CasioPackage.revision(this) == casioRevision) return !isFinishing
    finish()
    return false
  }

  private fun watchCasioPackage() {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == CasioPackage.ACTION_CHANGED) checkCasioRevision()
      }
    }
    ContextCompat.registerReceiver(this, receiver, IntentFilter(CasioPackage.ACTION_CHANGED),
      ContextCompat.RECEIVER_NOT_EXPORTED)
    casioPackageChange = receiver
    checkCasioRevision()
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun startWebApp(pluginId: String, manifest: PluginManager.Manifest) {
    if (com.google.android.accessibility.talkback.licensing.PluginLicenseVault.isProtectedPlugin(pluginId) &&
      !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allowsPlugin(this, pluginId, null)) {
      failAndFinish()
      return
    }
    val dir = PluginManager.activePluginDir(this, pluginId)
    if (dir == null) {
      failAndFinish()
      return
    }
    val assetRel = manifest.entryAsset?.takeIf { it.isNotBlank() } ?: "index.html"
    val assetsRoot = File(dir, "assets").canonicalFile
    val entryFile = File(assetsRoot, assetRel).canonicalFile
    if (!entryFile.path.startsWith(assetsRoot.path + File.separator) || !entryFile.isFile) {
      failAndFinish()
      return
    }
    try {
      val wv =
        WebView(this).apply {
          settings.javaScriptEnabled = true
          settings.domStorageEnabled = true
          settings.allowFileAccess = true
          settings.allowFileAccessFromFileURLs = true
          settings.cacheMode = WebSettings.LOAD_NO_CACHE
          addJavascriptInterface(WebAppBridge(), "MeridianBridge")
          loadUrl("file://${entryFile.absolutePath}")
        }
      webView = wv
      setContentView(wv)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start web plugin app %s", pluginId)
      failAndFinish()
    }
  }

  private inner class WebAppBridge {
    @JavascriptInterface
    fun speak(text: String?) {
      val msg = text?.trim().orEmpty()
      if (msg.isEmpty()) return
      runOnUiThread { window.decorView.announceForAccessibility(msg) }
    }

    @JavascriptInterface
    fun copy(text: String?) {
      val value = text ?: return
      runOnUiThread {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("meridian", value))
      }
    }

    @JavascriptInterface
    fun close() {
      runOnUiThread { finish() }
    }
  }

  override fun onResume() {
    super.onResume()
    if (!MeridianReaderGate.canResume(this, activeId) || !checkCasioRevision()) return
    runCatching { appHost?.onResume() }
      .onFailure { LogUtils.e(TAG, it, "Plugin onResume failed") }
    webView?.onResume()
  }

  override fun onPause() {
    runCatching { appHost?.onPause() }
      .onFailure { LogUtils.e(TAG, it, "Plugin onPause failed") }
    webView?.onPause()
    super.onPause()
  }

  override fun onDestroy() {
    releaseReaderWatch?.run()
    casioPackageChange?.let { unregisterReceiver(it) }
    casioPackageChange = null
    runCatching { appHost?.onDestroy() }
      .onFailure { LogUtils.e(TAG, it, "Plugin onDestroy failed") }
    appHost = null
    webView?.destroy()
    webView = null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      backInvokedCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
      backInvokedCallback = null
    }
    super.onDestroy()
  }

  private fun handleBackPress() {
    val handled =
      runCatching { appHost?.onBackPressed() == true }
        .onFailure { LogUtils.e(TAG, it, "Plugin onBackPressed failed") }
        .getOrDefault(false)
    if (handled) {
      return
    }
    val wv = webView
    if (wv != null && wv.canGoBack()) {
      wv.goBack()
      return
    }
    finish()
  }

  @Suppress("DEPRECATION")
  override fun onBackPressed() {
    handleBackPress()
  }

  @Suppress("DEPRECATION")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (!MeridianReaderGate.canStart(this, activeId)) return
    runCatching { appHost?.onActivityResult(requestCode, resultCode, data) }
      .onFailure { LogUtils.e(TAG, it, "Plugin onActivityResult failed") }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (!acceptsPlugin(intent.getStringExtra(EXTRA_PLUGIN_ID)) ||
      !MeridianReaderGate.checkStart(this, activeId) || !checkCasioRevision()) return
    setIntent(intent)
    runCatching { appHost?.onNewIntent(intent) }
      .onFailure { LogUtils.e(TAG, it, "Plugin onNewIntent failed") }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    val handled =
      runCatching { appHost?.onKeyDown(keyCode, event) == true }
        .onFailure { LogUtils.e(TAG, it, "Plugin onKeyDown failed") }
        .getOrDefault(false)
    return if (handled) true else super.onKeyDown(keyCode, event)
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (!MeridianReaderGate.canStart(this, activeId)) return
    runCatching {
      appHost?.onRequestPermissionsResult(requestCode, permissions.map { it }.toTypedArray(), grantResults)
    }.onFailure { LogUtils.e(TAG, it, "Plugin onRequestPermissionsResult failed") }
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    const val EXTRA_PLUGIN_ID = "meridian_plugin_id"
    private const val TAG = "PluginAppActivity"

    @JvmStatic
    fun createIntent(context: Context, pluginId: String): Intent {
      PluginTaskRouter.appIntent(context, pluginId, null)?.let { return it }
      if (pluginId == RecorderIntegration.PLUGIN_ID && RecorderIntegration.isAvailable(context)) {
        return RecorderIntegration.createLaunchIntent(context)
      }
      if (pluginId == PhoneIntegration.PLUGIN_ID && PhoneIntegration.isAvailable(context)) {
        return PhoneIntegration.createLaunchIntent(context)
      }
      val targetClass =
        when (pluginId) {
          CasioPackage.ID -> CasioAppActivity::class.java
          VnspeakIntegration.PLUGIN_ID -> VnspeakSettingsActivity::class.java
          MeridianLauncherIntegration.PLUGIN_ID -> MeridianLauncherActivity::class.java
          MeridianSmsIntegration.PLUGIN_ID -> {
            MeridianSmsIntegration.syncSms(context)
            MeridianSmsActivity::class.java
          }
          else -> PluginAppActivity::class.java
        }
      return Intent(context, targetClass).apply {
        putExtra(EXTRA_PLUGIN_ID, pluginId)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (targetClass == PluginAppActivity::class.java) {
          data = Uri.parse("meridian-plugin://$pluginId")
          addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        }
      }
    }
  }
}
