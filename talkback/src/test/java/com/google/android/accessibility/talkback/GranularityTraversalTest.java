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

package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.output.CopySelection;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import com.google.android.accessibility.test.FlaggedNodeShadow;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = FlaggedNodeShadow.class)
public class GranularityTraversalTest {
  @Test
  public void handlesTextWhenFrameworkDoesNotOfferLineMovement() {
    AccessibilityNodeInfoCompat node =
        textNode(
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
                | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH);

    assertTrue(GranularityTraversal.shouldHandleLineGranularityTraversalInTalkback(node, true));
  }

  @Test
  public void offersLineMovementWhenNativeTextOmitsIt() {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.widget.TextView");
    info.setText("first line\nsecond line");
    info.setMovementGranularities(
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH);

    assertTrue(
        CursorGranularityManager.getSupportedGranularities(
                AccessibilityNodeInfoCompat.wrap(info))
            .contains(CursorGranularity.LINE));
  }

  @Test
  public void handlesNonEditableTextEvenWhenFrameworkOffersLineMovement() {
    AccessibilityNodeInfoCompat node =
        textNode(
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
                | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE);

    assertTrue(GranularityTraversal.shouldHandleLineGranularityTraversalInTalkback(node, true));
  }

  @Test
  public void leavesWebContentToFramework() {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.webkit.WebView");
    info.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
    info.setContentDescription("first line\nsecond line");
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(info);

    assertFalse(GranularityTraversal.shouldHandleLineGranularityTraversalInTalkback(node, true));
  }

  @Test
  public void handlesNormalTextViewForAllTextGranularitiesInTalkback() {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.widget.TextView");
    info.setText("First line here\nSecond line here");
    info.setMovementGranularities(
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH);
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(info);

    assertTrue(GranularityTraversal.shouldHandleGranularityTraversalInTalkback(node));
  }

  @Test
  public void keepsFocusedEditTextAndPasswordOnFramework() {
    AccessibilityNodeInfo editInfo = AccessibilityNodeInfo.obtain();
    editInfo.setClassName("android.widget.EditText");
    editInfo.setEditable(true);
    editInfo.setFocused(true);
    editInfo.setText("Hello world");
    assertFalse(
        GranularityTraversal.shouldHandleGranularityTraversalInTalkback(
            AccessibilityNodeInfoCompat.wrap(editInfo)));

    AccessibilityNodeInfo pwdInfo = AccessibilityNodeInfo.obtain();
    pwdInfo.setClassName("android.widget.TextView");
    pwdInfo.setPassword(true);
    pwdInfo.setText("secret");
    assertFalse(
        GranularityTraversal.shouldHandleGranularityTraversalInTalkback(
            AccessibilityNodeInfoCompat.wrap(pwdInfo)));
  }

  @Test
  public void switchingBetweenLineWordCharacterAndParagraphKeepsSameCursor() {
    String text = "First line alpha beta\nSecond line gamma delta";
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.widget.TextView");
    info.setText(text);
    info.setMovementGranularities(
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
            | AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH);
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(info);

    GranularityTraversal traversal =
        new GranularityTraversal(
            /* processorPhoneticLetters= */ null,
            new CopySelection(),
            RuntimeEnvironment.getApplication());

    // Move forward by LINE -> cursor at end of line 1 ("First line alpha beta", index 21)
    assertTrue(
        traversal.traverseAtGranularity(
            node, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE, true, null));
    assertEquals(21, traversal.getCursorPosition(node));

    // Switch to WORD and move backward -> moves over "beta" (17..21), cursor at 17
    assertTrue(
        traversal.traverseAtGranularity(
            node, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, false, null));
    assertEquals(17, traversal.getCursorPosition(node));

    // Move backward by WORD again -> moves over "alpha" (11..16), cursor at 11
    assertTrue(
        traversal.traverseAtGranularity(
            node, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, false, null));
    assertEquals(11, traversal.getCursorPosition(node));

    // Switch to PARAGRAPH and move forward -> finishes paragraph 1 at index 21
    assertTrue(
        traversal.traverseAtGranularity(
            node, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH, true, null));
    assertEquals(21, traversal.getCursorPosition(node));
  }

  private static AccessibilityNodeInfoCompat textNode(int movementGranularities) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.widget.TextView");
    info.setContentDescription("first line\nsecond line");
    info.setMovementGranularities(movementGranularities);
    return AccessibilityNodeInfoCompat.wrap(info);
  }
}
