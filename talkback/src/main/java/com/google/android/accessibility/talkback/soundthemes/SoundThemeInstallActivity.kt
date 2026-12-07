/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.soundthemes

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

class SoundThemeInstallActivity : AppCompatActivity() {
  private val executor = Executors.newSingleThreadExecutor()
  private var staged: StagedTheme? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val source = sourceOf(intent)
    if (source == null) {
      fail(getString(R.string.sound_theme_install_nothing))
      return
    }
    read(source)
  }

  private fun read(source: Source) {
    Toast.makeText(this, R.string.sound_theme_install_reading, Toast.LENGTH_SHORT).show()
    val context = applicationContext
    executor.execute {
      // A file of its own, as another install can run at the same time.
      val download = File(cacheDir, "sound_theme_${UUID.randomUUID()}.zip")
      val result: Any =
        try {
          val name = fetch(context, source, download)
          SoundThemes.stage(context, download, name)
        } catch (e: SoundThemes.NotAThemeException) {
          getString(R.string.sound_theme_install_not_a_theme, e.message)
        } catch (e: IOException) {
          LogUtils.w(TAG, "Cannot read sound theme: %s", e)
          getString(R.string.sound_theme_install_failed, e.message ?: "")
        } catch (e: Throwable) {
          // A theme file can be made to throw anything, such as a manifest nested deeply enough to
          // overflow the stack, and this runs in the screen reader's process.
          LogUtils.w(TAG, "Cannot install sound theme: %s", e)
          getString(R.string.sound_theme_install_failed, e.message ?: "")
        } finally {
          download.delete()
        }
      runOnUiThread {
        if (isFinishing || isDestroyed) {
          (result as? StagedTheme)?.let { SoundThemes.discard(it) }
        } else if (result is StagedTheme) {
          staged = result
          confirm(result)
        } else {
          fail(result as String)
        }
      }
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    // Dismissed without installing.
    staged?.let { SoundThemes.discard(it) }
    staged = null
    executor.shutdown()
  }

  private fun confirm(theme: StagedTheme) {
    var message =
      SoundThemesFragment.describe(this, theme.manifest, theme.sounds.size)
    if (SoundThemes.replacesInstalled(this, theme)) {
      message += "\n\n" + getString(R.string.sound_theme_install_replaces)
    }
    if (theme.skipped.isNotEmpty()) {
      message +=
        "\n\n" + getString(R.string.sound_theme_install_skipped, theme.skipped.joinToString("\n"))
    }
    AlertDialog.Builder(this)
      .setTitle(getString(R.string.sound_theme_install_title, theme.manifest.name))
      .setMessage(message)
      .setPositiveButton(R.string.sound_theme_install_and_use) { _, _ -> install(theme, true) }
      .setNeutralButton(R.string.sound_theme_install) { _, _ -> install(theme, false) }
      .setNegativeButton(android.R.string.cancel, null)
      .setOnDismissListener { finish() }
      .show()
  }

  private fun install(theme: StagedTheme, use: Boolean) {
    staged = null
    val prefs = SharedPreferencesUtils.getSharedPreferences(this)
    try {
      SoundThemes.install(this, prefs, theme, use)
      val done = if (use) R.string.sound_theme_installed_in_use else R.string.sound_theme_installed
      Toast.makeText(applicationContext, getString(done, theme.manifest.name), Toast.LENGTH_LONG)
        .show()
    } catch (e: IOException) {
      Toast.makeText(
          applicationContext,
          getString(R.string.sound_theme_install_failed, e.message ?: ""),
          Toast.LENGTH_LONG,
        )
        .show()
    }
  }

  private fun fail(message: String) {
    AlertDialog.Builder(this)
      .setMessage(message)
      .setPositiveButton(android.R.string.ok, null)
      .setOnDismissListener { finish() }
      .show()
  }

  internal sealed class Source {
    data class FromFile(val uri: Uri) : Source()
  }

  internal fun sourceOf(intent: Intent): Source? {
    return when (intent.action) {
      Intent.ACTION_VIEW -> fileSource(intent.data)
      Intent.ACTION_SEND ->
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
          fileSource(it)
        }
      else -> null
    }
  }

  /**
   * A file to read, if it is a content URI. Another app could name a file:// path that only
   * Backtalk may read, and Backtalk would read it with its own permissions.
   */
  private fun fileSource(uri: Uri?): Source? =
    uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }?.let { Source.FromFile(it) }

  @Throws(IOException::class)
  private fun fetch(context: Context, source: Source, file: File): String =
    when (source) {
      is Source.FromFile -> {
        val input =
          context.contentResolver.openInputStream(source.uri)
            ?: throw IOException("cannot open ${source.uri}")
        input.use { ThemeLinks.copyLimited(it, file) }
        displayName(context, source.uri)?.substringBeforeLast('.') ?: "Sound theme"
      }
    }

  private fun displayName(context: Context, uri: Uri): String? =
    try {
      context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: RuntimeException) {
      uri.lastPathSegment
    }

  companion object {
    private const val TAG = "SoundThemeInstall"
    @JvmStatic
    fun fileIntent(context: Context, uri: Uri): Intent =
      Intent(context, SoundThemeInstallActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setData(uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

  }
}
