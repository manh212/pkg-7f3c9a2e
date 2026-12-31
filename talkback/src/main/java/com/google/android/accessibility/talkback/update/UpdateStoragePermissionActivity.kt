package com.google.android.accessibility.talkback.update

import vn.nghetruyen.app.audio.localtts.VoiceModelUpdates
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import com.google.android.accessibility.talkback.appstore.PendingPluginUpdates
import com.google.android.accessibility.talkback.appstore.PluginManager

class UpdateStoragePermissionActivity : Activity() {
  companion object {
    internal const val EXTRA_STORE_UPDATES = "selected_store_updates"
    internal const val EXTRA_APP_BUILD = "selected_app_build"
    internal const val EXTRA_VOICE_UPDATES = "selected_voice_updates"
    internal const val EXTRA_ASSET_UPDATES = "selected_asset_updates"
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != 1) return
    val url = intent.getStringExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL)
    if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && url != null) {
      val selected = intent.getStringExtra(EXTRA_STORE_UPDATES)
      if (selected == null) {
        Updater.install(applicationContext, url)
      } else {
        val releases = runCatching { PendingPluginUpdates.decode(selected).values }.getOrNull()
        val assets = runCatching {
          AssetUpdates.decode(intent.getStringExtra(EXTRA_ASSET_UPDATES) ?: "[]")
        }.getOrNull()
        val voices = runCatching {
          VoiceModelUpdates.decode(intent.getStringExtra(EXTRA_VOICE_UPDATES) ?: "[]")
        }.getOrNull()
        if (releases != null && assets != null && voices != null) {
          Updater.installBatch(applicationContext, releases.map { release ->
            KeyboardStore.StoreUpdate(release, release.name ?: release.id,
              PluginManager.installedVersion(this, release.id))
          }, UpdateInfo(intent.getIntExtra(EXTRA_APP_BUILD, 0), url, emptyList()), assets, voices)
        } else {
          Toast.makeText(this, R.string.update_install_failed, Toast.LENGTH_LONG).show()
        }
      }
    } else {
      Toast.makeText(this, R.string.update_storage_permission, Toast.LENGTH_LONG).show()
    }
    finish()
  }
}
