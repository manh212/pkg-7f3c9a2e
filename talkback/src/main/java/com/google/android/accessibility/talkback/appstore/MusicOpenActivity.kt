package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.core.os.UserManagerCompat

class MusicOpenActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianReaderGate.check(this)) {
      finish()
      return
    }
    if (!available(this)) {
      syncComponent(this)
      Toast.makeText(this, "Hãy cài đặt Meridian Music trong Kho ứng dụng.", Toast.LENGTH_SHORT).show()
      finish()
      return
    }
    val uri = intent?.data
    if (uri == null) {
      PluginHostBridge.launchProxyActivity(this, PLUGIN_ID, TARGET_CLASS, null, false)
      finish()
      return
    }
    val isFile = "file".equals(uri.scheme, ignoreCase = true)
    val path = if (isFile) uri.path.orEmpty() else uri.toString()
    if (path.isEmpty()) {
      Toast.makeText(this, "Không đọc được đường dẫn tệp âm thanh.", Toast.LENGTH_SHORT).show()
      finish()
      return
    }
    if (isFile) {
      val extras = Bundle().apply {
        putString("music.open_path", path)
      }
      PluginHostBridge.launchProxyActivity(this, PLUGIN_ID, TARGET_CLASS, extras, false)
    } else {
      val forward = Intent(Intent.ACTION_VIEW, uri, this, PluginProxyActivity::class.java).apply {
        putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, PLUGIN_ID)
        putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, TARGET_CLASS)
        putExtra("music.open_path", path)
        if (!intent?.type.isNullOrEmpty()) {
          setDataAndType(uri, intent?.type)
        }
        addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
      }
      startActivity(PluginTaskRouter.routeProxy(this, forward) ?: forward)
    }
    finish()
  }

  companion object {
    const val PLUGIN_ID = "meridian_music"
    private const val TARGET_CLASS = "com.ngocnhi.meridianmusic.MusicActivity"

    @JvmStatic
    fun available(context: Context): Boolean =
      UserManagerCompat.isUserUnlocked(context) && PluginManager.isInstalled(context, PLUGIN_ID)

    @JvmStatic
    fun syncComponent(context: Context) {
      if (!UserManagerCompat.isUserUnlocked(context)) return
      val next = if (available(context)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      val manager = context.packageManager
      val component = ComponentName(context, MusicOpenActivity::class.java)
      runCatching {
        if (manager.getComponentEnabledSetting(component) != next) {
          manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
        }
      }
    }
  }
}
