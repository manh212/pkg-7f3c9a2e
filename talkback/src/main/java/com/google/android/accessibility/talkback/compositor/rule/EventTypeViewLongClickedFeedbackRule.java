/*
 * Copyright (C) 2023 Google Inc.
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
package com.google.android.accessibility.talkback.compositor.rule;

import static com.google.android.accessibility.talkback.compositor.Compositor.EVENT_TYPE_VIEW_LONG_CLICKED;

import android.os.SystemClock;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.compositor.Compositor.HandleEventOptions;
import com.google.android.accessibility.talkback.compositor.EventFeedback;
import com.google.android.accessibility.talkback.compositor.TalkBackFeedbackProvider;
import java.util.Map;
import java.util.function.Function;

/**
 * Event feedback rules for {@link EVENT_TYPE_VIEW_LONG_CLICKED} event. These rules will provide the
 * event feedback output function by inputting the {@link HandleEventOptions} and outputting {@link
 * EventFeedback}.
 */
public class EventTypeViewLongClickedFeedbackRule {

  private static final long IMMEDIATE_CUE_WINDOW_MS = 400L;
  private static volatile long lastImmediateLongClickCueMs = -1L;

  public static void markImmediateLongClickCue(long uptimeMs) {
    lastImmediateLongClickCueMs = uptimeMs;
  }

  static boolean consumeImmediateLongClickCue(long uptimeMs) {
    long marked = lastImmediateLongClickCueMs;
    if (marked >= 0L && uptimeMs - marked < IMMEDIATE_CUE_WINDOW_MS) {
      lastImmediateLongClickCueMs = -1L;
      return true;
    }
    return false;
  }

  /**
   * Adds the feedback rules to the provided event feedback rules map. So {@link
   * TalkBackFeedbackProvider} can provide the event feedback by the rules.
   *
   * @param eventFeedbackRules the event feedback rules
   */
  public static void addFeedbackRule(
      Map<Integer, Function<HandleEventOptions, EventFeedback>> eventFeedbackRules) {
    eventFeedbackRules.put(
        EVENT_TYPE_VIEW_LONG_CLICKED,
        (eventOptions) -> {
          boolean skipCue = consumeImmediateLongClickCue(SystemClock.uptimeMillis());
          return EventFeedback.builder()
              .setEarcon(skipCue ? -1 : R.raw.long_clicked)
              .setHaptic(skipCue ? -1 : R.array.view_long_clicked_pattern)
              .build();
        });
  }
}
