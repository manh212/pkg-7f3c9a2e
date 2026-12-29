package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.taskassistant.TaskAiCatalog
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object AssistantGreetings {

  private const val PREF_LAST_OPEN_MS = "assistant_greeting_last_open_ms"
  private const val PREF_RECENT_WINDOW_START_MS = "assistant_greeting_window_start_ms"
  private const val PREF_RECENT_WINDOW_COUNT = "assistant_greeting_window_count"
  private const val PREF_RECENT_HISTORY = "assistant_greeting_recent_history"

  private const val RAPID_WINDOW_MS = 5 * 60 * 1000L // 5 minutes
  private const val LONG_ABSENCE_MS = 12 * 60 * 60 * 1000L // 12 hours
  private const val MAX_HISTORY = 14
  private const val GREETING_TO_LISTEN_DELAY_MS = 110L

  private val random = Random()
  private val mainHandler = Handler(Looper.getMainLooper())
  private val sessionToken = AtomicLong(0L)
  private var greetingSpeaker: AssistantVoiceSpeaker? = null

  private enum class ContextBucket {
    FIRST_TIME,
    RAPID_REUSE,
    LONG_ABSENCE,
    AI_FLAVOR,
    MORNING,
    NOON,
    AFTERNOON,
    EVENING,
    LATE_NIGHT,
    REGULAR,
  }

  private val firstTimePool = listOf(
    "Xin chào! Mình là Trợ lý Meridian, rất vui được đồng hành cùng bạn. Hôm nay bạn muốn làm gì?",
    "Chào mừng bạn đến với Trợ lý Meridian! Cứ nói điều bạn cần, mình nghe đây.",
    "Xin chào bạn mới! Mình sẵn sàng hỗ trợ bạn bất cứ lúc nào, nói đi nào!",
    "Rất vui được gặp bạn lần đầu! Bạn muốn mình giúp việc gì trước nào?",
    "Chào bạn! Từ giờ cứ gọi mình bất cứ khi nào cần nhé, hôm nay làm gì nào?",
  )

  private val rapidReusePool = listOf(
    "Mình nghe đây!",
    "Có gì nữa nào?",
    "Tiếp đi bạn!",
    "Vẫn đang nghe nhé!",
    "Gì nữa nào?",
    "Nói tiếp đi!",
    "Mình sẵn sàng!",
    "Ừ, sao nữa bạn?",
    "Lại là mình đây, nói đi!",
    "Cần làm thêm gì nào?",
    "Nghe rõ rồi, tiếp nhé!",
    "Ôi, nhanh thế, mình nghe!",
    "Bạn cần gì tiếp theo?",
    "Sẵn sàng ngay đây!",
    "Cứ nói đi, mình đang trực!",
    "Mình vẫn đây, giao việc đi!",
    "Nói luôn đi bạn!",
    "Có lệnh gì mới không nào?",
    "Nghe đây, bạn cần gì?",
    "Tiếp tục nhé, mình nghe!",
    "Rồi, việc tiếp theo là gì nào?",
    "Vẫn là mình đây, bạn nói đi!",
  )

  private val longAbsencePool = listOf(
    "Xin chào, lâu rồi mới gặp!",
    "Ôi bạn đây rồi, lâu quá không nói chuyện!",
    "Rất vui được gặp lại bạn, hôm nay bạn muốn làm gì?",
    "Chào mừng bạn quay lại! Hôm nay mình giúp gì được nào?",
    "Lâu rồi mới nghe giọng bạn đấy, cần mình làm gì nào?",
    "Xin chào người quen! Lâu rồi mới gọi mình nhé!",
    "Cuối cùng cũng gặp lại bạn rồi, nói mình nghe đi!",
    "Chào bạn, hôm nay có kế hoạch gì hay không?",
    "Gặp lại bạn vui quá, mình sẵn sàng giúp đây!",
    "Bạn khỏe không? Hôm nay cần mình hỗ trợ việc gì nào?",
    "Ôi chào bạn, tưởng bạn quên mình rồi chứ!",
    "Rất vui khi bạn quay lại, cứ giao việc cho mình nhé!",
    "Mình vẫn luôn ở đây chờ bạn, nói đi nào!",
    "Chào bạn thân mến, lâu rồi mới gặp, hôm nay cần làm gì?",
    "Bấy lâu nay bạn thế nào? Nói mình nghe việc hôm nay nhé!",
    "A, bạn quay lại rồi! Mình nghe đây.",
    "Rất vui được trò chuyện lại với bạn, cần gì cứ nói nhé!",
    "Lâu không gặp, hôm nay để mình phụ bạn một tay nào!",
  )

  private val aiFlavorPool = listOf(
    "Chào bạn, trợ lý AI đã sẵn sàng, cứ giao việc nhé!",
    "Ôi bạn đây rồi, hôm nay giao việc gì cho mình nào?",
    "Trợ lý AI nghe đây, bạn muốn hỏi hay làm gì nào?",
    "Mình sẵn sàng xử lý mọi yêu cầu rồi, nói đi bạn!",
    "Xin chào! Hôm nay cần mình tìm gì hay mở gì nào?",
    "Trợ lý thông minh có mặt! Bạn muốn làm gì?",
    "Chào bạn, cứ nói tự nhiên điều bạn muốn làm nhé!",
    "Mình đây rồi, hỏi gì hay làm gì cứ bảo nhé!",
  )

  private val morningPool = listOf(
    "Chào buổi sáng! Hôm nay bạn muốn bắt đầu bằng việc gì?",
    "Buổi sáng tốt lành! Mình nghe bạn đây.",
    "Chào buổi sáng tràn đầy năng lượng! Cần mình giúp gì nào?",
    "Sáng nay bạn muốn xem thời tiết, tin tức hay làm gì nào?",
    "Chào ngày mới nhé! Bạn cần mình hỗ trợ gì?",
    "Buổi sáng vui vẻ! Cứ nói điều bạn cần nhé.",
    "Ôi chào buổi sáng! Hôm nay có việc gì cần mình phụ không?",
  )

  private val noonPool = listOf(
    "Chào buổi trưa! Bạn cần mình giúp gì nào?",
    "Trưa rồi đấy, có việc gì cần mình làm nhanh không?",
    "Chào bạn buổi trưa, mình đang nghe đây!",
    "Giữa ngày rồi, cần mình hỗ trợ gì cứ nói nhé!",
    "Chào buổi trưa nhé! Hôm nay bạn muốn làm gì?",
  )

  private val afternoonPool = listOf(
    "Chào buổi chiều! Bạn cần mình giúp gì nào?",
    "Buổi chiều vui vẻ nhé, hôm nay làm gì nào?",
    "Chào bạn buổi chiều, mình nghe đây!",
    "Chiều nay có việc gì cần mình ra tay không nào?",
    "Buổi chiều năng động nhé! Bạn muốn mở gì hay hỏi gì?",
    "Ôi bạn đây rồi, chiều nay cần mình phụ gì nào?",
  )

  private val eveningPool = listOf(
    "Chào buổi tối! Mình sẵn sàng nghe lệnh.",
    "Buổi tối thư giãn nhé! Bạn cần mình giúp gì nào?",
    "Chào bạn buổi tối, có việc gì cần mình làm không?",
    "Tối nay bạn muốn nghe gì, xem gì hay làm gì nào?",
    "Rất vui được gặp bạn buổi tối! Nói đi nào.",
    "Buổi tối an lành! Cứ nói điều bạn cần nhé.",
  )

  private val lateNightPool = listOf(
    "Khuya rồi đấy, bạn cần mình giúp gì nhanh nào?",
    "Chào cú đêm! Mình vẫn thức nghe bạn đây.",
    "Muộn rồi nhưng mình vẫn luôn sẵn sàng, nói đi bạn!",
    "Đêm khuya thanh vắng, bạn cần mình hỗ trợ gì nào?",
    "Vẫn còn thức à bạn? Cần mình làm gì cứ bảo nhé.",
  )

  private val regularPool = listOf(
    "Ôi bạn đây rồi!",
    "Rất vui được gặp bạn!",
    "Hôm nay bạn muốn làm gì?",
    "Mình đang lắng nghe bạn đây!",
    "Có việc gì cần mình ra tay không nào?",
    "Xin chào! Bạn cần mình giúp gì?",
    "Mình đây rồi, cứ nói tự nhiên nhé!",
    "Chào bạn! Hôm nay cần mở gì hay hỏi gì nào?",
    "Rất sẵn lòng giúp bạn, nói đi nào!",
    "Nghe rõ bạn rồi, bạn muốn làm gì?",
    "Chào người bạn quen thuộc! Hôm nay làm gì nào?",
    "Mình lúc nào cũng sẵn sàng, bạn cần gì?",
    "Hế lô! Cần mình hỗ trợ việc gì đây?",
    "Có mặt ngay! Hôm nay bạn cần gì nào?",
  )

  @JvmStatic
  fun cancelPendingGreeting() {
    sessionToken.incrementAndGet()
    mainHandler.removeCallbacksAndMessages(null)
    greetingSpeaker?.stop(AssistantVoiceSpeaker.OWNER_GREETING)
    greetingSpeaker = null
  }

  @JvmStatic
  fun playGreetingThenListen(context: Context, onReadyToListen: Runnable) {
    cancelPendingGreeting()
    val appCtx = context.applicationContext
    val token = sessionToken.get()
    val speaker = AssistantVoiceSpeaker.get(appCtx)
    if (!speaker.isAvailable()) {
      mainHandler.post { if (sessionToken.get() == token) onReadyToListen.run() }
      return
    }
    val greeting = nextGreeting(appCtx).first
    greetingSpeaker = speaker
    val finished = AtomicBoolean(false)
    val proceedToListen = Runnable {
      if (sessionToken.get() != token) return@Runnable
      if (!finished.compareAndSet(false, true)) return@Runnable
      mainHandler.removeCallbacksAndMessages(null)
      greetingSpeaker = null
      mainHandler.postDelayed({
        if (sessionToken.get() == token) onReadyToListen.run()
      }, GREETING_TO_LISTEN_DELAY_MS)
    }
    mainHandler.post {
      if (sessionToken.get() != token) return@post
      val wavFile = wavFileFor(appCtx, greeting)
      speaker.speakAndCacheWav(
        ownerToken = AssistantVoiceSpeaker.OWNER_GREETING,
        text = greeting,
        wavFile = wavFile,
        interrupt = true,
        onDone = {
          proceedToListen.run()
          startBackgroundPrebake(appCtx)
        },
        fallback = {
          if (sessionToken.get() == token) {
            proceedToListen.run()
          }
        },
      )
    }
  }

  private fun nextGreeting(context: Context): Pair<String, Boolean> {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val now = System.currentTimeMillis()
    val lastOpen = prefs.getLong(PREF_LAST_OPEN_MS, 0L)
    val windowStart = prefs.getLong(PREF_RECENT_WINDOW_START_MS, 0L)
    val windowCount = prefs.getInt(PREF_RECENT_WINDOW_COUNT, 0)

    val inRapidWindow = windowStart > 0L && (now - windowStart) <= RAPID_WINDOW_MS
    val newCount = if (inRapidWindow) windowCount + 1 else 1
    val newWindowStart = if (inRapidWindow) windowStart else now

    prefs.edit()
      .putLong(PREF_LAST_OPEN_MS, now)
      .putLong(PREF_RECENT_WINDOW_START_MS, newWindowStart)
      .putInt(PREF_RECENT_WINDOW_COUNT, newCount)
      .apply()

    val isRapid = inRapidWindow && newCount >= 2
    val bucket =
      when {
        lastOpen == 0L -> ContextBucket.FIRST_TIME
        isRapid -> ContextBucket.RAPID_REUSE
        (now - lastOpen) >= LONG_ABSENCE_MS -> ContextBucket.LONG_ABSENCE
        else -> pickActiveDayBucket(context)
      }

    val pool = poolFor(bucket)
    val historyRaw = prefs.getString(PREF_RECENT_HISTORY, "").orEmpty()
    val history = if (historyRaw.isBlank()) mutableListOf() else historyRaw.split("||").toMutableList()

    val fresh = pool.filter { it !in history }
    val candidates = if (fresh.isNotEmpty()) fresh else pool
    val prebaked = candidates.filter { isWavReady(context, it) }
    val pickFrom = if (prebaked.isNotEmpty()) prebaked else candidates
    val chosen = pickFrom[random.nextInt(pickFrom.size)]

    history.remove(chosen)
    history.add(chosen)
    while (history.size > MAX_HISTORY) history.removeAt(0)
    prefs.edit().putString(PREF_RECENT_HISTORY, history.joinToString("||")).apply()

    return chosen to isRapid
  }

  private fun pickActiveDayBucket(context: Context): ContextBucket {
    val hasAi = runCatching { TaskAiCatalog.selected(context) != null }.getOrDefault(false)
    val roll = random.nextInt(100)
    if (hasAi && roll < 22) return ContextBucket.AI_FLAVOR
    if (roll < 55) return ContextBucket.REGULAR
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
      in 5..10 -> ContextBucket.MORNING
      in 11..13 -> ContextBucket.NOON
      in 14..17 -> ContextBucket.AFTERNOON
      in 18..21 -> ContextBucket.EVENING
      else -> ContextBucket.LATE_NIGHT
    }
  }

  private fun poolFor(bucket: ContextBucket): List<String> =
    when (bucket) {
      ContextBucket.FIRST_TIME -> firstTimePool
      ContextBucket.RAPID_REUSE -> rapidReusePool
      ContextBucket.LONG_ABSENCE -> longAbsencePool
      ContextBucket.AI_FLAVOR -> aiFlavorPool
      ContextBucket.MORNING -> morningPool
      ContextBucket.NOON -> noonPool
      ContextBucket.AFTERNOON -> afternoonPool
      ContextBucket.EVENING -> eveningPool
      ContextBucket.LATE_NIGHT -> lateNightPool
      ContextBucket.REGULAR -> regularPool
    }

  @JvmStatic
  fun startBackgroundPrebake(context: Context) {
    val appCtx = context.applicationContext
    val speaker = AssistantVoiceSpeaker.get(appCtx)
    if (!speaker.isAvailable()) return
    val all = allGreetings()
    val entries = all.map { text -> text to wavFileFor(appCtx, text) }
    speaker.prebakePhrasesToWav(entries)
  }

  private fun allGreetings(): List<String> =
    (rapidReusePool + regularPool + morningPool + noonPool + afternoonPool +
      eveningPool + lateNightPool + longAbsencePool + aiFlavorPool + firstTimePool).distinct()

  private fun cacheDir(context: Context): File {
    val app = context.applicationContext
    val target = File(app.noBackupFilesDir, "assistant_greetings_cache")
    val legacy = File(app.filesDir, "assistant_greetings_cache")
    if (legacy.isDirectory) {
      if (!target.exists()) {
        legacy.renameTo(target)
      } else {
        legacy.deleteRecursively()
      }
    }
    return target
  }

  private fun wavFileFor(context: Context, greeting: String): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(greeting.trim().toByteArray(Charsets.UTF_8))
    val hex = digest.take(8).joinToString("") { "%02x".format(it) }
    return File(cacheDir(context), "greet_$hex.wav")
  }

  private fun isWavReady(context: Context, greeting: String): Boolean {
    val f = wavFileFor(context, greeting)
    return f.isFile && f.length() > 44L
  }
}

