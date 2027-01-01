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
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package com.google.android.accessibility.talkback.selector;

import static com.google.android.accessibility.talkback.selector.SelectorController.keepsReadingControlInWebContent;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.MessengerAccessibilityHelper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;
import com.google.android.accessibility.test.FlaggedNodeShadow;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = FlaggedNodeShadow.class)
public class SelectorControllerTest {

  @Test
  public void focusInsideWebView_keepsReadingControl() {
    assertTrue(keepsReadingControlInWebContent(webChildNode()));
  }

  @Test
  public void focusOnWebViewItself_keepsReadingControl() {
    assertTrue(keepsReadingControlInWebContent(webViewNode()));
  }

  @Test
  public void focusOnEditableWebText_allowsContextualReadingControl() {
    AccessibilityNodeInfo input = node(webViewNode(), "android.widget.EditText");
    input.setEditable(true);
    assertFalse(keepsReadingControlInWebContent(input));
  }

  @Test
  public void focusOutsideWebContent_doesNotKeepReadingControl() {
    AccessibilityNodeInfo root = node(null, "android.widget.FrameLayout");
    AccessibilityNodeInfo button = node(root, "android.widget.Button");
    assertFalse(keepsReadingControlInWebContent(button));
  }

  @Test
  public void chromeWebActionsNodeWithoutWebViewAncestor_keepsReadingControl() {
    AccessibilityNodeInfo root = node(null, "android.widget.FrameLayout");
    AccessibilityNodeInfo link = node(root, "android.view.View");
    link.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
    seal(root, link);
    assertTrue(keepsReadingControlInWebContent(link));
  }

  @Test
  public void chromeRoleNodeOrDescendantWithoutWebViewAncestor_keepsReadingControl() {
    AccessibilityNodeInfo root = node(null, "android.widget.FrameLayout");
    AccessibilityNodeInfo webContainer = node(root, "android.view.View");
    webContainer.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "rootWebArea");
    AccessibilityNodeInfo childText = node(webContainer, "android.widget.TextView");
    assertTrue(keepsReadingControlInWebContent(webContainer));
    assertTrue(keepsReadingControlInWebContent(childText));
  }

  @Test
  public void messengerReplyPlaceholderRecoversTheEditingFocus() {
    AccessibilityNodeInfo placeholder = messengerNode("android.view.ViewGroup");
    AccessibilityNodeInfo editor = messengerNode("android.widget.EditText");
    editor.setEditable(true);
    editor.setFocused(true);

    assertTrue(
        SelectorController.shouldRecoverMessengerReplyFocus(
            AccessibilityNodeInfoCompat.wrap(placeholder),
            AccessibilityNodeInfoCompat.wrap(placeholder),
            AccessibilityNodeInfoCompat.wrap(editor),
            450L,
            editor.getWindowId()));
  }

  @Test
  public void messengerReplyRecoveryRejectsStaleOrUnrelatedFocus() {
    AccessibilityNodeInfo placeholder = messengerNode("android.view.ViewGroup");
    AccessibilityNodeInfo editor = messengerNode("android.widget.EditText");
    editor.setEditable(true);
    editor.setFocused(true);
    AccessibilityNodeInfoCompat target = AccessibilityNodeInfoCompat.wrap(placeholder);
    AccessibilityNodeInfoCompat input = AccessibilityNodeInfoCompat.wrap(editor);
    int windowId = editor.getWindowId();

    assertFalse(
        SelectorController.shouldRecoverMessengerReplyFocus(target, target, input, 1500L, windowId));
    assertFalse(
        SelectorController.shouldRecoverMessengerReplyFocus(
            target,
            AccessibilityNodeInfoCompat.wrap(messengerNode("android.widget.Button")),
            input,
            150L,
            windowId));
    placeholder.setContentDescription("Chọn cảm xúc");
    assertFalse(
        SelectorController.shouldRecoverMessengerReplyFocus(target, target, input, 150L, windowId));
    placeholder.setContentDescription(null);
    editor.setFocused(false);
    assertFalse(
        SelectorController.shouldRecoverMessengerReplyFocus(target, target, input, 150L, windowId));
    editor.setFocused(true);
    editor.setPackageName("com.other.app");
    assertFalse(
        SelectorController.shouldRecoverMessengerReplyFocus(target, target, input, 150L, windowId));
  }

  @Test
  public void appMemorySeparatesWebAndRestoresGroupAfterRestart() {
    android.content.SharedPreferences prefs = org.robolectric.RuntimeEnvironment.getApplication()
        .getSharedPreferences("readingApps", 0);
    ReadingControlMemory memory = new ReadingControlMemory(prefs);
    assertTrue(memory.enter("a", "per_app"));
    memory.save("custom", "script:words");
    assertTrue(keepsReadingControlInWebContent(webChildNode()));
    assertTrue(memory.enter("browser", "per_app"));
    assertEquals("line", memory.item("custom", java.util.Arrays.asList("line", "script:words")));
    memory.save("web", "links");
    assertFalse(memory.enter("browser", "per_app"));
    assertTrue(memory.enter("a", "per_app"));
    assertEquals("custom", memory.group("web"));
    assertEquals("script:words", memory.item("custom", java.util.Arrays.asList("line", "script:words")));
    memory = new ReadingControlMemory(prefs);
    assertTrue(memory.enter("browser", "per_app"));
    assertEquals("web", memory.group("custom"));
    assertEquals("links", memory.item("web", java.util.Arrays.asList("heading", "links")));
    assertEquals("heading", memory.item("web", java.util.Arrays.asList("heading", "button")));
  }

  @Test
  public void sharedSelectionFollowsAppsAndNoneUsesFirstItemInEitherDirection() {
    ReadingControlMemory memory = new ReadingControlMemory(
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("readingShared", 0));
    java.util.List<String> items = java.util.Arrays.asList("actions", "words", "lines");
    memory.enter("a", "always");
    memory.save("group", "words");
    memory.enter("b", "always");
    assertEquals("words", memory.item("group", items));
    memory.save("group", "lines");
    memory.enter("a", "always");
    assertEquals("lines", memory.item("group", items));
    assertTrue(memory.enter("a", "none"));
    memory.save("group", "words");
    assertFalse(memory.enter("a", "none"));
    assertTrue(memory.enter("b", "none"));
    assertEquals("actions", memory.item("group", items));
    assertEquals(0, ReadingControlMemory.nextIndex(-1, 3, false));
    assertEquals(0, ReadingControlMemory.nextIndex(-1, 3, true));
    assertEquals(2, ReadingControlMemory.nextIndex(0, 3, false));
  }

  @Test
  public void addressBarFallbackKeepsLinksUntilAUserChoiceOrAnotherApp() {
    ReadingControlMemory memory = new ReadingControlMemory(
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("addressBar", 0));
    memory.enter("browser", "per_app");
    memory.save("web", "links");
    memory.enter("chat", "per_app");
    memory.enter("browser", "per_app");
    assertEquals("words", memory.item("web", java.util.Collections.singletonList("words")));
    assertEquals("links", memory.preferred("web", "words"));
    memory.deferUntilPage();
    assertTrue(memory.waitingForPage());
    assertEquals("links", memory.item("web", java.util.Arrays.asList("words", "links")));
    memory.save("web", "words");
    assertFalse(memory.waitingForPage());
    memory.deferUntilPage();
    memory.enter("chat", "per_app");
    assertFalse(memory.waitingForPage());
    memory.enter("browser", "none");
    memory.deferUntilPage();
    memory.save("web", "words");
    assertFalse(memory.waitingForPage());
    assertEquals("links", memory.preferred("web", "links"));
  }

  @Test
  public void integratedAppsHaveSeparateIdentitiesAndIgnoreOverlays() {
    assertEquals("meridian_sms", ReadingControlWindows.appId("host.MeridianSmsActivity", null));
    assertEquals("meridian_phone", ReadingControlWindows.appId("com.khiemthi.dienthoai.CallActivity", null));
    assertEquals("files", ReadingControlWindows.appId("host.PluginAppActivity", "files"));
    assertEquals("", ReadingControlWindows.appId("host.Overlay", null));
  }

  private static AccessibilityNodeInfo messengerNode(String className) {
    AccessibilityNodeInfo result = node(null, className);
    result.setPackageName(MessengerAccessibilityHelper.MESSENGER_PACKAGE);
    result.setEnabled(true);
    return result;
  }

  /** A node inside a web page: a text node within a container within the WebView. */
  private AccessibilityNodeInfo webChildNode() {
    AccessibilityNodeInfo container = node(webViewNode(), "android.view.View");
    return node(container, "android.widget.TextView");
  }

  private AccessibilityNodeInfo webViewNode() {
    return node(null, "android.webkit.WebView");
  }

  private static void seal(AccessibilityNodeInfo... nodes) {
    for (AccessibilityNodeInfo node : nodes) {
      ReflectionHelpers.callInstanceMethod(
          node, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
    }
  }

  private static AccessibilityNodeInfo node(AccessibilityNodeInfo parent, String className) {
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setClassName(className);
    node.setVisibleToUser(true);
    if (parent != null) {
      shadowOf(parent).addChild(node);
    }
    return node;
  }

  @Test
  public void enteringWebRestoresTemporarySmartContextButKeepsManualChoice() {
    SelectorController.Setting smart = SelectorController.Setting.SMART_CONTEXT_GESTURES;
    assertTrue(SelectorController.shouldRestoreOnWebEntry(smart, true, false));
    assertFalse(SelectorController.shouldRestoreOnWebEntry(smart, false, false));
    assertTrue(SelectorController.shouldRestoreOnWebEntry(SelectorController.Setting.ACTIONS, false, true));
    assertFalse(SelectorController.shouldRestoreOnWebEntry(SelectorController.Setting.ACTIONS, false, false));
  }

  @Test
  public void savedHeadingsTakePriorityOverAutomaticSmartContextOnlyInTheirScope() {
    ReadingControlMemory memory = new ReadingControlMemory(
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("headings", 0));
    java.util.List<String> items = java.util.Arrays.asList("words", "headings", "smart");
    memory.enter("a", "always");
    memory.save("user", "headings");
    memory.enter("b", "always");
    assertTrue(memory.hasSavedChoice());
    assertEquals("headings", memory.item("user", items));
    memory.enter("a", "per_app");
    assertFalse(memory.hasSavedChoice());
    memory.save("user", "headings");
    memory.enter("b", "per_app");
    assertFalse(memory.hasSavedChoice());
    memory.enter("a", "per_app");
    assertTrue(memory.hasSavedChoice());
    assertEquals("headings", memory.item("user", items));
    memory.enter("a", "none");
    assertFalse(memory.hasSavedChoice());
    assertEquals("words", memory.item("user", items));
  }
}
