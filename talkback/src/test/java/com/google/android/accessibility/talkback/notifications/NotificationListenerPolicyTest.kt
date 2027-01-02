package com.google.android.accessibility.talkback.notifications

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationListenerPolicyTest {
  private val policy = NotificationListenerPolicy
  private val high = NotificationManager.IMPORTANCE_HIGH

  private fun post(channel: String = "tin_moi", category: String = Notification.CATEGORY_MESSAGE) =
    Notification.Builder(RuntimeEnvironment.getApplication(), channel)
      .setCategory(category)
      .setContentTitle("Người gửi")
      .setContentText("Tin nhắn riêng")
      .setWhen(42L)
      .build()

  @Test
  fun incomingSmsAndMeridianAlertChannelsAdmitHostPosts() {
    for (channel in listOf("tin_moi", "tin_moi_am_rieng")) {
      assertTrue(policy.accepts(true, post(channel), high))
      assertFalse(policy.accepts(true, post(channel, Notification.CATEGORY_SERVICE), high))
    }
    for (channel in listOf("meridian_inbox_alerts", "meridian_support_updates", "meridian_forum_alerts", "meridian_role_updates")) {
      assertTrue(policy.accepts(true, post(channel), high))
    }
    assertTrue(policy.accepts(true, post("meridian_forum_alerts", Notification.CATEGORY_SOCIAL), high))
    for (channel in listOf("tin_moi_other", "thong_tin", "meridian_inbox_quiet", "meridian_forum", "recorder")) {
      assertFalse(policy.accepts(true, post(channel), high))
      assertTrue(policy.accepts(false, post(channel), high))
    }
    assertFalse(policy.accepts(true, post("recorder", Notification.CATEGORY_SERVICE), high))
  }

  @Test
  fun channelImportanceAndBackgroundServiceFiltersStillApply() {
    for (own in listOf(true, false)) {
      assertFalse(policy.accepts(own, post(), NotificationManager.IMPORTANCE_MIN))
      assertTrue(policy.accepts(own, post(), NotificationManager.IMPORTANCE_LOW))
      for (flag in listOf(Notification.FLAG_ONGOING_EVENT, Notification.FLAG_FOREGROUND_SERVICE,
        Notification.FLAG_GROUP_SUMMARY)) {
        assertFalse(policy.accepts(own, post().apply { flags = flag }, high))
      }
      assertFalse(policy.accepts(own, post().apply { extras.putInt(Notification.EXTRA_PROGRESS_MAX, 50) }, high))
      assertFalse(policy.accepts(own, post(category = Notification.CATEGORY_CALL), high))
      assertFalse(policy.accepts(own, post(category = Notification.CATEGORY_PROGRESS), high))
    }
  }

  @Test
  fun listenerHandlesMissingEventsButNeverReplaysAnSmsAcrossALockTransition() {
    for (locked in listOf(true, false)) {
      assertTrue(policy.shouldHandle(own = true, seen = false, lockedListener = locked))
      assertFalse(policy.shouldHandle(own = true, seen = true, lockedListener = locked))
    }
    assertTrue(policy.shouldHandle(own = false, seen = true, lockedListener = true))
    assertFalse(policy.shouldHandle(own = false, seen = true, lockedListener = false))
    val info = NotificationInfo.from("host", "Meridian", post())
    val decider = NotificationDecider()
    val settings = NotificationSettings()
    assertTrue(decider.decide(info, settings, DeviceState(), 1000).text.contains("Tin nhắn riêng"))
    assertEquals(Outcome.REPEAT, decider.decide(info, settings, DeviceState(), 2500).outcome)
  }

  @Test
  fun lockedHistoryAndSpeechNeverIncludeSenderBodyOrCodes() {
    val info = NotificationInfo.from("host", "Meridian", post()).copy(
      bigText = "big", subText = "sub", ticker = "ticker", lines = listOf("code"))
    assertEquals(NotificationInfo("host", "Meridian", Notification.CATEGORY_MESSAGE, postedAtMillis = 42),
      policy.redact(info))
    val raw = Decision(Outcome.READ, info.allText, priority = true, rules = listOf(info.title))
    val safe = policy.redact(raw, Notification.VISIBILITY_PRIVATE, "Tin nhắn")
    assertTrue(safe.private)
    assertTrue(safe.priority)
    assertEquals("Tin nhắn", safe.text)
    assertEquals("Tin nhắn", safe.fullText)
    assertTrue(safe.rules.isEmpty())
    assertEquals(Decision(Outcome.LOCKED), policy.redact(raw, Notification.VISIBILITY_SECRET, "Tin nhắn"))
    for (reason in listOf(Outcome.TOUCHING, Outcome.DO_NOT_DISTURB, Outcome.SPEECH_OFF)) {
      assertEquals(Decision(reason), policy.redact(raw.copy(outcome = reason), Notification.VISIBILITY_PRIVATE, "Tin nhắn"))
    }
  }

  @Test
  fun redactionDoesNotOverrideScreenAppOrWordRules() {
    val info = NotificationInfo.from("host", "Meridian", post())
    val settings = NotificationSettings()
    fun result(prefs: NotificationSettings, state: DeviceState = DeviceState(locked = true)): Outcome {
      val decision = NotificationDecider().decide(info, prefs, state, 1000)
      return policy.redact(decision, Notification.VISIBILITY_PRIVATE, "Tin nhắn").outcome
    }
    assertEquals(Outcome.READ, result(settings))
    assertEquals(Outcome.LOCKED, result(settings.copy(whenLocked = false)))
    val off = DeviceState(locked = true, screenOn = false)
    assertEquals(Outcome.SCREEN_OFF, result(settings, off))
    assertEquals(Outcome.READ, result(settings.copy(whenScreenOff = true), off))
    assertEquals(Outcome.APP_IGNORED, result(settings.copy(otherApps = AppMode.IGNORE)))
    assertEquals(Outcome.BLOCKED_WORD, result(settings.copy(blockedWords = listOf(TextMatch("riêng")))))
  }
}
