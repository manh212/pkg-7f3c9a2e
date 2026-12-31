package com.google.android.accessibility.talkback.monitor

import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.eventprocessor.BackgroundEventGate
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import com.google.android.accessibility.utils.output.VoiceProfiles
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class FullScreenMonitorTest {
  private val context = RuntimeEnvironment.getApplication()

  @Before
  fun setUp() {
    MonitorHistory.clear()
  }

  @Test
  fun serviceStartClearsLegacyAndTemporaryMonitoringWithoutAutoEnablingLiveApps() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val legacySource = "pref_full_screen_monitor_manual_from_gesture"
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putBoolean(legacySource, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, setOf("com.example.chat"))
      .commit()

    FullScreenMonitor.resetManualOnServiceStart(context)
    assertFalse(prefs.contains(legacySource))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.example.other"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.google.android.youtube"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.zhiliaoapp.musically"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.facebook.katana"))
    assertTrue(FullScreenMonitor.toggle(context))
    assertTrue(FullScreenMonitor.enabled(prefs, "com.example.other"))

    FullScreenMonitor.resetManualOnServiceStart(context)
    assertFalse(FullScreenMonitor.enabled(prefs, "com.example.other"))
    assertTrue(FullScreenMonitor.enabled(prefs, "com.example.chat"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.google.android.youtube"))
  }

  @Test
  fun selectedAppsStayMonitoredWhenManualModeTurnsOff() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, setOf("com.example.chat"))
      .commit()
    assertTrue(FullScreenMonitor.enabled(prefs, "com.example.chat"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.example.other"))
    assertTrue(FullScreenMonitor.toggle(context))
    assertTrue(FullScreenMonitor.enabled(prefs, "com.example.other"))
    assertFalse(FullScreenMonitor.toggle(context))
    assertTrue(FullScreenMonitor.enabled(prefs, "com.example.chat"))
    assertFalse(FullScreenMonitor.enabled(prefs, "com.example.other"))
  }

  @Test
  fun readsEveryNewLineAcrossBatchesEvenWhenStrictProcessingDropsTheEvents() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Nội dung có sẵn")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val speech = feedback.failovers().first().speech()!!
      assertEquals(SpeechController.QUEUE_MODE_QUEUE, speech.options()!!.mQueueMode)
      spoken.add(speech.text().toString())
      true
    }
    val gate = BackgroundEventGate(BackgroundEventGate.Receiver { _, _ -> })
    gate.setProcessingLevel("very_low")

    try {
      send(monitor, pipeline, gate)
      assertTrue(spoken.isEmpty())
      messages.addAll(listOf("Tin nhắn một", "Tin nhắn hai", "Tin nhắn ba", "Tin nhắn bốn"))
      send(monitor, pipeline, gate)
      send(monitor, pipeline, gate)
      messages.add("Tin nhắn năm")
      send(monitor, pipeline, gate)
      messages.add("Tin nhắn năm")
      send(monitor, pipeline, gate)
      assertEquals(
        listOf("Tin nhắn một", "Tin nhắn hai", "Tin nhắn ba", "Tin nhắn bốn",
          "Tin nhắn năm", "Tin nhắn năm"),
        spoken,
      )
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun attachesTheSelectedProfileAndStreamToMonitorSpeech() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val profile = VoiceProfiles.create(prefs, "Giọng giám sát", "", "100", "1", "1", false)
    val stream = FailoverTextToSpeech.STREAM_VALUE_MEDIA
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putString(FullScreenMonitor.KEY_VOICE_PROFILE, profile)
      .putString(FullScreenMonitor.KEY_AUDIO_STREAM, stream)
      .commit()
    val messages = mutableListOf("Nội dung có sẵn")
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val settings = mutableListOf<Pair<String?, String?>>()
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val params = checkNotNull(feedback.failovers().first().speech()!!.options()!!.mSpeechParams)
      settings.add(
        params.getString(SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE) to
          params.getString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM),
      )
      true
    }
    val gate = BackgroundEventGate(BackgroundEventGate.Receiver { _, _ -> })
    gate.setProcessingLevel("very_low")
    try {
      send(monitor, pipeline, gate)
      messages.add("Tin mới")
      send(monitor, pipeline, gate)

      assertEquals(listOf(profile to stream), settings)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun discardsQueuedChangesWhenMonitoringTurnsOff() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Nội dung có sẵn")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }
    val gate = BackgroundEventGate(BackgroundEventGate.Receiver { _, _ -> })
    gate.setProcessingLevel("very_low")

    try {
      send(monitor, pipeline, gate)
      messages.add("Tin chưa đọc")
      send(monitor, pipeline, gate, wait = false)
      assertFalse(FullScreenMonitor.toggle(context))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(220))
      assertTrue(spoken.isEmpty())
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun preservesColonTextInGeneralAppsWithoutRewritingAsComment() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Màn hình thanh toán")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }
    val gate = BackgroundEventGate(BackgroundEventGate.Receiver { _, _ -> })
    gate.setProcessingLevel("very_low")

    try {
      send(monitor, pipeline, gate)
      messages.add("Tổng tiền: 50.000đ")
      send(monitor, pipeline, gate)
      assertEquals(listOf("Tổng tiền: 50.000đ"), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun readsRepeatingSingleLineSubtitlesAndContainerDescriptionsInVideoApps() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, setOf("com.example.video"))
      .commit()

    var subtitle = "Mở đầu phim"
    val spoken = mutableListOf<String>()
    val queueModes = mutableListOf<Int>()
    val monitor = FullScreenMonitor(context, { subtitleContainerRoot("com.example.video", subtitle) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val speech = feedback.failovers().first().speech()!!
      spoken.add(speech.text().toString())
      queueModes.add(speech.options()!!.mQueueMode)
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.example.video")
      assertTrue(spoken.isEmpty())

      subtitle = "Xin chào các bạn"
      sendForPackage(monitor, pipeline, "com.example.video")
      assertTrue(FullScreenMonitor.shouldDeferRegularNotifications(context))
      subtitle = "Hôm nay trời rất đẹp"
      sendForPackage(monitor, pipeline, "com.example.video", waitMs = 80)
      subtitle = "Xin chào các bạn"
      sendForPackage(monitor, pipeline, "com.example.video", waitMs = 80)

      assertEquals(
        listOf("Xin chào các bạn", "Hôm nay trời rất đẹp", "Xin chào các bạn"),
        spoken,
      )
      assertEquals(
        listOf(
          SpeechController.QUEUE_MODE_INTERRUPT,
          SpeechController.QUEUE_MODE_INTERRUPT,
          SpeechController.QUEUE_MODE_INTERRUPT,
        ),
        queueModes,
      )
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun autoDetectsStreamingTextAndReadsOnlyNewAppendedSentences() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .commit()

    var answer = "Trí tuệ nhân tạo đang trả lời"
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(listOf(answer), "com.example.ai") }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.example.ai")
      assertTrue(spoken.isEmpty())

      answer = "Trí tuệ nhân tạo đang trả lời câu hỏi đầu tiên. Tiếp theo là"
      sendForPackage(monitor, pipeline, "com.example.ai")
      assertEquals(listOf("Trí tuệ nhân tạo đang trả lời câu hỏi đầu tiên."), spoken)

      answer = "Trí tuệ nhân tạo đang trả lời câu hỏi đầu tiên. Tiếp theo là phần kết thúc"
      sendForPackage(monitor, pipeline, "com.example.ai")
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
      assertEquals(
        listOf(
          "Trí tuệ nhân tạo đang trả lời câu hỏi đầu tiên.",
          "Tiếp theo là phần kết thúc",
        ),
        spoken,
      )
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun filtersNodesOutsideConfiguredRegionWatch() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, setOf("com.example.player"))
      .commit()
    MonitorConfig.updateAppConfig(prefs, "com.example.player") {
      it.copy(region = MonitorRegion.BOTTOM_HALF)
    }

    val screenHeight = context.resources.displayMetrics.heightPixels.coerceAtLeast(1000)
    var topText = "Tiêu đề video một"
    var bottomText = "Phụ đề một"
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(
      context,
      {
        regionRoot(
          packageName = "com.example.player",
          topText = topText,
          bottomText = bottomText,
          screenHeight = screenHeight,
        )
      },
    ) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.example.player")
      topText = "Tiêu đề video hai"
      bottomText = "Phụ đề hai"
      sendForPackage(monitor, pipeline, "com.example.player")
      assertEquals(listOf("Phụ đề hai"), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun fuzzyDeduplicationPreservesDistinctNumbersAndPrices() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Bảng giá")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.example.chat")
      messages.add("Giá 50000")
      sendForPackage(monitor, pipeline, "com.example.chat")
      messages.add("Giá 500000")
      sendForPackage(monitor, pipeline, "com.example.chat")
      assertEquals(listOf("Giá 50000", "Giá 500000"), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun streamsLongAiResponsesBeyondThreeHundredCharacters() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val prefix = "Nội dung mở đầu rất dài. ".repeat(14).trim()
    assertTrue(prefix.length > 300)
    var answer = prefix
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(listOf(answer), "com.openai.chatgpt") }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.openai.chatgpt")
      assertTrue(spoken.isEmpty())

      answer = "$prefix Câu mới sau ba trăm ký tự."
      sendForPackage(monitor, pipeline, "com.openai.chatgpt")
      assertEquals(listOf("Câu mới sau ba trăm ký tự."), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun suppressesFuzzyDuplicateLoadingLines() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Màn hình chính")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.example.chat")
      messages.add("Đang tải.")
      sendForPackage(monitor, pipeline, "com.example.chat")
      messages[1] = "Đang tải.."
      sendForPackage(monitor, pipeline, "com.example.chat")
      messages[1] = "Đang tải..."
      sendForPackage(monitor, pipeline, "com.example.chat")
      assertEquals(listOf("Đang tải."), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun prioritizesVipKeywordsAndAppliesBurstDigestInLiveRooms() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putStringSet(FullScreenMonitor.KEY_APPS, emptySet())
      .commit()
    MonitorConfig.saveVipKeywords(prefs, listOf("chốt đơn"))

    val rows = mutableListOf(listOf("Minh", "Bắt đầu phiên live"))
    val spoken = mutableListOf<Pair<String, Int>>()
    val monitor = FullScreenMonitor(context, { tikTokLiveRoot(rows) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val speech = feedback.failovers().first().speech()!!
      spoken.add(speech.text().toString() to speech.options()!!.mQueueMode)
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically", waitMs = 750)
      spoken.clear()

      rows.addAll(
        listOf(
          listOf("A1 đã tham gia"),
          listOf("A2 đã tham gia"),
          listOf("A3 đã tham gia"),
          listOf("B1 đã thích phiên live"),
          listOf("B2 đã thích phiên live"),
          listOf("Lan", "Áo này giá bao nhiêu vậy shop?"),
          listOf("Hùng", "Mình chốt đơn 0912345678"),
          listOf("Nam", "Đẹp quá trời luôn ạ"),
        ),
      )
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")

      assertTrue(spoken.first().first.contains("chốt đơn"))
      assertEquals(SpeechController.QUEUE_MODE_INTERRUPT, spoken.first().second)
      assertTrue(spoken.any { it.first == "3 người vừa tham gia" })
      assertTrue(spoken.any { it.first == "2 người đã thích phiên live" })
      assertTrue(MonitorHistory.entries().any { it.vip && it.text.contains("0912345678") })
      assertEquals(listOf("0912345678"), MonitorHistory.extractNumbers("Mình chốt đơn 0912345678"))
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun skipsDuplicateNotificationsWhenNotificationReaderHandlesApp() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putBoolean("pref_speak_notifications", true)
      .commit()

    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(emptyList()) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
      try {
        event.packageName = "com.example.chat"
        event.text.add("Tin nhắn mới từ Zalo")
        monitor.onEvent(event, pipeline)
      } finally {
        event.recycle()
      }
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(220))
      assertTrue(spoken.isEmpty())
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun defersSpeechWhileUserIsTouchingScreen() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putBoolean(FullScreenMonitor.KEY_MANUAL, true).commit()
    val messages = mutableListOf("Nội dung có sẵn")
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { root(messages) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }
    val gate = BackgroundEventGate(BackgroundEventGate.Receiver { _, _ -> })
    gate.setProcessingLevel("very_low")

    try {
      send(monitor, pipeline, gate)
      val touchStart = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
      try {
        monitor.onEvent(touchStart, pipeline)
      } finally {
        touchStart.recycle()
      }
      messages.add("Tin mới khi đang chạm")
      send(monitor, pipeline, gate)
      assertTrue(spoken.isEmpty())

      val touchEnd = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
      try {
        monitor.onEvent(touchEnd, pipeline)
      } finally {
        touchEnd.recycle()
      }
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
      assertEquals(listOf("Tin mới khi đang chạm"), spoken)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun detectsTikTokLiveCommentsOnlyWhenMonitoringIsEnabled() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, emptySet())
      .commit()

    val rows = mutableListOf(listOf("Minh Anh", "Chào mọi người nhé"))
    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { tikTokLiveRoot(rows) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      spoken.add(feedback.failovers().first().speech()!!.text().toString())
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically", waitMs = 750)
      assertTrue(spoken.isEmpty())

      FullScreenMonitor.setManualEnabled(context, true)
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")
      assertEquals(listOf("Minh Anh đã bình luận: Chào mọi người nhé"), spoken)

      rows.add(listOf("✨𝐌𝐢𝐧𝐡_𝐁𝐨𝐲✨", "Áo này giá sao shop?"))
      rows.add(listOf("Mua ngay", "TikTok Shop giảm giá"))
      rows.add(listOf("Lan", "ok"))
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")

      assertEquals(
        listOf(
          "Minh Anh đã bình luận: Chào mọi người nhé",
          "Minh Boy đã bình luận: Áo này giá sao shop?",
        ),
        spoken,
      )
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun interruptsLiveSpeechWhenLeavingLiveRoomAndResetsOnRoomSwipe() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putStringSet(FullScreenMonitor.KEY_APPS, emptySet())
      .commit()

    var currentRoot: () -> AccessibilityNodeInfo = {
      tikTokLiveRoot(
        listOf(
          listOf("An", "Bình luận phòng một đầu tiên"),
          listOf("Bình", "Bình luận phòng một mới nhất"),
        ),
      )
    }
    val spoken = mutableListOf<String>()
    var interrupts = 0
    val monitor = FullScreenMonitor(context, { currentRoot() }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val part = feedback.failovers().first()
      if (part.interruptAllFeedback() && part.stopTts()) {
        interrupts++
      }
      part.speech()?.text()?.toString()?.let(spoken::add)
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically", waitMs = 750)
      assertEquals(listOf("Bình đã bình luận: Bình luận phòng một mới nhất"), spoken)
      assertEquals(0, interrupts)

      currentRoot = {
        tikTokLiveRoot(
          listOf(
            listOf("Chi", "Bình luận cũ của phòng hai"),
            listOf("Dũng", "Bình luận mới nhất phòng hai"),
          ),
        )
      }
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")
      assertEquals(
        listOf(
          "Bình đã bình luận: Bình luận phòng một mới nhất",
          "Dũng đã bình luận: Bình luận mới nhất phòng hai",
        ),
        spoken,
      )
      assertEquals(1, interrupts)

      currentRoot = { tikTokDmRoot() }
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")
      assertEquals(2, interrupts)
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun ignoresTikTokDirectMessagesAndInboxAutomatically() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, false)
      .putStringSet(FullScreenMonitor.KEY_APPS, emptySet())
      .commit()

    val spoken = mutableListOf<String>()
    val monitor = FullScreenMonitor(context, { tikTokDmRoot() }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      feedback.failovers().first().speech()?.text()?.toString()?.let(spoken::add)
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically", waitMs = 750)
      assertTrue(spoken.isEmpty())
    } finally {
      monitor.stop()
    }
  }

  @Test
  fun usesSecondaryVoiceProfileForLiveJoinersAndRespectsToggle() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val mainProfile = VoiceProfiles.create(prefs, "Giọng chính", "", "100", "1", "1", false)
    val eventProfile = VoiceProfiles.create(prefs, "Giọng sự kiện", "", "100", "1", "1", false)
    prefs.edit()
      .putBoolean(FullScreenMonitor.KEY_MANUAL, true)
      .putString(FullScreenMonitor.KEY_VOICE_PROFILE, mainProfile)
      .putString(FullScreenMonitor.KEY_EVENT_VOICE_PROFILE, eventProfile)
      .commit()

    val rows = mutableListOf(listOf("Nam", "Xin chào buổi tối"))
    val outside = mutableListOf<String>()
    val spoken = mutableListOf<Pair<String, String?>>()
    val monitor = FullScreenMonitor(context, { tikTokLiveRoot(rows, outside) }) { true }
    val pipeline = Pipeline.FeedbackReturner { feedback ->
      val speech = feedback.failovers().first().speech()!!
      val profile = speech.options()!!.mSpeechParams!!.getString(
        SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE,
      )
      spoken.add(speech.text().toString() to profile)
      true
    }

    try {
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically", waitMs = 750)
      outside.add("Huy đã tham gia")
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")

      assertEquals(
        listOf(
          "Nam đã bình luận: Xin chào buổi tối" to mainProfile,
          "Huy đã tham gia" to eventProfile,
        ),
        spoken,
      )

      prefs.edit().putBoolean(FullScreenMonitor.KEY_READ_JOINER, false).commit()
      outside.add("Thảo đã tham gia")
      sendForPackage(monitor, pipeline, "com.zhiliaoapp.musically")
      assertEquals(2, spoken.size)
    } finally {
      monitor.stop()
    }
  }

  private fun send(
    monitor: FullScreenMonitor,
    pipeline: Pipeline.FeedbackReturner,
    gate: BackgroundEventGate,
    wait: Boolean = true,
  ) {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    try {
      event.packageName = "com.example.chat"
      event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
      monitor.onEvent(event, pipeline)
      assertFalse(gate.onAccessibilityEvent(event))
    } finally {
      event.recycle()
    }
    if (wait) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(220))
  }

  private fun sendForPackage(
    monitor: FullScreenMonitor,
    pipeline: Pipeline.FeedbackReturner,
    packageName: String,
    waitMs: Long = 220,
  ) {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    try {
      event.packageName = packageName
      event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
      monitor.onEvent(event, pipeline)
    } finally {
      event.recycle()
    }
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(waitMs))
  }

  private fun root(
    messages: List<String>,
    packageName: String = "com.example.chat",
  ): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      this.packageName = packageName
      isVisibleToUser = true
      for (message in messages) {
        shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
          text = message
          isVisibleToUser = true
        })
      }
      ReflectionHelpers.callInstanceMethod<Any>(
        this, "setSealed", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }

  private fun regionRoot(
    packageName: String,
    topText: String,
    bottomText: String,
    screenHeight: Int,
  ): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      this.packageName = packageName
      isVisibleToUser = true
      shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
        text = topText
        isVisibleToUser = true
        setBoundsInScreen(Rect(0, 20, 400, 100))
      })
      shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
        text = bottomText
        isVisibleToUser = true
        setBoundsInScreen(Rect(0, (screenHeight * 3) / 4, 400, screenHeight - 40))
      })
      ReflectionHelpers.callInstanceMethod<Any>(
        this, "setSealed", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }

  private fun subtitleContainerRoot(packageName: String, subtitle: String): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      this.packageName = packageName
      isVisibleToUser = true
      val container = AccessibilityNodeInfo.obtain().apply {
        className = "android.widget.FrameLayout"
        contentDescription = subtitle
        isVisibleToUser = true
        shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
          className = "android.widget.ImageView"
          isVisibleToUser = true
        })
      }
      shadowOf(this).addChild(container)
      ReflectionHelpers.callInstanceMethod<Any>(
        this, "setSealed", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }

  private fun tikTokLiveRoot(
    rows: List<List<String>>,
    outsideTexts: List<String> = emptyList(),
  ): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      packageName = "com.zhiliaoapp.musically"
      isVisibleToUser = true
      shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
        className = "android.widget.EditText"
        text = "Nói gì đó..."
        isVisibleToUser = true
      })
      val list = AccessibilityNodeInfo.obtain().apply {
        className = "androidx.recyclerview.widget.RecyclerView"
        isVisibleToUser = true
        setBoundsInScreen(Rect(0, 200, 300, 450))
        for (parts in rows) {
          val row = AccessibilityNodeInfo.obtain().apply {
            className = "android.widget.LinearLayout"
            isVisibleToUser = true
            for (part in parts) {
              shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
                className = "android.widget.TextView"
                text = part
                isVisibleToUser = true
              })
            }
          }
          shadowOf(this).addChild(row)
        }
      }
      shadowOf(this).addChild(list)
      for (outside in outsideTexts) {
        shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
          className = "android.widget.TextView"
          text = outside
          isVisibleToUser = true
        })
      }
      ReflectionHelpers.callInstanceMethod<Any>(
        this, "setSealed", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }

  private fun tikTokDmRoot(): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      packageName = "com.zhiliaoapp.musically"
      isVisibleToUser = true
      shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
        className = "android.widget.EditText"
        text = "Gửi tin nhắn..."
        isVisibleToUser = true
      })
      shadowOf(this).addChild(AccessibilityNodeInfo.obtain().apply {
        className = "android.widget.TextView"
        text = "Tin nhắn riêng tư"
        isVisibleToUser = true
      })
      ReflectionHelpers.callInstanceMethod<Any>(
        this, "setSealed", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }
}
