package com.google.android.accessibility.talkback.remotecontrol

import android.text.SpannableString
import android.text.Spanned
import android.text.style.LocaleSpan
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class RemoteSpeechLocaleTest {
  @Test
  fun resolveSpeechLanguageTag_prefersExplicitLocaleSpan() {
    val spanned = SpannableString("你好").apply {
      setSpan(LocaleSpan(Locale.CHINA), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    assertEquals("zh-CN", RemoteControlManager.resolveSpeechLanguageTag(spanned))
  }

  @Test
  fun wrapWithLanguageTag_attachesLocaleSpanForValidTags() {
    val english = RemoteControlManager.wrapWithLanguageTag("Hello", "en-US") as Spanned
    val englishSpans = english.getSpans(0, english.length, LocaleSpan::class.java)
    assertEquals(1, englishSpans.size)
    assertEquals("en-US", englishSpans[0].locale?.toLanguageTag())

    val chinese = RemoteControlManager.wrapWithLanguageTag("你好", "zh-CN") as Spanned
    val chineseSpans = chinese.getSpans(0, chinese.length, LocaleSpan::class.java)
    assertEquals(1, chineseSpans.size)
    assertEquals("zh-CN", chineseSpans[0].locale?.toLanguageTag())
  }

  @Test
  fun wrapWithLanguageTag_leavesTextUnwrappedWhenMissingOrUndefined() {
    assertTrue(RemoteControlManager.wrapWithLanguageTag("Xin chào", null) is String)
    assertTrue(RemoteControlManager.wrapWithLanguageTag("Xin chào", "") is String)
    assertTrue(RemoteControlManager.wrapWithLanguageTag("Xin chào", "   ") is String)
    assertTrue(RemoteControlManager.wrapWithLanguageTag("Xin chào", "und") is String)
  }
}
