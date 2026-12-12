/*
 * Copyright (C) 2026 The SandFly Authors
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

package com.google.android.accessibility.talkback.feedbackpolicy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link ScreenFeedbackManager.TransitionSpeechDeduplicator}. */
@RunWith(JUnit4.class)
public final class TransitionSpeechDeduplicatorTest {

  @Test
  public void suppressesIdenticalAutomaticSpeechInSameTransition() {
    ScreenFeedbackManager.TransitionSpeechDeduplicator dedup =
        new ScreenFeedbackManager.TransitionSpeechDeduplicator();
    assertFalse(dedup.shouldSuppress(10L, 5, "Settings", false, false, 1000L));
    assertTrue(dedup.shouldSuppress(10L, 5, "  settings  ", false, false, 1250L));
  }

  @Test
  public void allowsDifferentTextOrNewTransitionOrExpiredWindow() {
    ScreenFeedbackManager.TransitionSpeechDeduplicator dedup =
        new ScreenFeedbackManager.TransitionSpeechDeduplicator();
    assertFalse(dedup.shouldSuppress(10L, 5, "Settings", false, false, 1000L));
    assertFalse(dedup.shouldSuppress(10L, 5, "Network & internet", false, false, 1100L));
    assertFalse(dedup.shouldSuppress(11L, 5, "Network & internet", false, false, 1200L));
    assertFalse(dedup.shouldSuppress(11L, 5, "Network & internet", false, false, 1900L));
  }

  @Test
  public void neverSuppressesUserInitiatedOrImportantAlerts() {
    ScreenFeedbackManager.TransitionSpeechDeduplicator dedup =
        new ScreenFeedbackManager.TransitionSpeechDeduplicator();
    assertFalse(dedup.shouldSuppress(10L, 5, "Alert", false, false, 1000L));
    assertFalse(dedup.shouldSuppress(10L, 5, "Alert", false, true, 1050L));
    assertFalse(dedup.shouldSuppress(10L, 5, "Alert", true, false, 1060L));
    // User navigation clears prior transition dedup state.
    assertFalse(dedup.shouldSuppress(10L, 5, "Alert", false, false, 1070L));
  }
}
