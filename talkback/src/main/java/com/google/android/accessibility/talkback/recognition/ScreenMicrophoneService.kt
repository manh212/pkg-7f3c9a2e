package com.google.android.accessibility.talkback.recognition

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class ScreenMicrophoneActivity : ComponentActivity() {
  private val token by lazy { intent.getIntExtra("token", 0) }
  private var dispatched = false
  private var approved = false
  private var visible = false
  private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) {
      approved = true
      startIfVisible()
    } else finish()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!ScreenAssistant.accepts(token) || savedInstanceState != null) { finish(); return }
    AlertDialog.Builder(this)
      .setTitle("Bật micro cho trợ lý màn hình?")
      .setMessage("Âm thanh từ micro sẽ được gửi đến Google cùng hình ảnh màn hình, kể cả khi chuyển ứng dụng. Dùng thông báo hoặc công tắc micro để ngừng thu.")
      .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
      .setOnCancelListener { finish() }
      .setPositiveButton("Bật micro") { _, _ ->
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
          approved = true
          startIfVisible()
        } else permission.launch(Manifest.permission.RECORD_AUDIO)
      }.show()
  }

  override fun onResume() {
    super.onResume()
    visible = true
    startIfVisible()
  }

  override fun onPause() {
    visible = false
    super.onPause()
  }

  private fun startIfVisible() {
    if (!visible || !approved || dispatched || isFinishing) return
    if (ScreenAssistant.accepts(token)) {
      try {
        startForegroundService(Intent(this, ScreenMicrophoneService::class.java).putExtra("token", token))
        dispatched = true
      } catch (_: RuntimeException) { ScreenAssistant.micUnavailable(token) }
    }
    finish()
  }

  override fun onDestroy() {
    if (!dispatched) ScreenAssistant.micUnavailable(token)
    super.onDestroy()
  }
}

class ScreenMicrophoneService : Service() {
  private var current = 0
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val token = intent?.getIntExtra("token", 0) ?: 0
    if (intent?.action == "mute") {
      if (ScreenAssistant.accepts(token)) ScreenAssistant.changeMic(false)
      if (!ScreenAssistant.accepts(current)) stopSelf(startId)
      return START_NOT_STICKY
    }
    if (!ScreenAssistant.accepts(token)) {
      if (!ScreenAssistant.accepts(current)) stopSelf(startId)
      return START_NOT_STICKY
    }
    current = token
    try {
      val channel = "screen_description_microphone"
      val manager = getSystemService(NotificationManager::class.java) ?: error("Notification service unavailable")
      manager.createNotificationChannel(NotificationChannel(channel, "Micro trợ lý màn hình", NotificationManager.IMPORTANCE_LOW))
      val mute = PendingIntent.getService(this, token, Intent(this, ScreenMicrophoneService::class.java)
        .setAction("mute").putExtra("token", token), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      val notice = Notification.Builder(this, channel)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle("Trợ lý màn hình đang dùng micro")
        .setContentText("Chạm để tắt micro")
        .setOngoing(true)
        .setContentIntent(mute)
        .addAction(Notification.Action.Builder(android.R.drawable.ic_lock_silent_mode, "Tắt micro", mute).build())
        .build()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        startForeground(63751, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
      } else startForeground(63751, notice)
      ScreenAssistant.micReady(token)
    } catch (_: RuntimeException) {
      ScreenAssistant.micUnavailable(token)
      stopSelf(startId)
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    ScreenAssistant.micUnavailable(current)
    super.onDestroy()
  }
}
