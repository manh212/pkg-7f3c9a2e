package com.google.android.accessibility.talkback.assistantvoice

import org.junit.Assert.*
import org.junit.Test

class AssistantPlaybackProgressTest {
  @Test fun queuedFramesAreNotFinishedUntilThePlaybackHeadReachesThem() {
    val progress = AssistantPlaybackProgress()
    progress.wrote(24000)
    assertFalse(progress.isDrained(0))
    assertFalse(progress.isDrained(23999))
    assertTrue(progress.isDrained(24000))
    progress.wrote(12000)
    assertFalse(progress.isDrained(24000))
    assertTrue(progress.isDrained(36000))
  }

  @Test fun playbackHeadIsUnsignedAndCanWrap() {
    val progress = AssistantPlaybackProgress()
    progress.wrote(Int.MAX_VALUE)
    progress.wrote(Int.MAX_VALUE)
    progress.wrote(20)
    assertFalse(progress.isDrained(Int.MAX_VALUE))
    assertFalse(progress.isDrained(-1))
    assertFalse(progress.isDrained(17))
    assertTrue(progress.isDrained(18))
  }

  @Test fun flushingStartsANewPlaybackTimeline() {
    val progress = AssistantPlaybackProgress()
    progress.wrote(48000)
    assertFalse(progress.isDrained(12000))
    progress.reset()
    progress.wrote(960)
    assertFalse(progress.isDrained(0))
    assertTrue(progress.isDrained(960))
  }
}
