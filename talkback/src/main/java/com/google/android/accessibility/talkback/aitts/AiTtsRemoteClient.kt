package com.google.android.accessibility.talkback.aitts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import vn.nghetruyen.app.audio.localtts.DefaultVoicePack
import vn.nghetruyen.app.audio.localtts.FrameWindow
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge

internal class AiTtsRemoteClient(private val app: Context) {
  private val bindLock = Any()
  private val nextToken = AtomicLong(1L)
  @Volatile private var serviceBinder: IBinder? = null
  @Volatile private var binding = false
  @Volatile private var bindLatch: CountDownLatch? = null
  @Volatile private var useInProcessFallback = false
  @Volatile private var fallbackSynth: AiTtsSynthesizer? = null
  private val fallbackLock = ReentrantLock()
  @Volatile private var activeDeathRecipient: IBinder.DeathRecipient? = null

  private val connection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
      if (service == null) {
        synchronized(bindLock) {
          binding = false
          bindLatch?.countDown()
          bindLatch = null
        }
        return
      }
      val death = IBinder.DeathRecipient {
        synchronized(bindLock) {
          if (serviceBinder === service) {
            serviceBinder = null
            binding = false
            activeDeathRecipient = null
          }
        }
      }
      runCatching { service.linkToDeath(death, 0) }
      synchronized(bindLock) {
        serviceBinder = service
        activeDeathRecipient = death
        binding = false
        bindLatch?.countDown()
        bindLatch = null
      }
    }

    override fun onServiceDisconnected(name: ComponentName?) {
      synchronized(bindLock) {
        serviceBinder = null
        activeDeathRecipient = null
        binding = false
        bindLatch?.countDown()
        bindLatch = null
      }
    }

    override fun onBindingDied(name: ComponentName?) {
      onServiceDisconnected(name)
    }

    override fun onNullBinding(name: ComponentName?) {
      synchronized(bindLock) {
        serviceBinder = null
        activeDeathRecipient = null
        binding = false
        useInProcessFallback = true
        bindLatch?.countDown()
        bindLatch = null
      }
    }
  }

  private fun localSynth(): AiTtsSynthesizer =
    fallbackSynth ?: synchronized(this) {
      fallbackSynth ?: AiTtsSynthesizer(app).also { fallbackSynth = it }
    }

  private fun ensureBound(): IBinder? {
    if (useInProcessFallback) return null
    serviceBinder?.takeIf { it.isBinderAlive }?.let { return it }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      startBindIfNeeded()
      return serviceBinder?.takeIf { it.isBinderAlive }
    }
    val latch = startBindIfNeeded() ?: return null
    runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
    return serviceBinder?.takeIf { it.isBinderAlive }
  }

  private fun startBindIfNeeded(): CountDownLatch? {
    synchronized(bindLock) {
      serviceBinder?.takeIf { it.isBinderAlive }?.let { return null }
      if (binding && bindLatch != null) return bindLatch
      val latch = CountDownLatch(1)
      bindLatch = latch
      binding = true
      val intent = Intent(app, AiTtsService::class.java)
      val started = runCatching {
        app.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
      }.getOrDefault(false)
      if (!started) {
        binding = false
        bindLatch = null
        useInProcessFallback = true
        latch.countDown()
        return null
      }
      return latch
    }
  }

  fun prepareText(text: String, model: LocalTtsModel, allowReuseLoaded: Boolean = false): String? {
    val binder = ensureBound()
    if (binder != null) {
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      return try {
        data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
        data.writeString(text)
        data.writeString(model.id)
        data.writeInt(if (allowReuseLoaded) 1 else 0)
        binder.transact(AiTtsService.TRANSACT_PREPARE_TEXT, data, reply, 0)
        reply.readException()
        reply.readString()
      } catch (e: RemoteException) {
        LogUtils.w(TAG, e, "AI TTS prepareText remote error")
        handleRemoteFailure(binder)
        null
      } finally {
        data.recycle()
        reply.recycle()
      }
    }
    if (!useInProcessFallback) return null
    val synth = localSynth()
    fallbackLock.lock()
    return try {
      synth.prepareText(text, model, null)
    } finally {
      fallbackLock.unlock()
    }
  }

  fun synthesizeClip(
    text: String,
    voiceId: String,
    model: LocalTtsModel,
    allowReuseLoaded: Boolean,
    streamRate: Float?,
    onStreamPcm: ((ShortArray) -> Unit)?,
    isActive: () -> Boolean,
  ): ReaderAudioCache.Clip? {
    if (!isActive()) return null
    val binder = ensureBound()
    if (binder != null) {
      val token = nextToken.getAndIncrement()
      val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
      val readFd = pipe[0]
      val writeFd = pipe[1]
      val cancelled = AtomicBoolean(false)
      val cancelWatcher = Thread({
        while (!cancelled.get()) {
          if (!isActive()) {
            sendCancel(binder, token)
            runCatching { readFd.close() }
            return@Thread
          }
          try {
            Thread.sleep(20L)
          } catch (_: InterruptedException) {
            return@Thread
          }
        }
      }, "aitts-cancel").apply { isDaemon = true }

      val sent = runCatching {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
          data.writeLong(token)
          data.writeString(text)
          data.writeString(voiceId)
          data.writeString(model.id)
          data.writeInt(if (allowReuseLoaded) 1 else 0)
          data.writeInt(if (streamRate != null && onStreamPcm != null) 1 else 0)
          data.writeFloat(streamRate ?: 1f)
          writeFd.writeToParcel(data, ParcelFileDescriptor.PARCELABLE_WRITE_RETURN_VALUE)
          binder.transact(AiTtsService.TRANSACT_SYNTHESIZE_CLIP, data, reply, 0)
          reply.readException()
          true
        } finally {
          data.recycle()
          reply.recycle()
        }
      }.onFailure {
        LogUtils.w(TAG, it, "AI TTS synthesizeClip dispatch failed")
        if (it is RemoteException) handleRemoteFailure(binder)
      }.getOrDefault(false)

      runCatching { writeFd.close() }
      if (!sent) {
        runCatching { readFd.close() }
        return null
      }

      cancelWatcher.start()
      val streamedParts = ArrayList<ShortArray>()
      var totalStreamed = 0
      try {
        ParcelFileDescriptor.AutoCloseInputStream(readFd).use { rawIn ->
          val input = DataInputStream(BufferedInputStream(rawIn, 16384))
          while (isActive()) {
            val frameType = input.read()
            if (frameType < 0) return null
            when (frameType) {
              AiTtsService.FRAME_STREAM_PCM -> {
                val count = input.readInt()
                if (count < 0 || count > MAX_FRAME_SHORTS) return null
                val pcm = readShortArrayLe(input, count)
                streamedParts.add(pcm)
                totalStreamed += pcm.size
                onStreamPcm?.invoke(pcm)
              }
              AiTtsService.FRAME_CLIP_DONE -> {
                val leading = input.readInt()
                val trailing = input.readInt()
                val backend = AiTtsService.backendFromOrdinal(input.readUnsignedByte())
                val remaining = input.readInt()
                if (remaining < 0 || remaining > MAX_CLIP_SHORTS) return null
                val tail = if (remaining > 0) readShortArrayLe(input, remaining) else ShortArray(0)
                val full = ShortArray(totalStreamed + tail.size)
                var pos = 0
                for (part in streamedParts) {
                  part.copyInto(full, pos)
                  pos += part.size
                }
                if (tail.isNotEmpty()) tail.copyInto(full, pos)
                return ReaderAudioCache.Clip(full, leading, trailing, backend)
              }
              AiTtsService.FRAME_CANCELLED, AiTtsService.FRAME_ERROR -> return null
              else -> return null
            }
          }
          sendCancel(binder, token)
          return null
        }
      } catch (_: Exception) {
        if (isActive()) sendCancel(binder, token)
        return null
      } finally {
        cancelled.set(true)
        cancelWatcher.interrupt()
      }
    }
    if (!useInProcessFallback) return null
    val synth = localSynth()
    val streamedPcm = if (streamRate != null && onStreamPcm != null) ArrayList<ShortArray>() else null
    val clarity = if (streamRate != null && onStreamPcm != null) synth.clarity(voiceId) else null
    val window = if (streamRate != null && onStreamPcm != null && clarity != null && streamedPcm != null) {
      FrameWindow(streamRate) { samples ->
        if (isActive()) {
          val pcm = clarity.toPcm16(samples)
          if (pcm.isNotEmpty()) {
            streamedPcm.add(pcm)
            onStreamPcm(pcm)
          }
        }
      }
    } else null
    fallbackLock.lock()
    return try {
      synth.useVoice(model, voiceId).use {
        synth.synthesizeClip(
          chunk = text,
          voiceId = voiceId,
          model = model,
          trace = null,
          session = null,
          stream = window,
          streamedPcm = streamedPcm,
          streamClarity = clarity,
          isActive = isActive,
        )
      }
    } finally {
      fallbackLock.unlock()
    }
  }

  fun synthesizeToWavFile(
    text: String,
    voiceId: String,
    quality: Int,
    outFile: File,
    isActive: () -> Boolean,
  ): Boolean {
    val binder = ensureBound()
    if (binder != null) {
      val token = nextToken.getAndIncrement()
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      val watcherDone = AtomicBoolean(false)
      val watcher = Thread({
        while (!watcherDone.get()) {
          if (!isActive()) {
            sendCancel(binder, token)
            return@Thread
          }
          try {
            Thread.sleep(50L)
          } catch (_: InterruptedException) {
            return@Thread
          }
        }
      }, "aitts-wav-cancel").apply { isDaemon = true }
      watcher.start()
      return try {
        data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
        data.writeLong(token)
        data.writeString(text)
        data.writeString(voiceId)
        data.writeInt(quality)
        data.writeString(outFile.absolutePath)
        binder.transact(AiTtsService.TRANSACT_SYNTHESIZE_WAV, data, reply, 0)
        reply.readException()
        reply.readInt() != 0
      } catch (e: RemoteException) {
        LogUtils.w(TAG, e, "AI TTS synthesizeWav remote error")
        handleRemoteFailure(binder)
        false
      } finally {
        watcherDone.set(true)
        watcher.interrupt()
        data.recycle()
        reply.recycle()
      }
    }
    if (!useInProcessFallback) return false
    val synth = localSynth()
    fallbackLock.lock()
    return try {
      val loadedId = synth.loadedModelKey()?.first
      val model = AiTtsService.resolveWavModel(app, quality, loadedId) ?: return false
      val resolvedVoice = AiVoiceRegistry.resolveVoiceId(app, voiceId.ifBlank { null })
      synth.useVoice(model, resolvedVoice).use {
        if (!isActive()) return false
        val prepared = synth.prepareText(text, model, null)
        val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(prepared)
        val pcmParts = ArrayList<ShortArray>(pieces.size * 2)
        var totalSamples = 0
        var previousTail = 0
        for (i in pieces.indices) {
          val clip = synth.synthesizeClip(
            chunk = pieces[i].text,
            voiceId = resolvedVoice,
            model = model,
            trace = null,
            isActive = isActive,
          ) ?: return false
          if (clip.pcm.isNotEmpty()) {
            if (pcmParts.isNotEmpty()) {
              val padSamples = AiTtsSynthesizer.SAMPLE_RATE * pieces[i - 1].pauseMillis / 1000 - previousTail - clip.leading
              if (padSamples > 0) {
                pcmParts.add(ShortArray(padSamples))
                totalSamples += padSamples
              }
            }
            previousTail = clip.trailing
            pcmParts.add(clip.pcm)
            totalSamples += clip.pcm.size
          }
        }
        if (totalSamples <= 0 || !isActive()) return false
        writeAiWav16Mono(outFile, pcmParts, totalSamples, AiTtsSynthesizer.SAMPLE_RATE)
        true
      }
    } catch (e: Throwable) {
      LogUtils.e(TAG, e, "In-process synthesizeWav failed")
      false
    } finally {
      fallbackLock.unlock()
    }
  }

  fun prewarm(model: LocalTtsModel, voiceId: String) {
    val binder = ensureBound()
    if (binder != null) {
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      try {
        data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
        data.writeLong(nextToken.getAndIncrement())
        data.writeString(model.id)
        data.writeString(voiceId)
        binder.transact(AiTtsService.TRANSACT_PREWARM, data, reply, 0)
        reply.readException()
      } catch (e: RemoteException) {
        handleRemoteFailure(binder)
      } finally {
        data.recycle()
        reply.recycle()
      }
      return
    }
    if (!useInProcessFallback) return
    val synth = localSynth()
    fallbackLock.lock()
    try {
      synth.useVoice(model, voiceId).use {
        synth.prewarm(model, voiceId, null) { true }
      }
    } finally {
      fallbackLock.unlock()
    }
  }

  fun prepareClone(model: LocalTtsModel, voiceId: String, isActive: () -> Boolean) {
    val binder = ensureBound()
    if (binder != null) {
      val token = nextToken.getAndIncrement()
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      val done = AtomicBoolean(false)
      val watcher = Thread({
        while (!done.get()) {
          if (!isActive()) {
            sendCancel(binder, token)
            return@Thread
          }
          try {
            Thread.sleep(50L)
          } catch (_: InterruptedException) {
            return@Thread
          }
        }
      }, "aitts-clone-cancel").apply { isDaemon = true }
      watcher.start()
      try {
        data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
        data.writeLong(token)
        data.writeString(model.id)
        data.writeString(voiceId)
        binder.transact(AiTtsService.TRANSACT_PREPARE_CLONE, data, reply, 0)
        reply.readException()
        check(reply.readInt() != 0) { "Không chuẩn bị được mẫu giọng." }
      } finally {
        done.set(true)
        watcher.interrupt()
        data.recycle()
        reply.recycle()
      }
      return
    }
    check(useInProcessFallback) { "Dịch vụ giọng nói AI chưa sẵn sàng." }
    localSynth().prepareClone(model, voiceId, isActive)
  }

  fun forgetVoice(voiceId: String) {
    DefaultVoicePack.clearCache()
    fallbackSynth?.forgetVoice(voiceId)
    val binder = serviceBinder?.takeIf { it.isBinderAlive } ?: return
    val data = Parcel.obtain()
    try {
      data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
      data.writeString(voiceId)
      binder.transact(AiTtsService.TRANSACT_FORGET_VOICE, data, null, IBinder.FLAG_ONEWAY)
    } catch (_: RemoteException) {
      handleRemoteFailure(binder)
    } finally {
      data.recycle()
    }
  }

  fun trimMemory(includeRuntime: Boolean) {
    if (includeRuntime) fallbackSynth?.close() else fallbackSynth?.trimCache()
    val binder = serviceBinder?.takeIf { it.isBinderAlive } ?: return
    val data = Parcel.obtain()
    try {
      data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
      data.writeInt(if (includeRuntime) 1 else 0)
      binder.transact(AiTtsService.TRANSACT_TRIM_MEMORY, data, null, IBinder.FLAG_ONEWAY)
    } catch (_: RemoteException) {
      handleRemoteFailure(binder)
    } finally {
      data.recycle()
    }
  }

  fun release() {
    fallbackSynth?.close()
    val binder = serviceBinder?.takeIf { it.isBinderAlive } ?: return
    val data = Parcel.obtain()
    try {
      data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
      binder.transact(AiTtsService.TRANSACT_RELEASE, data, null, IBinder.FLAG_ONEWAY)
    } catch (_: RemoteException) {
      handleRemoteFailure(binder)
    } finally {
      data.recycle()
    }
  }

  fun status(): String {
    val binder = serviceBinder?.takeIf { it.isBinderAlive }
    if (binder != null) {
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      return try {
        data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
        binder.transact(AiTtsService.TRANSACT_STATUS, data, reply, 0)
        reply.readException()
        "remote:" + (reply.readString() ?: "unknown")
      } catch (_: RemoteException) {
        handleRemoteFailure(binder)
        "disconnected"
      } finally {
        data.recycle()
        reply.recycle()
      }
    }
    return fallbackSynth?.status() ?: "unloaded"
  }

  private fun sendCancel(binder: IBinder, token: Long) {
    val data = Parcel.obtain()
    try {
      data.writeInterfaceToken(AiTtsService.DESCRIPTOR)
      data.writeLong(token)
      binder.transact(AiTtsService.TRANSACT_CANCEL, data, null, IBinder.FLAG_ONEWAY)
    } catch (_: RemoteException) {
      handleRemoteFailure(binder)
    } finally {
      data.recycle()
    }
  }

  private fun handleRemoteFailure(failed: IBinder) {
    synchronized(bindLock) {
      if (serviceBinder === failed) {
        activeDeathRecipient?.let { runCatching { failed.unlinkToDeath(it, 0) } }
        activeDeathRecipient = null
        serviceBinder = null
      }
    }
  }

  private fun readShortArrayLe(input: DataInputStream, count: Int): ShortArray {
    val bytes = ByteArray(count * 2)
    input.readFully(bytes)
    val out = ShortArray(count)
    for (i in 0 until count) {
      val lo = bytes[i * 2].toInt() and 0xFF
      val hi = bytes[i * 2 + 1].toInt()
      out[i] = ((hi shl 8) or lo).toShort()
    }
    return out
  }

  companion object {
    private const val TAG = "AiTtsRemoteClient"
    private const val BIND_TIMEOUT_MS = 3_000L
    private const val MAX_FRAME_SHORTS = 48_000 * 10
    private const val MAX_CLIP_SHORTS = 48_000 * 60
  }
}
