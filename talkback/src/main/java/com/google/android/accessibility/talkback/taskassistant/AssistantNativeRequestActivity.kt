package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID

object AssistantNativeRequest {
  data class Pending(val token: String, val request: VoiceInteractionSession.Request, val question: String,
    val options: List<String>, val done: (Int?) -> Unit)
  private var pending: Pending? = null
  private val main = Handler(Looper.getMainLooper())
  fun present(session: VoiceInteractionSession, request: VoiceInteractionSession.Request, question: String,
    options: List<String>, done: (Int?) -> Unit) {
    cancelAll()
    val token = UUID.randomUUID().toString()
    pending = Pending(token, request, question.take(2000), options.map { it.take(200) }, done)
    runCatching { session.startAssistantActivity(Intent(session.context, AssistantNativeRequestActivity::class.java).putExtra("token", token)) }
      .onFailure { settle(token, null) }
    main.postDelayed({ settle(token, null) }, 60_000)
  }
  fun get(token: String): Pending? = pending?.takeIf { it.token == token }
  fun settle(token: String, index: Int?) {
    val value = get(token) ?: return
    pending = null
    main.removeCallbacksAndMessages(null)
    runCatching { value.done(index?.takeIf { it in value.options.indices }) }
  }
  fun cancel(request: VoiceInteractionSession.Request) {
    if (pending?.request === request) { pending = null; main.removeCallbacksAndMessages(null) }
  }
  fun cancelAll() { pending?.let { settle(it.token, null) } }
}

class AssistantNativeRequestActivity : Activity() {
  private var token = ""
  private lateinit var speech: AssistantSpeechInput
  private val main = Handler(Looper.getMainLooper())
  private var registered = false
  private var stopWatching: Runnable? = null
  private val stopReceiver = object : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: Intent?) { finish() }
  }
  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    token = intent.getStringExtra("token").orEmpty()
    val value = AssistantNativeRequest.get(token)
    if (value == null || !AssistantAvailability.available(this) || getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) { finish(); return }
    speech = AssistantSpeechInput(this)
    stopWatching = MeridianReaderGate.watch(this) { speech.cancel(); finish() }
    val filter = android.content.IntentFilter(AssistantAvailability.STOP)
    if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(stopReceiver, filter, RECEIVER_NOT_EXPORTED)
    else registerReceiver(stopReceiver, filter)
    registered = true
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
    val question = TextView(this).apply { text = value.question }
    column.addView(question)
    fun finishChoice(index: Int?) {
      AssistantNativeRequest.settle(token, index?.takeIf { AssistantAvailability.available(this) })
      finish()
    }
    value.options.forEachIndexed { index, label ->
      column.addView(Button(this).apply { text = label; setOnClickListener { finishChoice(index) } })
    }
    column.addView(Button(this).apply {
      text = "Trả lời bằng giọng nói"
      setOnClickListener {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
          question.text = "Hãy dùng các nút hoặc cấp quyền micrô trong cài đặt"; return@setOnClickListener
        }
        if (!speech.start { result ->
          val text = result.getOrNull()?.let(AssistantWakeSettings::normalized)
          val matches = value.options.indices.filter { AssistantWakeSettings.normalized(value.options[it]) == text }
          if (matches.size == 1) finishChoice(matches.single()) else question.text = "Chưa rõ lựa chọn. Hãy chọn một nút trên màn hình"
        }) question.text = "Chưa có mô hình giọng nói. Hãy chọn nút trên màn hình"
      }
    })
    column.addView(Button(this).apply { text = "Hủy"; setOnClickListener { finishChoice(null) } })
    setContentView(ScrollView(this).apply { addView(column) })
    AssistantInteraction.setBusy("native-request", true)
    main.postDelayed({ finishChoice(null) }, 60_000)
  }
  override fun onPause() {
    if (::speech.isInitialized) speech.cancel()
    AssistantNativeRequest.settle(token, null)
    finish()
    super.onPause()
  }
  override fun onDestroy() {
    stopWatching?.run()
    main.removeCallbacksAndMessages(null)
    if (registered) unregisterReceiver(stopReceiver)
    if (::speech.isInitialized) speech.close()
    AssistantNativeRequest.settle(token, null)
    AssistantInteraction.setBusy("native-request", false)
    super.onDestroy()
  }
}
