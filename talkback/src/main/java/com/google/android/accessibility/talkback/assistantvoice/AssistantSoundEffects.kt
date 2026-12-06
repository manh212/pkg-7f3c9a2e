package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays pre-rendered modern harmonic OGG earcons for Meridian Assistant and its AI states
 * via SoundPool (zero-latency, stereo, respects soundback setting and active phone calls).
 */
object AssistantSoundEffects {

  private const val TAG = "AssistantSoundEffects"
  private const val AI_PULSE_INTERVAL_MS = 3_600L

  enum class Sound(val rawResId: Int, val volume: Float) {
    WAKE_WARM(R.raw.asst_wake_warm, 0.88f),
    WAKE_QUICK(R.raw.asst_wake_quick, 0.84f),
    LISTEN_START(R.raw.asst_listen_start, 0.88f),
    ACTION_EXEC(R.raw.asst_action_exec, 0.78f),
    SUCCESS(R.raw.asst_success, 0.86f),
    ERROR(R.raw.asst_error, 0.84f),
    CANCEL(R.raw.asst_cancel, 0.80f),
    AI_WAKE(R.raw.asst_ai_wake, 0.88f),
    AI_THINKING_PULSE(R.raw.asst_ai_thinking, 0.65f),
    AI_STEP(R.raw.asst_ai_step, 0.76f),
    AI_DONE(R.raw.asst_ai_done, 0.88f),
    AI_ERROR(R.raw.asst_ai_error, 0.84f),
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val lock = Any()
  @Volatile private var pool: SoundPool? = null
  private val sampleIds = EnumMap<Sound, Int>(Sound::class.java)
  private val loadedSamples = ConcurrentHashMap.newKeySet<Int>()
  private val pendingPlay = ConcurrentHashMap<Int, Float>()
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
  fun preload(context: Context) {
    ensurePool(context.applicationContext)
  }

  @JvmStatic
  fun play(context: Context, sound: Sound) {
    val appCtx = context.applicationContext
    if (!isSoundEnabled(appCtx) || isInActiveCall(appCtx)) return
    val soundPool = ensurePool(appCtx) ?: return
    val sampleId =
      synchronized(lock) { sampleIds[sound] } ?: return
    if (sampleId == 0) return
    if (loadedSamples.contains(sampleId)) {
      soundPool.play(sampleId, sound.volume, sound.volume, /* priority= */ 1, /* loop= */ 0, 1.0f)
    } else {
      pendingPlay[sampleId] = sound.volume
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

  private fun ensurePool(appCtx: Context): SoundPool? {
    pool?.let { return it }
    synchronized(lock) {
      pool?.let { return it }
      return try {
        val attrs =
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val created = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(attrs).build()
        created.setOnLoadCompleteListener { sp, sampleId, status ->
          if (status == 0) {
            loadedSamples.add(sampleId)
            val vol = pendingPlay.remove(sampleId)
            if (vol != null) {
              sp.play(sampleId, vol, vol, /* priority= */ 1, /* loop= */ 0, 1.0f)
            }
          } else {
            pendingPlay.remove(sampleId)
            LogUtils.w(TAG, "Failed to load assistant sound sampleId=%d status=%d", sampleId, status)
          }
        }
        for (sound in Sound.entries) {
          val id = created.load(appCtx, sound.rawResId, /* priority= */ 1)
          if (id != 0) {
            sampleIds[sound] = id
          }
        }
        pool = created
        created
      } catch (t: Throwable) {
        LogUtils.e(TAG, "Failed to initialize AssistantSoundEffects SoundPool: %s", t)
        null
      }
    }
  }

  private fun isSoundEnabled(context: Context): Boolean = runCatching {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.getBoolean(context.getString(R.string.pref_soundback_key), true)
  }.getOrDefault(true)

  private fun isInActiveCall(context: Context): Boolean = runCatching {
    val am = context.getSystemService(AudioManager::class.java) ?: return false
    am.mode == AudioManager.MODE_IN_CALL ||
      am.mode == AudioManager.MODE_IN_COMMUNICATION ||
      am.mode == AudioManager.MODE_RINGTONE
  }.getOrDefault(false)
}
