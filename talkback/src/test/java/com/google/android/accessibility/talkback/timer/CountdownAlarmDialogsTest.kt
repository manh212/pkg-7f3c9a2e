package com.google.android.accessibility.talkback.timer

import android.content.Context
import android.os.SystemClock
import com.google.android.accessibility.utils.Performance
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CountdownAlarmDialogsTest {

  private val context: Context
    get() = RuntimeEnvironment.getApplication()

  @After
  fun tearDown() {
    CountdownAlarm.save(context, emptyList())
  }

  @Test
  fun showRunning_fromNonActivityContextWithRunningAlarm_opensDialogWithoutCrash() {
    CountdownAlarm.add(context, "Uống nước", 60_000L)
    val eventId =
      Performance.EventId(SystemClock.uptimeMillis(), Performance.EVENT_TYPE_ACCESSIBILITY, 0)

    CountdownAlarmDialogs.showRunning(context, speaker = null, eventId = eventId)

    val dialog = ShadowDialog.getLatestDialog()
    assertNotNull(dialog)
    assertTrue(dialog.isShowing)
  }

  @Test
  fun countdownAlarmDialogActivity_launchesAddDialogWithoutCrash() {
    val controller = Robolectric.buildActivity(CountdownAlarmDialogActivity::class.java).setup()
    val activity = controller.get()
    assertNotNull(activity)
    val dialog = ShadowDialog.getLatestDialog()
    assertNotNull(dialog)
    assertTrue(dialog.isShowing)
  }

  @Test
  fun showRunning_withNullEventId_doesNotCrash() {
    CountdownAlarm.add(context, "Nghỉ mắt", 60_000L)

    CountdownAlarmDialogs.showRunning(context, speaker = null, eventId = null)

    val dialog = ShadowDialog.getLatestDialog()
    assertNotNull(dialog)
    assertTrue(dialog.isShowing)
  }

  @Test
  fun showAdd_withNullEventId_doesNotCrash() {
    CountdownAlarmDialogs.showAdd(context, speaker = null, eventId = null)
  }
}
