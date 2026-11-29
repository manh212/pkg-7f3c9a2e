package com.google.android.accessibility.talkback.report

import android.content.Context
import com.google.android.accessibility.talkback.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LatencyMeasurementSessionTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun emptySamplesProducesHelpfulPrompt() {
    val report = LatencyMeasurementSession.buildReport(context, emptyList())
    assertEquals(context.getString(R.string.message_latency_report_no_gestures), report)
  }

  @Test
  fun missingContextProducesNoReport() {
    assertEquals("", LatencyMeasurementSession.buildReport(null, emptyList()))
  }
}
