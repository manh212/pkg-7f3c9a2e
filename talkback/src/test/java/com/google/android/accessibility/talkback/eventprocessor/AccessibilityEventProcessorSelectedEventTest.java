/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.eventprocessor;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.android.accessibility.talkback.eventprocessor.AccessibilityEventProcessor.RecentSelectedTracker;
import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.Role;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class AccessibilityEventProcessorSelectedEventTest {

  @Test
  public void hasSelectedAnnouncementText_detectsEmptyVsNonEmpty() {
    assertFalse(AccessibilityEventProcessor.hasSelectedAnnouncementText(null, null));
    assertFalse(
        AccessibilityEventProcessor.hasSelectedAnnouncementText("   ", Collections.emptyList()));
    assertFalse(
        AccessibilityEventProcessor.hasSelectedAnnouncementText(
            "", Arrays.asList("", "  ", null)));
    assertTrue(
        AccessibilityEventProcessor.hasSelectedAnnouncementText(
            "Đoạn chat, Tab 1/5", Collections.emptyList()));
    assertTrue(
        AccessibilityEventProcessor.hasSelectedAnnouncementText(
            null, Collections.singletonList("Hoàng Thế Vũ")));
  }

  @Test
  public void recentSelectedTracker_dedupesAlternatingEventsWithinWindow() {
    RecentSelectedTracker tracker = new RecentSelectedTracker(2000L, 8);
    assertFalse(tracker.recordAndCheckRepeated("sig-chat-row", 1000L));
    assertFalse(tracker.recordAndCheckRepeated("sig-tab-1", 1200L));
    assertTrue(tracker.recordAndCheckRepeated("sig-chat-row", 1500L));
    assertTrue(tracker.recordAndCheckRepeated("sig-tab-1", 1800L));
    // Still suppressed because each repeat refreshes the timestamp.
    assertTrue(tracker.recordAndCheckRepeated("sig-tab-1", 3200L));
    // Allowed again once the window expires cleanly.
    assertFalse(tracker.recordAndCheckRepeated("sig-chat-row", 4000L));
  }

  @Test
  public void unsolicitedMessengerSelectedEvent_dropsNullSourceAndViewGroupChatRows() {
    // Messenger fires TYPE_VIEW_SELECTED with eventSourceNode=null and ViewGroup className.
    assertTrue(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_NONE, "android.view.ViewGroup", false, -1, -1));
    assertTrue(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_TAB_BAR, "android.view.ViewGroup", false, -1, -1));
    assertTrue(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_BUTTON, "android.widget.Button", false, -1, -1));
  }

  @Test
  public void unsolicitedMessengerSelectedEvent_keepsInteractiveControlsAndOtherApps() {
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_SEEK_CONTROL, "android.widget.SeekBar", false, -1, -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_NONE, "android.widget.SeekBar", false, -1, -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca",
            Role.ROLE_PROGRESS_BAR,
            "android.widget.ProgressBar",
            false,
            -1,
            -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_EDIT_TEXT, "android.widget.EditText", false, -1, -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_NONE, "android.widget.Spinner", false, -1, -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_NONE, "android.view.ViewGroup", true, -1, -1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.facebook.orca", Role.ROLE_NONE, "android.view.ViewGroup", false, 5, 1));
    assertFalse(
        AccessibilityEventProcessor.isUnsolicitedMessengerSelectedEvent(
            "com.whatsapp", Role.ROLE_NONE, "android.view.ViewGroup", false, -1, -1));
  }

  @Test
  public void blockedMessengerNewMessagePhrase_blocksVietnameseAndEnglishAutoEvents() {
    assertTrue(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_ANNOUNCEMENT,
            null,
            Collections.singletonList("Tin nhắn mới từ Hoàng Thế Vũ")));
    assertTrue(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_VIEW_SELECTED,
            "Có  tin nhắn mới từ   một người khác",
            Collections.emptyList()));
    assertTrue(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
            null,
            Collections.singletonList("New message from Alice")));
    assertTrue(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            "Tin nhắn mới từ người lạ",
            null));
  }

  @Test
  public void blockedMessengerNewMessagePhrase_keepsFocusEventsAndOtherApps() {
    assertFalse(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
            "Tin nhắn mới từ Hoàng Thế Vũ",
            Collections.emptyList()));
    assertFalse(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.zing.zalo",
            AccessibilityEvent.TYPE_ANNOUNCEMENT,
            "Tin nhắn mới từ Hoàng Thế Vũ",
            Collections.emptyList()));
    assertFalse(
        AccessibilityEventProcessor.isBlockedMessengerNewMessagePhrase(
            "com.facebook.orca",
            AccessibilityEvent.TYPE_VIEW_SELECTED,
            "Đoạn chat",
            Collections.emptyList()));
  }
}
