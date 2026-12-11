/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.gesture

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.TalkBackService
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TapTextSequenceRunnerTest {

  private val context: Application = RuntimeEnvironment.getApplication()

  class FakeService : TalkBackService() {
    var root: AccessibilityNodeInfo? = null
    override fun getRootInActiveWindow(): AccessibilityNodeInfo? = root
    override fun onCreate() {}
  }

  private val service: FakeService by lazy {
    Robolectric.buildService(FakeService::class.java).create().get()
  }

  @After
  fun tearDown() {
    TapTextSequenceRunner.stopAll()
  }

  @Test
  fun multiLineEncodingPreservesDuplicatesAndParsesCleanly() {
    val encoded = TapTextActions.valueOf(
      listOf("Cài đặt bổ sung", "Tiếp tục", "Tiếp tục"),
      longPress = false,
    )
    assertEquals("TAP_TEXT:TAP:Cài đặt bổ sung\nTiếp tục\nTiếp tục", encoded)
    assertTrue(TapTextActions.isAction(encoded))
    assertEquals(
      TapTextActions.Parsed(listOf("Cài đặt bổ sung", "Tiếp tục", "Tiếp tục"), longPress = false),
      TapTextActions.parse(encoded),
    )
    assertEquals(
      "Tự nhấn nhiều bước: 'Cài đặt bổ sung → Tiếp tục → Tiếp tục'",
      TapTextActions.label(context, encoded),
    )
  }

  @Test
  fun multiLineLongPressEncodingAndLegacySeqParse() {
    val encoded = TapTextActions.valueOf(listOf("Menu", "Xóa"), longPress = true)
    assertEquals("TAP_TEXT:LONG:Menu\nXóa", encoded)
    assertEquals(
      TapTextActions.Parsed(listOf("Menu", "Xóa"), longPress = true),
      TapTextActions.parse(encoded),
    )
    assertEquals(
      TapTextActions.Parsed(listOf("Menu", "Xóa"), longPress = true),
      TapTextActions.parse("TAP_TEXT:SEQ_LONG:Menu\nXóa"),
    )
    assertEquals(
      "Tự nhấn nhiều bước (nhấn giữ bước cuối): 'Menu → Xóa'",
      TapTextActions.label(context, encoded),
    )
  }

  @Test
  fun extractCleanRecordLabelPrefersTitleChildOverDynamicSubtitle() {
    val row = node(clickable = true)
    val title = node(text = "Wi-Fi", viewId = "android:id/title")
    val summary = node(text = "Đã kết nối HomeNet_5G", viewId = "android:id/summary")
    add(row, title, summary)
    sealAll(row, title, summary)

    assertEquals("Wi-Fi", TapTextSequenceRunner.extractCleanRecordLabel(row))
  }

  @Test
  fun findStepNodeDoesNotBlindlyClickWrongNodeSharingViewId() {
    val root = node()
    val wrongItem = node(text = "Giới thiệu điện thoại", viewId = "android:id/title", clickable = true)
    add(root, wrongItem)
    sealAll(root, wrongItem)

    val found = TapTextSequenceRunner.findStepNodeInRoots(
      listOf(root),
      TapTextSequenceRunner.Step("android:id/title", "Cài đặt bổ sung"),
    )
    assertNull(found)
  }

  @Test
  fun findStepNodeMatchesRowWithDynamicSubtitle() {
    val root = node()
    val row = node(clickable = true)
    val title = node(text = "Cài đặt bổ sung", viewId = "android:id/title")
    val summary = node(text = "Ngôn ngữ, ngày giờ", viewId = "android:id/summary")
    add(row, title, summary)
    add(root, row)
    sealAll(root, row, title, summary)

    val found = TapTextSequenceRunner.findStepNodeInRoots(
      listOf(root),
      TapTextSequenceRunner.Step("android:id/title", "Cài đặt bổ sung Ngôn ngữ, ngày giờ"),
    )
    assertNotNull(found)
  }

  @Test
  fun multiStepRunnerAutoScrollsRecyclerViewToFindOffscreenSettingsItem() {
    // Page 1: Settings list showing top items only ("Cài đặt bổ sung" is off-screen).
    var page = 1
    var step1Clicks = 0
    var step2Clicks = 0
    var scrollCount = 0

    fun buildPage1(nextPage: () -> AccessibilityNodeInfo): AccessibilityNodeInfo {
      val root = node(pkg = "com.android.settings")
      val list = node(pkg = "com.android.settings", scrollable = true)
      val item1 = node(pkg = "com.android.settings", text = "Giới thiệu điện thoại", clickable = true)
      val item2 = node(pkg = "com.android.settings", text = "Thanh thông báo & trạng thái", clickable = true)
      add(list, item1, item2)
      add(root, list)
      sealAll(root, list, item1, item2)
      Shadows.shadowOf(list).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
          scrollCount++
          page = 2
          service.root = nextPage()
          true
        } else {
          false
        }
      }
      return root
    }

    fun buildPage3(): AccessibilityNodeInfo {
      val root = node(pkg = "com.android.settings")
      val row = node(pkg = "com.android.settings", clickable = true)
      val lang = node(pkg = "com.android.settings", text = "Ngôn ngữ và nhập liệu")
      add(row, lang)
      add(root, row)
      sealAll(root, row, lang)
      Shadows.shadowOf(row).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_CLICK) {
          step2Clicks++
          true
        } else {
          false
        }
      }
      return root
    }

    fun buildPage2(): AccessibilityNodeInfo {
      val root = node(pkg = "com.android.settings")
      val list = node(pkg = "com.android.settings", scrollable = true)
      val row = node(pkg = "com.android.settings", clickable = true)
      val title = node(pkg = "com.android.settings", text = "Cài đặt bổ sung", viewId = "android:id/title")
      add(row, title)
      add(list, row)
      add(root, list)
      sealAll(root, list, row, title)
      Shadows.shadowOf(row).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_CLICK) {
          step1Clicks++
          page = 3
          service.root = buildPage3()
          true
        } else {
          false
        }
      }
      return root
    }

    service.root = buildPage1 { buildPage2() }
    val started = TapTextActions.perform(
      service,
      TapTextActions.valueOf(listOf("Cài đặt bổ sung", "Ngôn ngữ và nhập liệu"), longPress = false),
    )
    assertTrue(started)

    val looper = Shadows.shadowOf(Looper.getMainLooper())
    repeat(15) {
      looper.idleFor(Duration.ofMillis(300))
    }

    assertEquals(1, scrollCount)
    assertEquals(1, step1Clicks)
    assertEquals(1, step2Clicks)
    assertEquals(3, page)
    assertFalse(TapTextSequenceRunner.isPlaying())
  }

  @Test
  fun recordAnywhereCapturesUserClicksAndDeduplicatesRapidEvents() {
    var result: List<TapTextSequenceRunner.Step>? = null
    TapTextSequenceRunner.startRecordingAnywhere(service, targetPkg = null) { steps ->
      result = steps
    }
    assertTrue(TapTextSequenceRunner.isRecording())

    val btn1 = node(pkg = "com.android.settings", text = "Cài đặt bổ sung", viewId = "android:id/title", clickable = true)
    val btn2 = node(pkg = "com.android.settings", text = "Ngôn ngữ và nhập liệu", clickable = true)
    sealAll(btn1, btn2)

    TapTextSequenceRunner.onUserClick(btn1)
    // Duplicate event for the same tap within 350ms must be ignored.
    TapTextSequenceRunner.onUserClick(btn1)
    TapTextSequenceRunner.onUserClick(btn2)

    TapTextSequenceRunner.finishRecording()
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    assertFalse(TapTextSequenceRunner.isRecording())
    assertEquals(
      listOf(
        TapTextSequenceRunner.Step("android:id/title", "Cài đặt bổ sung"),
        TapTextSequenceRunner.Step("", "Ngôn ngữ và nhập liệu"),
      ),
      result,
    )
  }

  private fun node(
    pkg: String = "com.example.app",
    text: String? = null,
    viewId: String? = null,
    clickable: Boolean = false,
    scrollable: Boolean = false,
  ): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
    packageName = pkg
    this.text = text
    viewIdResourceName = viewId
    isVisibleToUser = true
    isEnabled = true
    isClickable = clickable
    isScrollable = scrollable
    if (scrollable) {
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    setBoundsInScreen(Rect(0, 0, 1080, 200))
  }

  private fun add(parent: AccessibilityNodeInfo, vararg children: AccessibilityNodeInfo) {
    for (child in children) {
      Shadows.shadowOf(parent).addChild(child)
    }
  }

  private fun sealAll(vararg nodes: AccessibilityNodeInfo) {
    for (node in nodes) {
      ReflectionHelpers.callInstanceMethod<Unit>(
        node,
        "setSealed",
        ClassParameter.from(Boolean::class.javaPrimitiveType, true),
      )
    }
  }
}
