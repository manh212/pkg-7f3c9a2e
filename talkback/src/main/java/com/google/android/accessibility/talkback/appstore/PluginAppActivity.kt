package com.google.android.accessibility.talkback.appstore

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File

class PluginAppActivity : AppCompatActivity() {
  private var appHost: PluginAppHost? = null
  private var webView: WebView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID)?.trim().orEmpty()
    if (pluginId.isEmpty()) {
      failAndFinish()
      return
    }
    val manifest = PluginManager.readManifest(this, pluginId)
    if (manifest == null) {
      failAndFinish()
      return
    }
    title = manifest.name ?: pluginId

    when (manifest.type) {
      PluginManager.TYPE_APP -> startNativeApp(pluginId, manifest, savedInstanceState)
      PluginManager.TYPE_WEBAPP -> startWebApp(pluginId, manifest)
      else -> failAndFinish()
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
    val loaded = PluginManager.loadClassOrNull(this, pluginId, entryClass)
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
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start native plugin app %s", pluginId)
      failAndFinish()
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun startWebApp(pluginId: String, manifest: PluginManager.Manifest) {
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
  }

  private inner class WebAppBridge {
    @JavascriptInterface
    fun speak(text: String?) {
      val msg = text?.trim().orEmpty()
      if (msg.isEmpty()) return
      runOnUiThread {
        window.decorView.announceForAccessibility(msg)
      }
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
    appHost?.onResume()
    webView?.onResume()
  }

  override fun onPause() {
    appHost?.onPause()
    webView?.onPause()
    super.onPause()
  }

  override fun onDestroy() {
    appHost?.onDestroy()
    appHost = null
    webView?.destroy()
    webView = null
    super.onDestroy()
  }

  @Suppress("DEPRECATION")
  override fun onBackPressed() {
    if (appHost?.onBackPressed() == true) {
      return
    }
    val wv = webView
    if (wv != null && wv.canGoBack()) {
      wv.goBack()
      return
    }
    super.onBackPressed()
  }

  @Suppress("DEPRECATION")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    appHost?.onActivityResult(requestCode, resultCode, data)
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    const val EXTRA_PLUGIN_ID = "meridian_plugin_id"
    private const val TAG = "PluginAppActivity"

    @JvmStatic
    fun createIntent(context: Context, pluginId: String): Intent =
      Intent(context, PluginAppActivity::class.java).apply {
        putExtra(EXTRA_PLUGIN_ID, pluginId)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
  }
}
