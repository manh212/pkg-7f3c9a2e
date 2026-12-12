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

package com.google.android.accessibility.talkback.focusmanagement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link FocusProcessorForLogicalNavigation.SwipeStepTracker}. */
@RunWith(JUnit4.class)
public final class SwipeStepTrackerTest {

  @Test
  public void tracksDesiredVsConfirmedSteps() {
    FocusProcessorForLogicalNavigation.SwipeStepTracker tracker =
        new FocusProcessorForLogicalNavigation.SwipeStepTracker();
    assertEquals(1, tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1000L));
    assertEquals(2, tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1050L));
    assertEquals(3, tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1100L));
    tracker.confirmStep(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1120L);
    assertEquals(2, tracker.pendingSteps());
    tracker.confirmStep(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1140L);
    assertEquals(1, tracker.pendingSteps());
    assertFalse(tracker.isStaleCallback(7, TraversalStrategy.SEARCH_FOCUS_FORWARD));
  }

  @Test
  public void directionReversalAndWindowChangeFlagStaleCallbacks() {
    FocusProcessorForLogicalNavigation.SwipeStepTracker tracker =
        new FocusProcessorForLogicalNavigation.SwipeStepTracker();
    tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1000L);
    tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_FORWARD, 1050L);
    assertEquals(2, tracker.pendingSteps());

    // Reverse direction resets pending count to 1 and marks forward callbacks stale.
    assertEquals(1, tracker.recordSwipe(7, TraversalStrategy.SEARCH_FOCUS_BACKWARD, 1100L));
    assertTrue(tracker.isStaleCallback(7, TraversalStrategy.SEARCH_FOCUS_FORWARD));
    assertFalse(tracker.isStaleCallback(7, TraversalStrategy.SEARCH_FOCUS_BACKWARD));

    // Window change resets and flags previous window callbacks stale.
    assertEquals(1, tracker.recordSwipe(9, TraversalStrategy.SEARCH_FOCUS_BACKWARD, 1150L));
    assertTrue(tracker.isStaleCallback(7, TraversalStrategy.SEARCH_FOCUS_BACKWARD));
    assertFalse(tracker.isStaleCallback(9, TraversalStrategy.SEARCH_FOCUS_BACKWARD));
  }
}
