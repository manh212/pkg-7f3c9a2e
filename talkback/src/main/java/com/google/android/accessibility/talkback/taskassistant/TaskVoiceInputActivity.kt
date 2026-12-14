package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference

class TaskVoiceInputActivity : Activity() {
  private lateinit var speech: AssistantSpeechInput
  private lateinit var status: TextView
  private var resumed = false
  private var permitted = false
  private var started = false
  private var settled = false
  private val token: Long get() = intent.getLongExtra(REQUEST_TOKEN, 0)

  private fun available(): Boolean = AssistantAvailability.available(this) &&
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true &&
    getSystemService(KeyguardManager::class.java)?.isDeviceLocked != true && TaskAssistant.isVoiceRequestPending(token)

  private var stopWatching: Runnable? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!available()) { finish(); return }
    active = WeakReference(this)
    speech = AssistantSpeechInput(this)
    stopWatching = MeridianReaderGate.watch(this) { complete(null) }
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
    status = TextView(this).apply { text = "Nhận yêu cầu bằng giọng nói" }
    column.addView(status)
    column.addView(Button(this).apply { text = "Nói xong"; setOnClickListener { speech.stop() } })
    column.addView(Button(this).apply { text = "Hủy"; setOnClickListener { complete(null) } })
    setContentView(column)
    permitted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (!permitted) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
  }

  override fun onResume() {
    super.onResume()
    resumed = true
    listen()
  }

  private fun listen() {
    if (!::speech.isInitialized || settled || started || !permitted || !resumed) return
    if (!available()) { complete(null); return }
    started = true
    status.text = "Đang nghe"
    if (!speech.start { result -> complete(result.getOrNull()) }) complete(null)
  }

  private fun complete(text: String?) {
    if (settled) return
    settled = true
    if (::speech.isInitialized) speech.cancel()
    finish()
    TaskAssistant.onVoiceResult(token, text)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != 1) return
    permitted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
    if (permitted) listen() else complete(null)
  }

  override fun onPause() {
    resumed = false
    if (started && !settled) complete(null)
    super.onPause()
  }

  override fun onDestroy() {
    stopWatching?.run()
    if (::speech.isInitialized) speech.close()
    if (active?.get() === this) active = null
    super.onDestroy()
  }

  companion object {
    const val REQUEST_TOKEN = "task_voice_request"
    private var active: WeakReference<TaskVoiceInputActivity>? = null
    fun cancel(token: Long) { active?.get()?.takeIf { it.token == token }?.complete(null) }
  }
}
