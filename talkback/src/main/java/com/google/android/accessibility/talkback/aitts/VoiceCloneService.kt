package com.google.android.accessibility.talkback.aitts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class VoiceCloneService : Service() {
  internal sealed class State {
    object Idle : State()
    data class Running(val sampleUri: Uri, val progress: Int) : State()
    data class Completed(val sampleUri: Uri, val winners: List<CloneOptimizer.Winner>) : State()
    data class Failed(val sampleUri: Uri, val message: String) : State()
    object Cancelled : State()
  }

  private var wakeLock: PowerManager.WakeLock? = null

  override fun onCreate() {
    super.onCreate()
    createChannels(this)
    val initialProgress = (state as? State.Running)?.progress ?: 0
    val started =
      runCatching {
        ServiceCompat.startForeground(
          this,
          NOTIFICATION_ID,
          buildProgressNotification(this, initialProgress),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
      }.isSuccess
    if (!started) {
      stopSelf()
    }
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    cancel(this)
    stopSelf(startId)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_CANCEL) {
      cancelled.set(true)
      val previous = state
      if (previous is State.Running) {
        updateState(State.Cancelled)
      }
      releaseWakeLock()
      stopForegroundCompat()
      stopSelf()
      return START_NOT_STICKY
    }

    val uriText = intent?.getStringExtra(EXTRA_SAMPLE_URI)
    val duration = intent?.getDoubleExtra(EXTRA_DURATION, -1.0) ?: -1.0
    val jobId = intent?.getLongExtra(EXTRA_RUN_ID, -1L) ?: -1L
    if (uriText.isNullOrBlank() || duration <= 0.0 || jobId != runId.get()) {
      if (state !is State.Running) {
        stopForegroundCompat()
        stopSelf()
      }
      return START_NOT_STICKY
    }

    val sampleUri = Uri.parse(uriText)
    acquireWakeLock()
    updateProgressNotification(0)
    launchWorker(applicationContext, sampleUri, duration, jobId) {
      releaseWakeLock()
      stopForegroundCompat()
      stopSelf()
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    releaseWakeLock()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun acquireWakeLock() {
    releaseWakeLock()
    val pm = getSystemService(PowerManager::class.java) ?: return
    val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
    lock.setReferenceCounted(false)
    runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    wakeLock = lock
  }

  private fun releaseWakeLock() {
    val lock = wakeLock ?: return
    wakeLock = null
    runCatching { if (lock.isHeld) lock.release() }
  }

  private fun stopForegroundCompat() {
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
  }

  private fun updateProgressNotification(percent: Int) {
    val nm = getSystemService(NotificationManager::class.java) ?: return
    nm.notify(NOTIFICATION_ID, buildProgressNotification(this, percent))
  }

  companion object {
    private const val CHANNEL_PROGRESS_ID = "meridian_voice_clone_progress"
    private const val CHANNEL_DONE_ID = "meridian_voice_clone_done"
    private const val NOTIFICATION_ID = 49105
    private const val NOTIFICATION_DONE_ID = 49106
    private const val ACTION_CANCEL = "com.google.android.accessibility.talkback.aitts.VOICE_CLONE_CANCEL"
    private const val EXTRA_SAMPLE_URI = "sample_uri"
    private const val EXTRA_DURATION = "duration"
    private const val EXTRA_RUN_ID = "run_id"
    private const val WAKE_LOCK_TAG = "Meridian:VoiceClone"
    private const val WAKE_LOCK_TIMEOUT_MS = 20L * 60L * 1000L
    private const val NOTIFY_MIN_INTERVAL_MS = 250L

    @Volatile internal var state: State = State.Idle
      private set

    private val listeners = CopyOnWriteArraySet<(State) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelled = AtomicBoolean(false)
    private val runId = AtomicLong(0L)

    internal fun isRunning(): Boolean = state is State.Running

    internal fun addListener(listener: (State) -> Unit) {
      listeners.add(listener)
    }

    internal fun removeListener(listener: (State) -> Unit) {
      listeners.remove(listener)
    }

    internal fun start(context: Context, sampleUri: Uri, duration: Double) {
      val app = context.applicationContext
      clearDoneNotification(app)
      val previous = state
      if (previous is State.Completed) {
        previous.winners.forEach { AiVoiceCloner.discardDraft(app, it.draftId) }
        if (previous.sampleUri != sampleUri) {
          AiVoiceCloner.deleteSample(previous.sampleUri)
        }
      }
      val jobId = runId.incrementAndGet()
      cancelled.set(false)
      updateState(State.Running(sampleUri, 0))
      val intent =
        Intent(app, VoiceCloneService::class.java)
          .putExtra(EXTRA_SAMPLE_URI, sampleUri.toString())
          .putExtra(EXTRA_DURATION, duration)
          .putExtra(EXTRA_RUN_ID, jobId)
      val started = runCatching { ContextCompat.startForegroundService(app, intent) }.isSuccess
      if (!started) {
        launchWorker(app, sampleUri, duration, jobId) {}
      }
    }

    internal fun cancel(context: Context) {
      val app = context.applicationContext
      cancelled.set(true)
      clearDoneNotification(app)
      if (state is State.Running) {
        updateState(State.Cancelled)
      }
      runCatching {
        app.startService(Intent(app, VoiceCloneService::class.java).setAction(ACTION_CANCEL))
      }
    }

    internal fun consumeResult(context: Context) {
      clearDoneNotification(context.applicationContext)
      if (state !is State.Running) {
        state = State.Idle
      }
    }

    private fun updateState(newState: State) {
      state = newState
      mainHandler.post {
        for (listener in listeners) {
          listener(newState)
        }
      }
    }

    private fun launchWorker(
      app: Context,
      sampleUri: Uri,
      duration: Double,
      jobId: Long,
      onFinished: () -> Unit,
    ) {
      Thread(
        {
          var result: List<CloneOptimizer.Winner> = emptyList()
          var failure: String? = null
          try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            var last = -1
            var lastNotifyAt = 0L
            result =
              CloneOptimizer.run(
                app,
                sampleUri,
                duration,
                active = { !cancelled.get() && runId.get() == jobId },
                progress = { percent ->
                  val clamped = percent.coerceIn(0, 100)
                  if (clamped > last && !cancelled.get() && runId.get() == jobId) {
                    last = clamped
                    updateState(State.Running(sampleUri, clamped))
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastNotifyAt >= NOTIFY_MIN_INTERVAL_MS || clamped >= 99) {
                      lastNotifyAt = now
                      val nm = app.getSystemService(NotificationManager::class.java)
                      nm?.notify(NOTIFICATION_ID, buildProgressNotification(app, clamped))
                    }
                  }
                },
              )
          } catch (_: OutOfMemoryError) {
            failure = "Không đủ bộ nhớ. Hãy chọn tệp ngắn hơn."
          } catch (e: Exception) {
            if (!cancelled.get() && runId.get() == jobId) {
              failure =
                when {
                  !AiVoiceModels.isCloneReady(app) ->
                    "Dữ liệu nhân bản bị lỗi. Hãy chọn lại tệp để tải lại dữ liệu."
                  e is IllegalArgumentException ->
                    "Cần ít nhất 3 giây tiếng nói rõ. Hãy chọn mẫu khác."
                  e is CloneOptimizer.NoMatch ->
                    "Không có bản đọc nào đạt yêu cầu. Hãy chọn mẫu khác."
                  else ->
                    "Không thể kiểm tra giọng. Hãy kiểm tra dữ liệu tải xuống và thử lại."
                }
            }
          } finally {
            val isStale = runId.get() != jobId
            val isCancelled = cancelled.get()
            if (isStale || isCancelled) {
              result.forEach { AiVoiceCloner.discardDraft(app, it.draftId) }
              if (isCancelled && !isStale) {
                AiVoiceCloner.deleteSample(sampleUri)
                if (state !is State.Cancelled) {
                  updateState(State.Cancelled)
                }
              }
            } else if (result.isNotEmpty()) {
              updateState(State.Completed(sampleUri, result))
              if (listeners.isEmpty()) {
                postDoneNotification(
                  app,
                  "Đã nhân bản giọng nói xong",
                  "Chạm để nghe thử và lưu giọng",
                )
              }
            } else {
              val errorText = failure ?: "Không tạo được giọng nói."
              updateState(State.Failed(sampleUri, errorText))
              if (listeners.isEmpty()) {
                postDoneNotification(app, "Nhân bản giọng nói thất bại", errorText)
              }
            }
            onFinished()
          }
        },
        "ai-voice-clone-encode",
      ).start()
    }

    private fun openActivityIntent(context: Context): PendingIntent {
      val intent =
        Intent(context, AiVoiceCloneActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      return PendingIntent.getActivity(
        context,
        1,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    }

    private fun buildProgressNotification(context: Context, percent: Int): Notification {
      val clamped = percent.coerceIn(0, 100)
      val cancelIntent = Intent(context, VoiceCloneService::class.java).setAction(ACTION_CANCEL)
      val cancelPending =
        PendingIntent.getService(
          context,
          0,
          cancelIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      return NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("Đang nhân bản giọng nói")
        .setContentText("$clamped%")
        .setProgress(100, clamped, clamped <= 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openActivityIntent(context))
        .addAction(0, "Hủy bỏ", cancelPending)
        .build()
    }

    private fun postDoneNotification(context: Context, title: String, message: String) {
      createChannels(context)
      val nm = context.getSystemService(NotificationManager::class.java) ?: return
      val notification =
        NotificationCompat.Builder(context, CHANNEL_DONE_ID)
          .setSmallIcon(android.R.drawable.stat_sys_download_done)
          .setContentTitle(title)
          .setContentText(message)
          .setAutoCancel(true)
          .setContentIntent(openActivityIntent(context))
          .build()
      nm.notify(NOTIFICATION_DONE_ID, notification)
    }

    private fun clearDoneNotification(context: Context) {
      val nm = context.getSystemService(NotificationManager::class.java) ?: return
      nm.cancel(NOTIFICATION_DONE_ID)
    }

    private fun createChannels(context: Context) {
      val nm = context.getSystemService(NotificationManager::class.java) ?: return
      if (nm.getNotificationChannel(CHANNEL_PROGRESS_ID) == null) {
        nm.createNotificationChannel(
          NotificationChannel(
            CHANNEL_PROGRESS_ID,
            "Nhân bản giọng nói",
            NotificationManager.IMPORTANCE_LOW,
          )
        )
      }
      if (nm.getNotificationChannel(CHANNEL_DONE_ID) == null) {
        nm.createNotificationChannel(
          NotificationChannel(
            CHANNEL_DONE_ID,
            "Hoàn tất nhân bản giọng nói",
            NotificationManager.IMPORTANCE_DEFAULT,
          )
        )
      }
    }
  }
}
