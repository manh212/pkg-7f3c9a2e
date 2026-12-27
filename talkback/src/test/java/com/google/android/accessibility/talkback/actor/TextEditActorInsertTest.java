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

package com.google.android.accessibility.talkback.actor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import java.time.Duration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.talkback.dictation.AiDictation;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TextEditActorInsertTest {
  public static class TestService extends AccessibilityService {
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
  }

  private void checkInsertion(
      String original, boolean showingHint, int start, int end, String expected, int cursor) {
    checkInsertion(original, showingHint, true, true, start, end, expected, cursor);
  }

  private void checkInsertion(
      String original, boolean showingHint, boolean selectable, boolean cursorSucceeds,
      int start, int end, String expected, int cursor) {
    TestService service = Robolectric.buildService(TestService.class).get();
    TextEditActor actor = new TextEditActor(service, null, null, null, null, null, null) {
      @Override
      public boolean moveCursor(AccessibilityNodeInfoCompat node, int position, EventId eventId) {
        assertEquals(cursor, position);
        return cursorSucceeds;
      }
    };
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setClassName("android.widget.EditText");
    node.setEditable(true);
    node.setText(original);
    node.setShowingHintText(showingHint);
    node.setTextSelection(start, end);
    if (selectable) node.addAction(AccessibilityNodeInfo.ACTION_SET_SELECTION);
    if (!selectable) {
      assertEquals("", AiDictation.Companion.textBeforeCursor(AccessibilityNodeInfoCompat.wrap(node)));
      assertEquals("", AiDictation.Companion.textAfterCursor(AccessibilityNodeInfoCompat.wrap(node)));
    }
    String[] written = {null};
    Shadows.shadowOf(node).setOnPerformActionListener((action, args) -> {
      assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action);
      written[0] = args.getCharSequence(
          AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
      return true;
    });
    assertTrue(actor.insert(AccessibilityNodeInfoCompat.wrap(node), "Did you book that lunch?", null));
    assertEquals(expected, written[0]);
  }

  @Test
  public void emptyTelegramStyleFieldDoesNotOfferSelectionOrHintMetadata() {
    EditText field = new EditText(RuntimeEnvironment.getApplication()) {
      @Override
      public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (getText().length() == 0) info.setText("Message");
      }
    };
    AccessibilityNodeInfo node = field.createAccessibilityNodeInfo();
    assertEquals("Message", node.getText().toString());
    assertEquals(null, node.getHintText());
    assertFalse(node.isShowingHintText());
    assertEquals(0, node.getActions() & AccessibilityNodeInfo.ACTION_SET_SELECTION);
    assertEquals("", AiDictation.Companion.textBeforeCursor(AccessibilityNodeInfoCompat.wrap(node)));
    assertEquals("", AiDictation.Companion.textAfterCursor(AccessibilityNodeInfoCompat.wrap(node)));
  }

  @Test
  public void telegramPlaceholderWithoutHintFlagIsNotInserted() {
    checkInsertion("Message", false, false, true, 0, 0, "Did you book that lunch?", 24);
  }

  @Test
  public void successfulInsertionIsNotReportedAsFailureWhenCursorMoveFails() {
    checkInsertion("Message", false, false, false, 0, 0, "Did you book that lunch?", 24);
  }

  @Test
  public void placeholderWithoutHintTextIsNotInserted() {
    checkInsertion("Message", true, 0, 0, "Did you book that lunch?", 24);
  }

  @Test
  public void placeholderSelectionIsClampedToEmptyValue() {
    checkInsertion("Message", true, 7, 7, "Did you book that lunch?", 24);
  }

  @Test
  public void actualTextMatchingTheLabelIsPreserved() {
    checkInsertion("Message", false, 0, 0, "Did you book that lunch?Message", 24);
  }

  @Test
  public void dictationLeavesAnAlreadyCorrectCursorAlone() {
    checkCursorRecovery(4, true, 0, 0);
  }

  @Test
  public void dictationRecoversOnlyTheCursorWithoutInsertingTextTwice() {
    checkCursorRecovery(6, true, 1, 1);
    checkCursorRecovery(6, false, 1, 0);
  }

  private void checkCursorRecovery(int position, boolean focused, int moves, int retries) {
    TestService service = Robolectric.buildService(TestService.class).get();
    int[] calls = new int[3];
    TextEditActor actor = new TextEditActor(service, null, null, null, null, null, null) {
      @Override public boolean moveCursor(AccessibilityNodeInfoCompat node, int index, EventId id) {
        assertEquals(4, index);
        calls[1]++;
        return false;
      }

      @Override void restoreInsertionCursor(AccessibilityNodeInfoCompat node, int index) {
        assertEquals(4, index);
        calls[2]++;
      }
    };
    AccessibilityNodeInfo field = AccessibilityNodeInfo.obtain();
    field.setClassName("android.widget.EditText");
    field.setEditable(true);
    field.setFocused(focused);
    field.setText("abef");
    field.setTextSelection(2, 2);
    field.addAction(AccessibilityNodeInfo.ACTION_SET_SELECTION);
    Shadows.shadowOf(field).setRefreshReturnValue(true);
    Shadows.shadowOf(field).setOnPerformActionListener((action, args) -> {
      assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action);
      calls[0]++;
      field.setText(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE));
      field.setTextSelection(position, position);
      return true;
    });
    assertTrue(actor.insert(AccessibilityNodeInfoCompat.wrap(field), "cd", null));
    assertEquals("abcdef", field.getText().toString());
    assertEquals(1, calls[0]);
    assertEquals(moves, calls[1]);
    assertEquals(retries, calls[2]);
  }

  @Test
  public void insertionReplacesOnlyTheSelection() {
    checkInsertion("Hi old bye", false, 3, 6, "Hi Did you book that lunch? bye", 27);
  }

  @Test
  public void webEditorPrefersPasteAndRestoresClipboardWhenInputConnectionUnavailable() {
    TestService service = Robolectric.buildService(TestService.class).get();
    ClipboardManager clipboard =
        (ClipboardManager) RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE);
    clipboard.setPrimaryClip(ClipData.newPlainText("user", "saved clipboard"));

    TextEditActor actor = new TextEditActor(service, null, null, null, clipboard, null, null);
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setPackageName("com.android.chrome");
    node.setClassName("android.widget.EditText");
    node.setEditable(true);
    node.setFocused(true);
    node.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
    node.addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT);
    node.addAction(AccessibilityNodeInfo.ACTION_SET_TEXT);
    node.addAction(AccessibilityNodeInfo.ACTION_PASTE);

    int[] performedAction = {-1};
    String[] pastedText = {null};
    Shadows.shadowOf(node).setOnPerformActionListener((action, args) -> {
      performedAction[0] = action;
      if (action == AccessibilityNodeInfo.ACTION_PASTE && clipboard.getPrimaryClip() != null) {
        pastedText[0] = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
      }
      return true;
    });

    assertTrue(actor.insert(AccessibilityNodeInfoCompat.wrap(node), "Xin chào", null));
    assertEquals(AccessibilityNodeInfo.ACTION_PASTE, performedAction[0]);
    assertEquals("Xin chào", pastedText[0]);

    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
    assertEquals("saved clipboard", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
  }

  @Test
  public void nativeEditorFallsBackToPasteWhenSetTextReturnsFalse() {
    TestService service = Robolectric.buildService(TestService.class).get();
    ClipboardManager clipboard =
        (ClipboardManager) RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE);
    TextEditActor actor = new TextEditActor(service, null, null, null, clipboard, null, null);

    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setClassName("android.widget.EditText");
    node.setEditable(true);
    node.setFocused(true);
    node.addAction(AccessibilityNodeInfo.ACTION_SET_TEXT);
    node.addAction(AccessibilityNodeInfo.ACTION_PASTE);

    boolean[] setTextCalled = {false};
    boolean[] pasteCalled = {false};
    Shadows.shadowOf(node).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
        setTextCalled[0] = true;
        return false;
      }
      if (action == AccessibilityNodeInfo.ACTION_PASTE) {
        pasteCalled[0] = true;
        return true;
      }
      return false;
    });

    assertTrue(actor.insert(AccessibilityNodeInfoCompat.wrap(node), "Xin chào", null));
    assertTrue(setTextCalled[0]);
    assertTrue(pasteCalled[0]);
  }
}
