package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationReader
import java.util.Locale

class LauncherVoiceSearchActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianReaderGate.check(this)) {
      finish()
      return
    }
    val pkg = intent.getStringExtra(LauncherRuntimeBridge.KEY_PACKAGE)
    if (pkg.isNullOrBlank() || pkg == packageName || packageManager.getLaunchIntentForPackage(pkg) == null) {
      finish()
      return
    }
    if (savedInstanceState != null) return
    val voice = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
      putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
      putExtra(
        RecognizerIntent.EXTRA_PROMPT,
        getString(R.string.command_launcher_voice_prompt, NotificationReader.appName(this@LauncherVoiceSearchActivity, pkg)),
      )
    }
    runCatching { startActivityForResult(voice, RECOGNIZE) }.onFailure {
      Toast.makeText(this, R.string.command_launcher_voice_unavailable, Toast.LENGTH_LONG).show()
      finish()
    }
  }

  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode != RECOGNIZE) return
    if (!MeridianReaderGate.isEnabled(this)) {
      finish()
      return
    }
    val pkg = intent.getStringExtra(LauncherRuntimeBridge.KEY_PACKAGE)
    val query = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
    if (resultCode == RESULT_OK && !pkg.isNullOrBlank() && !query.isNullOrBlank()) {
      search(pkg, query)
    }
    finish()
  }

  private fun search(pkg: String, query: String) {
    val encoded = Uri.encode(query)
    val attempts = buildList {
      val url = when (pkg) {
        "com.google.android.apps.maps" -> "geo:0,0?q=$encoded"
        "com.android.vending" -> "market://search?q=$encoded"
        "com.spotify.music" -> "spotify:search:$encoded"
        else -> null
      }
      if (url != null) add(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
      add(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, query).putExtra("query", query))
      add(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
    }
    if (attempts.any { open(it.setPackage(pkg)) }) return
    val fallback = packageManager.getLaunchIntentForPackage(pkg) ?: return
    val copied = runCatching {
      val clipboard = getSystemService(ClipboardManager::class.java) ?: return@runCatching false
      clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.command_launcher_voice_search), query))
      true
    }.getOrDefault(false)
    if (open(fallback)) {
      Toast.makeText(
        this,
        if (copied) R.string.command_launcher_voice_paste else R.string.command_launcher_voice_search_unsupported,
        Toast.LENGTH_LONG,
      ).show()
    }
  }

  private fun open(intent: Intent): Boolean {
    if (intent.resolveActivity(packageManager) == null) return false
    return runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
  }

  private companion object {
    const val RECOGNIZE = 1
  }
}
