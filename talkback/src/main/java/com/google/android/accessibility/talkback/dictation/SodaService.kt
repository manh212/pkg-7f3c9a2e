package com.google.android.accessibility.talkback.dictation

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.app.Service
import android.content.Intent
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

class SodaService : Service() {
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "soda-recognizer") }
  @Volatile private var cachedFeature: OfflineSodaPlugin? = null

  private fun getFeature(): OfflineSodaPlugin? {
    cachedFeature?.let { return it }
    return FeaturePlugins.newEngine(
      this, FeaturePlugins.DICTATION, FeaturePlugins.SODA_CLASS, OfflineSodaPlugin::class.java,
      arrayOf(File::class.java), cacheDir,
    )?.also { cachedFeature = it }
  }

  private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
    if (message.what == RECOGNIZE) {
      val reply = message.replyTo
      val audio = message.data.getParcelable<ParcelFileDescriptor>(AUDIO)
      val id = message.arg1
      if (reply != null && audio != null) worker.execute { recognize(id, audio, reply) }
      else audio?.close()
    }
    true
  })

  override fun onBind(intent: Intent): IBinder = messenger.binder

  override fun onDestroy() {
    worker.shutdownNow()
    runCatching { cachedFeature?.close() }
    cachedFeature = null
    super.onDestroy()
    Process.killProcess(Process.myPid())
  }

  private fun recognize(id: Int, audio: ParcelFileDescriptor, reply: Messenger) {
    try {
      check(MeridianReaderGate.isEnabled(this)) { "Nhập giọng nói đang tắt." }
      val models = SodaModels.get(this)
      check(models.isEngineInstalled()) { "SODA data unavailable" }
      val plugin = checkNotNull(getFeature()) { "Offline dictation package unavailable" }
      val punctuate = models.isPunctuationInstalled()
      val files = SodaEngineFiles(
        models.library, SodaModels.LIBRARY_HASH, models.languagePack,
        models.punctuationModel.takeIf { punctuate }, models.punctuationVocab.takeIf { punctuate },
        AudioCapture.MAX_SECONDS,
      )
      plugin.recognize(files, id, audio, reply)
    } catch (error: Exception) {
      runCatching { audio.close() }
      Log.w("SodaService", "Unable to start offline dictation", error)
      runCatching {
        reply.send(Message.obtain(null, RESULT).apply {
          arg1 = id
          data = Bundle().apply {
            putString(ERROR, error.message)
            putString(STAGE_NAME, "load")
          }
        })
      }
    }
  }

  companion object {
    const val RECOGNIZE = 1
    const val RESULT = 2
    const val STAGE = 3
    const val AUDIO = "audio"
    const val TEXT = "text"
    const val ERROR = "error"
    const val STAGE_NAME = "stage"
  }
}
