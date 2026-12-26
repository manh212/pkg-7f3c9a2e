package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class MeridianTutorialActivityTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val prefs get() = SharedPreferencesUtils.getSharedPreferences(context)

  @Before fun prepare() {
    FormFactorUtils.initialize(context)
    prefs.edit().remove("meridian.basic.step.v2").apply()
  }

  @After fun reset() {
    TutorialHooks.listener = null
  }

  private fun open(help: Boolean = false) = Robolectric.buildActivity(
    MeridianTutorialActivity::class.java, MeridianTutorialActivity.intent(context, openMap = help)
  ).setup()

  private fun views(view: View): List<View> = if (view is ViewGroup)
    (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else listOf(view)

  private fun buttons(activity: MeridianTutorialActivity) =
    views(activity.window.decorView).filterIsInstance<Button>().filter { it.visibility == View.VISIBLE }

  private fun names(activity: MeridianTutorialActivity) = buttons(activity).map {
    val node = it.createAccessibilityNodeInfo()
    assertTrue(node.contentDescription.isNullOrEmpty())
    node.text.toString()
  }

  @Test fun initialScreenHasOnePracticeTargetAndThreeNavigationActions() {
    val controller = open()
    val activity = controller.get()
    assertEquals(listOf("Đồng hồ", "Trước", "Tiếp theo", "Đóng"), names(activity))
    assertFalse(buttons(activity)[2].isEnabled)
    val event = MotionEvent.obtain(10, 10, MotionEvent.ACTION_DOWN, 2f, 2f, 0)
    val clock = buttons(activity).first()
    clock.dispatchTouchEvent(event)
    event.recycle()
    shadowOf(Looper.getMainLooper()).idle()
    assertSame(clock, buttons(activity).first())
    assertEquals("core_touch_safety/1", prefs.getString("meridian.basic.step.v2", null))
    buttons(activity).first().performClick()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf("Trước", "Tiếp theo", "Đóng"), names(activity))
    assertTrue(buttons(activity)[1].isEnabled)
    buttons(activity)[1].performClick()
    assertEquals(listOf("Điện thoại", "Tin nhắn", "Danh bạ"), names(activity).take(3))
    buttons(activity).last().performClick()
    assertTrue(activity.isFinishing)
    controller.pause().stop().destroy()
  }

  @Test fun directoryShowsOnlyTheBasicCourseAndFourteenTopics() {
    val controller = open(true)
    val activity = controller.get()
    val expected = listOf("Hướng dẫn cơ bản") + Topic.values().map { it.title }
    assertEquals(expected, names(activity))
    buttons(activity).first().performClick()
    buttons(activity).last().performClick()
    assertEquals(expected, names(activity))
    buttons(activity).first { it.text == Topic.CALL.title }.performClick()
    assertEquals(listOf("Cài đặt cuộc gọi", "Đóng"), names(activity))
    activity.onBackPressedDispatcher.onBackPressed()
    assertEquals(expected, names(activity))
    controller.pause().stop().destroy()
  }

  @Test fun resumeShowsOnlyOneOfTheFiveExamples() {
    for (index in 0..4) {
      prefs.edit().putString("meridian.basic.step.v2", "core_up_down_unified/$index").apply()
      val controller = open()
      val activity = controller.get()
      val targets = views(activity.window.decorView)
      assertEquals(index == 1, targets.any { it is SeekBar })
      val labels = targets.filterIsInstance<TextView>().map { it.text.toString() }
      assertEquals(index == 0, "Hẹn lúc ba giờ" in labels)
      assertEquals(index == 2, "Minh. Hẹn gặp lúc ba giờ." in labels)
      assertEquals(index == 3, "Lan đang gọi" in labels)
      assertEquals(index == 4, "Ký tự" in labels)
      buttons(activity).last().performClick()
      controller.pause().stop().destroy()
    }
  }

  @Test fun returningToAnAssignedGestureShowsOnlyOneCloseAction() {
    val keys = listOf("meridian.tutorial.binding", "meridian.tutorial.binding.label",
      "meridian.tutorial.binding.inherited", "test.empty.gesture")
    val menu = context.getString(com.google.android.accessibility.talkback.R.string.shortcut_value_talkback_breakout)
    prefs.edit().putString(keys[0], keys[3]).putString(keys[1], "Vuốt mẫu")
      .putBoolean(keys[2], true).putString(keys[3], menu).apply()
    val controller = open(true)
    try {
      val activity = controller.get()
      buttons(activity).first { it.text == Topic.GESTURE.title }.performClick()
      assertEquals(listOf("Gỡ cử chỉ Vuốt mẫu", "Đóng"), names(activity))
      buttons(activity).first().performClick()
      assertEquals(listOf("Đóng"), names(activity))
      assertFalse(prefs.contains(keys[3]))
    } finally {
      controller.pause().stop().destroy()
      val edit = prefs.edit()
      keys.forEach { edit.remove(it) }
      edit.apply()
    }
  }
}
