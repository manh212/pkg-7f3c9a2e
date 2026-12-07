package com.google.android.accessibility.talkback.assistantvoice

internal class AssistantPlaybackProgress {
  private var writtenFrames = 0L
  private var previousHead = 0L
  private var headWraps = 0L

  fun wrote(frames: Int) {
    require(frames >= 0)
    writtenFrames += frames
  }

  fun isDrained(playbackHead: Int): Boolean {
    val head = playbackHead.toLong() and 0xffffffffL
    if (head < previousHead) headWraps++
    previousHead = head
    return (headWraps shl 32) + head >= writtenFrames
  }

  fun reset() {
    writtenFrames = 0
    previousHead = 0
    headWraps = 0
  }
}
