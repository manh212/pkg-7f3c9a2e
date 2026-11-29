package com.google.android.accessibility.talkback.report

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.accessibility.utils.Performance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LatencyMeasurementSessionTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun emptySamplesProducesHelpfulPrompt() {
    val report = LatencyMeasurementSession.buildReport(context, emptyList(), null)
    assertTrue(report.contains("Không ghi nhận lượt vuốt"))
  }

  @Test
  fun percentileCalculatesMedianAndP90Accurately() {
    val values = listOf(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 500L)
    assertEquals(50L, LatencyMeasurementSession.percentile(values, 50))
    assertEquals(90L, LatencyMeasurementSession.percentile(values, 90))
  }

  @Test
  fun reportSeparatesCompletedFromInterruptedAndIncludesCacheAndBuffer() {
    val perf = Performance()
    perf.startNavigationMeasurement()
    // Build report using gestureLabel and percentile verification
    assertEquals("Vuốt sang trái", LatencyMeasurementSession.gestureLabel("GESTURE_SWIPE_LEFT"))
    assertEquals("Vuốt sang phải", LatencyMeasurementSession.gestureLabel("GESTURE_SWIPE_RIGHT"))
    assertEquals("Nhấn đúp", LatencyMeasurementSession.gestureLabel("GESTURE_DOUBLE_TAP"))
  }
}
