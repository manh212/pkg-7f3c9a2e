package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Synthesizes modern, dynamic, harmonic earcons for Meridian Assistant and its AI states
 * (wake, listening, action execution, AI wake, AI thinking pulse, AI step, success, error, cancel).
 */
object AssistantSoundEffects {

  enum class Sound {
    WAKE_WARM,
    WAKE_QUICK,
    LISTEN_START,
    ACTION_EXEC,
    SUCCESS,
    ERROR,
    CANCEL,
    AI_WAKE,
    AI_THINKING_PULSE,
    AI_STEP,
    AI_DONE,
    AI_ERROR,
  }

  private const val SAMPLE_RATE = 24_000
  private const val AI_PULSE_INTERVAL_MS = 3_600L

  private val executor =
    Executors.newSingleThreadExecutor { Thread(it, "assistant-sfx").apply { isDaemon = true } }
  private val mainHandler = Handler(Looper.getMainLooper())
  private val cache = HashMap<Sound, ShortArray>()
  private val thinkingPulseActive = AtomicBoolean(false)
  @Volatile private var pulseContext: Context? = null

  private val pulseRunnable =
    object : Runnable {
      override fun run() {
        if (!thinkingPulseActive.get()) return
        val ctx = pulseContext ?: return
        play(ctx, Sound.AI_THINKING_PULSE)
        if (thinkingPulseActive.get()) {
          mainHandler.postDelayed(this, AI_PULSE_INTERVAL_MS)
        }
      }
    }

  @JvmStatic
  fun play(context: Context, sound: Sound) {
    val appCtx = context.applicationContext
    if (isInActiveCall(appCtx)) return
    executor.execute {
      runCatching {
        val pcm = synchronized(cache) { cache.getOrPut(sound) { synthesize(sound) } }
        playPcm(pcm)
      }
    }
  }

  @JvmStatic
  fun startAiThinkingPulse(context: Context) {
    pulseContext = context.applicationContext
    if (thinkingPulseActive.compareAndSet(false, true)) {
      mainHandler.removeCallbacks(pulseRunnable)
      mainHandler.postDelayed(pulseRunnable, AI_PULSE_INTERVAL_MS)
    }
  }

  @JvmStatic
  fun stopAiThinkingPulse() {
    thinkingPulseActive.set(false)
    mainHandler.removeCallbacks(pulseRunnable)
  }

  private fun isInActiveCall(context: Context): Boolean {
    val am = context.getSystemService(AudioManager::class.java) ?: return false
    return am.mode == AudioManager.MODE_IN_CALL ||
      am.mode == AudioManager.MODE_IN_COMMUNICATION ||
      am.mode == AudioManager.MODE_RINGTONE
  }

  private fun playPcm(pcm: ShortArray) {
    if (pcm.isEmpty()) return
    val minBuf =
      AudioTrack.getMinBufferSize(
        SAMPLE_RATE,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    val bufferBytes = maxOf(minBuf, pcm.size * 2)
    val attrs =
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    val format =
      AudioFormat.Builder()
        .setSampleRate(SAMPLE_RATE)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    val builder =
      AudioTrack.Builder()
        .setAudioAttributes(attrs)
        .setAudioFormat(format)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(bufferBytes)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
    }
    val track = builder.build()
    try {
      if (track.state != AudioTrack.STATE_INITIALIZED) return
      track.write(pcm, 0, pcm.size)
      track.play()
      val durationMs = (pcm.size * 1000L / SAMPLE_RATE) + 35L
      Thread.sleep(durationMs)
    } finally {
      runCatching { track.stop() }
      runCatching { track.release() }
    }
  }

  private data class Note(
    val startMs: Int,
    val durMs: Int,
    val freqHz: Double,
    val amp: Double,
    val shimmer: Double = 0.28,
  )

  private fun synthesize(sound: Sound): ShortArray =
    when (sound) {
      // Warm modern ascending major-9th bell arpeggio (C5 - E5 - G5 - D6)
      Sound.WAKE_WARM ->
        renderNotes(
          totalMs = 340,
          notes = listOf(
            Note(0, 180, 523.25, 0.30, 0.30),
            Note(55, 190, 659.25, 0.30, 0.30),
            Note(110, 200, 783.99, 0.32, 0.32),
            Note(165, 175, 1174.66, 0.24, 0.35),
          ),
        )
      // Snappy, energetic 2-note chime for rapid reuse within 5 minutes (G5 - C6)
      Sound.WAKE_QUICK ->
        renderNotes(
          totalMs = 190,
          notes = listOf(
            Note(0, 110, 783.99, 0.28, 0.25),
            Note(60, 130, 1046.50, 0.30, 0.30),
          ),
        )
      // Crisp bright mic-open pop (E5 - A5) right before recording starts
      Sound.LISTEN_START ->
        renderNotes(
          totalMs = 165,
          notes = listOf(
            Note(0, 85, 659.25, 0.26, 0.22),
            Note(55, 110, 880.00, 0.32, 0.28),
          ),
        )
      // Quick dynamic forward blip for clicks/opens (A5 - C#6)
      Sound.ACTION_EXEC ->
        renderNotes(
          totalMs = 140,
          notes = listOf(
            Note(0, 70, 880.00, 0.20, 0.20),
            Note(45, 95, 1108.73, 0.22, 0.25),
          ),
        )
      // Bright, warm resolving success chord (C5 - E5 - G5 - C6)
      Sound.SUCCESS ->
        renderNotes(
          totalMs = 300,
          notes = listOf(
            Note(0, 150, 523.25, 0.24, 0.25),
            Note(50, 170, 659.25, 0.25, 0.25),
            Note(100, 200, 1046.50, 0.28, 0.32),
          ),
        )
      // Soft, non-jarring descending tone for errors / not found (E5 - C#5)
      Sound.ERROR ->
        renderNotes(
          totalMs = 260,
          notes = listOf(
            Note(0, 120, 659.25, 0.25, 0.15),
            Note(105, 155, 554.37, 0.24, 0.12),
          ),
        )
      // Gentle downward fade for cancel (G5 - D5)
      Sound.CANCEL ->
        renderNotes(
          totalMs = 180,
          notes = listOf(
            Note(0, 90, 783.99, 0.20, 0.15),
            Note(70, 110, 587.33, 0.18, 0.12),
          ),
        )
      // Futuristic crystalline AI wake shimmer (D5 - A5 - E6 - F#6)
      Sound.AI_WAKE ->
        renderNotes(
          totalMs = 380,
          notes = listOf(
            Note(0, 200, 587.33, 0.26, 0.42),
            Note(65, 220, 880.00, 0.28, 0.45),
            Note(130, 230, 1318.51, 0.24, 0.45),
            Note(185, 195, 1479.98, 0.18, 0.40),
          ),
        )
      // Subtle ambient AI thinking shimmer pulse (soft resonant fifth chord)
      Sound.AI_THINKING_PULSE ->
        renderNotes(
          totalMs = 360,
          notes = listOf(
            Note(0, 320, 440.00, 0.11, 0.35),
            Note(25, 310, 659.25, 0.10, 0.38),
            Note(55, 290, 987.77, 0.08, 0.40),
          ),
        )
      // Energetic crisp AI step execution arpeggio (F#5 - B5)
      Sound.AI_STEP ->
        renderNotes(
          totalMs = 160,
          notes = listOf(
            Note(0, 80, 739.99, 0.22, 0.35),
            Note(50, 110, 987.77, 0.25, 0.38),
          ),
        )
      // Lush modern resolving AI completion chord (D5 - F#5 - A5 - D6)
      Sound.AI_DONE ->
        renderNotes(
          totalMs = 390,
          notes = listOf(
            Note(0, 220, 587.33, 0.24, 0.35),
            Note(55, 240, 739.99, 0.24, 0.35),
            Note(110, 260, 880.00, 0.26, 0.38),
            Note(165, 225, 1174.66, 0.26, 0.40),
          ),
        )
      // Soft AI double-descending error chime (A4 - F4 - D4)
      Sound.AI_ERROR ->
        renderNotes(
          totalMs = 320,
          notes = listOf(
            Note(0, 110, 440.00, 0.24, 0.18),
            Note(95, 110, 349.23, 0.24, 0.15),
            Note(190, 130, 293.66, 0.22, 0.12),
          ),
        )
    }

  private fun renderNotes(totalMs: Int, notes: List<Note>): ShortArray {
    val totalSamples = (SAMPLE_RATE * totalMs) / 1000
    val mix = DoubleArray(totalSamples)
    for (note in notes) {
      val startIdx = (SAMPLE_RATE * note.startMs) / 1000
      val len = (SAMPLE_RATE * note.durMs) / 1000
      val attackSamples = maxOf(1, (SAMPLE_RATE * 12) / 1000)
      for (i in 0 until len) {
        val idx = startIdx + i
        if (idx >= totalSamples) break
        val t = i.toDouble() / SAMPLE_RATE
        val progress = i.toDouble() / len.coerceAtLeast(1)
        val env =
          if (i < attackSamples) {
            i.toDouble() / attackSamples
          } else {
            exp(-4.2 * (progress - (attackSamples.toDouble() / len)))
          }
        val fundamental = sin(2.0 * PI * note.freqHz * t)
        val harmonic2 = sin(2.0 * PI * note.freqHz * 2.0 * t) * note.shimmer
        val harmonic3 = sin(2.0 * PI * note.freqHz * 3.0 * t) * (note.shimmer * 0.35)
        mix[idx] += (fundamental + harmonic2 + harmonic3) * note.amp * env
      }
    }
    val out = ShortArray(totalSamples)
    for (i in 0 until totalSamples) {
      val clamped = mix[i].coerceIn(-0.92, 0.92)
      out[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
    }
    return out
  }
}
