package com.google.android.accessibility.talkback.compositor.rule;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ImmediateClickCueDeduplicationTest {

  @Test
  public void clickCueConsumedOnceWithinWindow() {
    EventTypeViewClickedFeedbackRule.markImmediateClickCue(1000L);
    assertTrue(EventTypeViewClickedFeedbackRule.consumeImmediateClickCue(1150L));
    assertFalse(EventTypeViewClickedFeedbackRule.consumeImmediateClickCue(1200L));
  }

  @Test
  public void clickCueExpiresAfterWindow() {
    EventTypeViewClickedFeedbackRule.markImmediateClickCue(1000L);
    assertFalse(EventTypeViewClickedFeedbackRule.consumeImmediateClickCue(1400L));
  }

  @Test
  public void longClickCueConsumedOnceWithinWindow() {
    EventTypeViewLongClickedFeedbackRule.markImmediateLongClickCue(2000L);
    assertTrue(EventTypeViewLongClickedFeedbackRule.consumeImmediateLongClickCue(2150L));
    assertFalse(EventTypeViewLongClickedFeedbackRule.consumeImmediateLongClickCue(2200L));
  }

  @Test
  public void longClickCueExpiresAfterWindow() {
    EventTypeViewLongClickedFeedbackRule.markImmediateLongClickCue(2000L);
    assertFalse(EventTypeViewLongClickedFeedbackRule.consumeImmediateLongClickCue(2400L));
  }
}
