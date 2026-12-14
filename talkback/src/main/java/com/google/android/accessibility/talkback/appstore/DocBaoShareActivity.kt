package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.core.os.UserManagerCompat
import java.net.URI

class DocBaoShareActivity : Activity() {
  private var releaseReaderWatch: Runnable? = null
  private var confirmation: AlertDialog? = null

  override fun onDestroy() {
    releaseReaderWatch?.run()
    confirmation?.dismiss()
    super.onDestroy()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianReaderGate.check(this)) {
      finish()
      return
    }
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, PLUGIN_ID)
    if (!available(this)) {
      syncComponent(this)
      Toast.makeText(this, "Hãy cài đặt hoặc cập nhật Đọc Báo.", Toast.LENGTH_SHORT).show()
      finish()
      return
    }
    val url = extractUrl(intent)
    if (url == null) {
      Toast.makeText(this, "Không tìm thấy liên kết bài báo hợp lệ.", Toast.LENGTH_SHORT).show()
      finish()
      return
    }
    confirmation = AlertDialog.Builder(this)
      .setTitle("Đọc hộ trong Đọc Báo")
      .setMessage("Mở bài viết từ ${URI(url).host}?")
      .setPositiveButton("Mở") { _, _ ->
        if (MeridianReaderGate.check(this) && available(this)) {
          val extras = Bundle().apply {
            putString("docbao.screen", "com.audiobook.blind.DocBaoActivity")
            putString("docbao.shared_url", url)
          }
          PluginHostBridge.launchProxyActivity(this, PLUGIN_ID, ROUTER_CLASS, extras, false)
        }
        finish()
      }
      .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
      .setOnCancelListener { finish() }
      .show()
  }

  companion object {
    private const val PLUGIN_ID = "meridian_docbao"
    private const val ROUTER_CLASS = "com.audiobook.blind.DocBaoRouterActivity"
    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    @JvmStatic
    fun available(context: Context): Boolean =
      UserManagerCompat.isUserUnlocked(context) && PluginManager.installedVersion(context, PLUGIN_ID) >= 5 &&
        PluginManager.isInstalled(context, PLUGIN_ID)

    @JvmStatic
    fun extractUrl(intent: Intent?): String? = runCatching {
      val raw = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.dataString
        Intent.ACTION_SEND -> {
          if (intent.type != "text/plain") return null
          sequenceOf(Intent.EXTRA_TEXT, Intent.EXTRA_SUBJECT).mapNotNull { key ->
            val value = intent.getCharSequenceExtra(key)?.takeIf { it.length <= 64000 }
            value?.let { URL_REGEX.find(it)?.value?.trimEnd('.', ',', ';', ']') }
          }.firstOrNull()
        }
        else -> null
      } ?: return null
      if (raw.length > 8192) return null
      val uri = URI(raw)
      if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return null
      val host = uri.host?.lowercase() ?: return null
      if (uri.userInfo != null || uri.port !in setOf(-1, 80, 443) || '.' !in host ||
          host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal") ||
          !host.substringAfterLast('.').any { it in 'a'..'z' }) return null
      uri.toASCIIString().substringBefore('#').takeIf { it.length <= 8192 }
    }.getOrNull()

    @JvmStatic
    fun syncComponent(context: Context) {
      if (!UserManagerCompat.isUserUnlocked(context)) return
      val next = if (available(context)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      val manager = context.packageManager
      val component = ComponentName(context, DocBaoShareActivity::class.java)
      runCatching {
        if (manager.getComponentEnabledSetting(component) != next) {
          manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
        }
      }
    }
  }
}
