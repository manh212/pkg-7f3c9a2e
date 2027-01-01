package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TikTokOverlayKeyboardGuardTest {

  @Test
  public void overlayExplorationYieldsToKeyboardEvenWithoutAccessibleRoot() {
    AccessibilityWindowInfo video = window(
        AccessibilityWindowInfo.TYPE_APPLICATION, new Rect(0, 0, 1080, 2067));
    AccessibilityWindowInfo keyboard = window(
        AccessibilityWindowInfo.TYPE_INPUT_METHOD, new Rect(0, 1454, 1080, 2340));
    AccessibilityWindowInfo systemBar = window(
        AccessibilityWindowInfo.TYPE_SYSTEM, new Rect(0, 2220, 1080, 2340));

    assertFalse(TalkBackService.hasInputMethodWindow(List.of(video, systemBar)));
    assertTrue(TalkBackService.hasInputMethodWindow(List.of(video, keyboard, systemBar)));
    assertFalse(TalkBackService.hasInputMethodWindow(List.of(video, systemBar)));
  }

  @Test
  public void floatingOrOpeningKeyboardStillDisablesVirtualOverlay() {
    AccessibilityWindowInfo keyboard = window(
        AccessibilityWindowInfo.TYPE_INPUT_METHOD, new Rect(200, 1000, 800, 1600));
    assertTrue(TalkBackService.hasInputMethodWindow(List.of(keyboard)));

    shadowOf(keyboard).setBoundsInScreen(new Rect());
    assertTrue(TalkBackService.hasInputMethodWindow(Arrays.asList(null, keyboard)));
    assertFalse(TalkBackService.hasInputMethodWindow(List.of()));
    assertFalse(TalkBackService.hasInputMethodWindow(null));
  }

  private static AccessibilityWindowInfo window(int type, Rect bounds) {
    AccessibilityWindowInfo window = new AccessibilityWindowInfo();
    shadowOf(window).setType(type);
    shadowOf(window).setBoundsInScreen(bounds);
    return window;
  }
}
