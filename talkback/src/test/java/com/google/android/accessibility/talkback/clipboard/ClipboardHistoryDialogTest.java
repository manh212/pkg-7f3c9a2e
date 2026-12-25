/*
 * Copyright (C) 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may
 * obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.clipboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import android.accessibilityservice.AccessibilityService;
import android.app.AlertDialog;
import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ListView;
import android.widget.EditText;
import android.widget.CheckedTextView;
import android.widget.TextView;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.compositor.GlobalVariables;
import com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor;
import com.google.android.accessibility.talkback.imagecaption.ImageContents;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.monitor.CollectionState;
import com.google.android.accessibility.utils.output.FeedbackFragment;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.FeedbackProcessingUtils;
import com.google.android.accessibility.utils.Performance;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowAlertDialog;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests for the search filtering in {@link ClipboardHistoryDialog}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ClipboardHistoryDialogTest {

  @Test
  public void filter_emptyQueryReturnsAllInOrder() {
    List<String> entries = Arrays.asList("two", "one");

    assertEquals(entries, ClipboardHistoryDialog.filterEntries(entries, ""));
    assertEquals(entries, ClipboardHistoryDialog.filterEntries(entries, null));
  }

  @Test
  public void filter_ignoresDiacriticsAndCase() {
    List<String> entries = Arrays.asList("mật khẩu", "hello");

    assertEquals(
        Arrays.asList("mật khẩu"),
        ClipboardHistoryDialog.filterEntries(entries, "mat khau"));
    assertEquals(
        Arrays.asList("mật khẩu"),
        ClipboardHistoryDialog.filterEntries(entries, "MẬT"));
  }

  @Test
  public void filter_noMatchReturnsEmpty() {
    List<String> entries = Arrays.asList("mật khẩu", "hello");

    assertEquals(0, ClipboardHistoryDialog.filterEntries(entries, "xyz").size());
  }

  private static void assertSingleButtonName(Button button, String name) {
    assertNotNull(button);
    android.view.accessibility.AccessibilityNodeInfo node = button.createAccessibilityNodeInfo();
    assertEquals(name, button.getText().toString());
    String spoken = node.getText().toString();
    assertTrue(spoken, name.equals(spoken) || name.toUpperCase(java.util.Locale.ROOT).equals(spoken));
    assertNull(node.getContentDescription());
    assertNull(node.getHintText());
    assertNull(node.getTooltipText());
    assertNull(node.getStateDescription());
    assertNull(button.getHint());
    assertNull(button.getTooltipText());
  }

  @Test
  public void emptyClipboardStillHasCancelNextToClearAll() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    ((android.content.ClipboardManager) context.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    new ClipboardHistoryDialog(context, null).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    Button cancel = findButton(dialog.getWindow().getDecorView(),
        context.getString(R.string.text_collection_cancel));
    Button clear = findButton(dialog.getWindow().getDecorView(),
        context.getString(R.string.clipboard_history_clear_all));
    assertSingleButtonName(cancel, context.getString(R.string.text_collection_cancel));
    assertSingleButtonName(clear, context.getString(R.string.clipboard_history_clear_all));
    ViewGroup actions = (ViewGroup) clear.getParent();
    assertEquals(2, actions.getChildCount());
    assertEquals(clear, actions.getChildAt(0));
    assertEquals(cancel, actions.getChildAt(1));
    cancel.performClick();
    assertFalse(dialog.isShowing());
  }

  @Test
  public void emptyFavoritesCanOpenAddAndCancelBothDialogs() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    new ClipboardHistoryDialog(context, null, true).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    Button add = findButton(parent.getWindow().getDecorView(),
        context.getString(R.string.favorites_add));
    assertSingleButtonName(add, context.getString(R.string.favorites_add));
    ViewGroup rows = (ViewGroup) add.getParent();
    assertEquals(add, rows.getChildAt(0));
    assertTrue(rows.getChildAt(1) instanceof EditText);
    assertNull(findButton(parent.getWindow().getDecorView(),
        context.getString(R.string.clipboard_history_scroll_up)));
    assertNull(findButton(parent.getWindow().getDecorView(),
        context.getString(R.string.clipboard_history_scroll_down)));
    add.performClick();
    AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
    editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    shadowOf(Looper.getMainLooper()).idle();
    assertFalse(editor.isShowing());
    Button cancel = findButton(parent.getWindow().getDecorView(),
        context.getString(R.string.text_collection_cancel));
    assertNotNull(cancel);
    cancel.performClick();
    assertFalse(parent.isShowing());
  }

  @Test
  public void historySelectionPastesAfterDialogClosesEvenWithoutInitialTarget() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    android.content.ClipboardManager clipboard =
        (android.content.ClipboardManager)
            context.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
    ClipboardHistory.clear();
    ClipboardHistory.record("paste this");
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", "newer copy"));
    boolean[] pasted = {false};
    new ClipboardHistoryDialog(context, null)
        .show(
            Performance.EVENT_ID_UNTRACKED,
            null,
            (eventId, originalTarget) -> {
              assertEquals(null, originalTarget);
              assertEquals(
                  "paste this", clipboard.getPrimaryClip().getItemAt(0).coerceToText(context));
              pasted[0] = true;
              return true;
            });
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(dialog.getWindow().getDecorView());
    assertNotNull(list);
    assertEquals("newer copy", list.getItemAtPosition(0));
    list.getOnItemClickListener().onItemClick(list, null, 1, 1);
    assertFalse(dialog.isShowing());
    assertFalse(pasted[0]);
    shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
    assertTrue(pasted[0]);
    assertEquals("paste this", clipboard.getPrimaryClip().getItemAt(0).coerceToText(context));
    assertEquals(Arrays.asList("paste this", "newer copy"), ClipboardHistory.getEntries());
  }


  @Test
  public void historySelectionWithTargetDismissesBeforePaste() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    ((android.content.ClipboardManager)
            context.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    ClipboardHistory.record("paste after closing");
    android.view.accessibility.AccessibilityNodeInfo node =
        android.view.accessibility.AccessibilityNodeInfo.obtain();
    node.setClassName("android.widget.EditText");
    node.setEditable(true);
    boolean[] pasted = {false};
    AlertDialog[] visibleDialog = {null};
    shadowOf(node)
        .setOnPerformActionListener(
            (action, args) -> {
              if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE) {
                assertFalse(visibleDialog[0].isShowing());
                pasted[0] = true;
                return true;
              }
              return false;
            });
    new ClipboardHistoryDialog(context, null)
        .show(
            Performance.EVENT_ID_UNTRACKED,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(node));
    visibleDialog[0] = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(visibleDialog[0].getWindow().getDecorView());
    assertNotNull(list);
    list.getOnItemClickListener().onItemClick(list, null, 0, 0);
    assertFalse(visibleDialog[0].isShowing());
    assertFalse(pasted[0]);
    shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
    assertTrue(pasted[0]);
  }

  @Test
  public void longPressOffersMultiSelectWithoutDeletingText() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    ((android.content.ClipboardManager) context.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    ClipboardHistory.record("keep this");
    new ClipboardHistoryDialog(context, null).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(parent.getWindow().getDecorView());
    assertNotNull(list);
    list.getOnItemLongClickListener().onItemLongClick(list, null, 0, 0);
    AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals(4, actions.getListView().getAdapter().getCount());
    assertEquals(
        context.getString(R.string.text_collection_edit),
        actions.getListView().getAdapter().getItem(1));
    assertEquals(Arrays.asList("keep this"), ClipboardHistory.getEntries());
    actions.dismiss();
    parent.dismiss();
  }

  @Test
  public void editHistoryActionUpdatesSavedTextWithoutMovingOtherEntries() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    ClipboardHistory.init(context.getFilesDir());
    ((android.content.ClipboardManager) context.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    ClipboardHistory.record("first");
    ClipboardHistory.record("second");

    new ClipboardHistoryDialog(context, null).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(parent.getWindow().getDecorView());
    assertNotNull(list);
    list.getOnItemLongClickListener().onItemLongClick(list, null, 1, 1);
    AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
    ListView menu = actions.getListView();
    menu.performItemClick(menu.getAdapter().getView(1, null, menu), 1, 1);

    AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
    EditText input = findEditText(editor.getWindow().getDecorView());
    assertNotNull(input);
    assertEquals("first", input.getText().toString());
    input.setText("edited first");
    editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    assertEquals(Arrays.asList("second", "edited first"), ClipboardHistory.getEntries());
    parent.dismiss();
  }

  @Test
  public void editFavoriteActionPersistsAndKeepsEntryPosition() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    FavoriteTexts.init(context.getFilesDir());
    FavoriteTexts.clear();
    assertTrue(FavoriteTexts.add("first"));
    assertTrue(FavoriteTexts.add("second"));

    new ClipboardHistoryDialog(context, null, true).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(parent.getWindow().getDecorView());
    assertNotNull(list);
    list.getOnItemLongClickListener().onItemLongClick(list, null, 1, 1);
    AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals(2, actions.getListView().getAdapter().getCount());
    ListView menu = actions.getListView();
    menu.performItemClick(menu.getAdapter().getView(1, null, menu), 1, 1);
    AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
    EditText input = findEditText(editor.getWindow().getDecorView());
    assertNotNull(input);
    assertEquals("first", input.getText().toString());
    input.setText("edited first");
    editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();

    assertEquals(Arrays.asList("second", "edited first"), FavoriteTexts.getEntries());
    FavoriteTexts.init(context.getFilesDir());
    assertEquals(Arrays.asList("second", "edited first"), FavoriteTexts.getEntries());
    parent.dismiss();
    FavoriteTexts.clear();
  }

  @Test
  public void multipleSelectionRemovesOnlyChosenClipboardEntries() {
    android.content.Context context = RuntimeEnvironment.getApplication();
    ((android.content.ClipboardManager) context.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    for (int i = 1; i <= 5; i++) {
      ClipboardHistory.record("entry " + i);
    }
    new ClipboardHistoryDialog(context, null).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    ListView list = findList(parent.getWindow().getDecorView());
    assertNotNull(list);
    list.getOnItemLongClickListener().onItemLongClick(list, null, 0, 0);
    AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
    // The action menu is Delete, Edit, Add to favorites, Select multiple.
    // Check the intended action before triggering it, so a future menu change is obvious.
    assertEquals(
        context.getString(R.string.clipboard_history_select_multiple),
        actions.getListView().getAdapter().getItem(3));
    actions.getListView().performItemClick(null, 3, 3);
    assertTrue(parent.isShowing());
    assertTrue(list.getAdapter().getView(0, null, list) instanceof CheckedTextView);
    list.getOnItemClickListener().onItemClick(list, null, 2, 2);
    list.getOnItemClickListener().onItemClick(list, null, 4, 4);
    Button delete = findButton(parent.getWindow().getDecorView(),
        context.getString(R.string.clipboard_history_delete_selected_count, 3));
    assertNotNull(delete);
    delete.performClick();
    AlertDialog confirmation = ShadowAlertDialog.getLatestAlertDialog();
    confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("entry 4", "entry 2"), ClipboardHistory.getEntries());
    parent.dismiss();
  }

  public static class ClipboardTestService extends AccessibilityService {
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
  }

  @Test
  public void longClipboardIsCompactAndOneFocusReadsFullContentWithoutPreviewAction() {
    Context context = RuntimeEnvironment.getApplication();
    ((android.content.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE))
        .setPrimaryClip(android.content.ClipData.newPlainText("", ""));
    ClipboardHistory.clear();
    int engineLimit = FeedbackProcessingUtils.MAX_UTTERANCE_LENGTH;
    String content =
        "x".repeat(engineLimit - 2) + "𠀀" + " chữ Việt 🐈\n".repeat(12_000) + "đoạn cuối";
    assertTrue(content.length() >= 100_000);
    ClipboardHistory.record(content);
    new ClipboardHistoryDialog(context, null).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    View decor = parent.getWindow().getDecorView();
    decor.measure(
        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY));
    decor.layout(0, 0, 800, 1200);
    shadowOf(Looper.getMainLooper()).idle();
    ListView list = findList(decor);
    TextView row = (TextView) list.getChildAt(0);
    assertNotNull(row);
    assertTrue(row.isAttachedToWindow());
    assertEquals(2, row.getMaxLines());
    assertEquals(1, list.getCount());
    AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(info);
    assertEquals(0, info.getChildCount());
    assertEquals(ClipboardHistoryDialog.shortened(content), info.getText().toString());
    assertNull(info.getContentDescription());
    assertTrue(ClipboardHistoryDialog.isLongClipboardRow(node, context));
    assertTrue(info.getActionList().stream().noneMatch(
        action -> action.getId() == R.id.clipboard_history_preview));
    assertFalse(row.performAccessibilityAction(R.id.clipboard_history_preview, null));
    assertEquals(1, info.getActionList().stream().filter(
        action -> action.getId() == R.id.clipboard_history_edit).count());

    FormFactorUtils.initialize(context);
    AccessibilityService service = Robolectric.setupService(ClipboardTestService.class);
    RoleDescriptionExtractor extractor = new RoleDescriptionExtractor(
        context, new ImageContents(null, null), new GlobalVariables(service, null, new CollectionState(), null));
    AccessibilityEvent focus = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    shadowOf(focus).setSourceNode(info);
    CharSequence spoken = extractor.nodeRoleDescriptionText(node, focus);
    assertTrue(spoken.toString().contains(content));
    assertFalse(extractor.nodeRoleDescriptionText(
        node, AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED))
        .toString().contains("đoạn cuối"));

    FeedbackItem utterance = new FeedbackItem(Performance.EVENT_ID_UNTRACKED);
    utterance.addFragment(new FeedbackFragment(spoken, null));
    FeedbackProcessingUtils.splitLongText(utterance);
    assertTrue(utterance.getFragments().size() > 1);
    StringBuilder restored = new StringBuilder();
    for (FeedbackFragment chunk : utterance.getFragments()) {
      CharSequence text = chunk.getText();
      assertTrue(text.length() < engineLimit);
      assertFalse(Character.isHighSurrogate(text.charAt(text.length() - 1)));
      assertFalse(Character.isLowSurrogate(text.charAt(0)));
      restored.append(text);
    }
    assertEquals(spoken.toString(), restored.toString());

    AccessibilityNodeInfo unrelated = decor.createAccessibilityNodeInfo();
    unrelated.getExtras().putAll(info.getExtras());
    assertNull(ClipboardHistoryDialog.completeFocusedRowText(
        AccessibilityNodeInfoCompat.wrap(unrelated), context));
    assertTrue(row.performAccessibilityAction(R.id.clipboard_history_edit, null));
    AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals(content, findEditText(editor.getWindow().getDecorView()).getText().toString());
    editor.dismiss();
    assertTrue(row.performAccessibilityAction(R.id.clipboard_history_copy, null));
    android.content.ClipboardManager clipboard =
        (android.content.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    assertEquals(content, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    assertNull(findButton(decor, context.getString(R.string.clipboard_history_scroll_up)));
    assertNull(findButton(decor, context.getString(R.string.clipboard_history_scroll_down)));
    parent.dismiss();
    shadowOf(Looper.getMainLooper()).idle();
    assertNull(ClipboardHistoryDialog.completeFocusedRowText(node, context));
  }

  @Test
  public void previewDoesNotSplitSupplementaryCharacter() {
    String prefix = "a".repeat(499);
    assertEquals(prefix + "…", ClipboardHistoryDialog.shortened(prefix + "𠀀 more"));
  }

  private static EditText findEditText(View view) {
    if (view instanceof EditText edit) {
      return edit;
    }
    if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) {
        EditText found = findEditText(group.getChildAt(i));
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Button findButton(View view, String text) {
    if (view instanceof Button button && text.contentEquals(button.getText())) {
      return button;
    }
    if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) {
        Button found = findButton(group.getChildAt(i), text);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private static ListView findList(View view) {
    if (view instanceof ListView list) {
      return list;
    }
    if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) {
        ListView found = findList(group.getChildAt(i));
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  @Test
  public void normalize_stripsDiacriticsAndLowercases() {
    assertEquals("mat khau", ClipboardHistoryDialog.normalizeForSearch("Mật Khẩu"));
    assertEquals("", ClipboardHistoryDialog.normalizeForSearch(null));
  }

  @Test
  public void longFavoriteIsCompactAndHasNoPreviewAction() {
    Context context = RuntimeEnvironment.getApplication();
    FavoriteTexts.init(context.getFilesDir());
    FavoriteTexts.clear();
    String content = "Nội dung yêu thích rất dài ".repeat(50) + "phần cuối";
    assertTrue(FavoriteTexts.add(content));
    new ClipboardHistoryDialog(context, null, true).show(Performance.EVENT_ID_UNTRACKED, null);
    AlertDialog parent = ShadowAlertDialog.getLatestAlertDialog();
    View decor = parent.getWindow().getDecorView();
    decor.measure(
        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY));
    decor.layout(0, 0, 800, 1200);
    shadowOf(Looper.getMainLooper()).idle();
    ListView list = findList(decor);
    TextView row = (TextView) list.getChildAt(0);
    assertNotNull(row);
    assertEquals(2, row.getMaxLines());
    AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(info);
    assertEquals(ClipboardHistoryDialog.shortened(content), info.getText().toString());
    assertNull(info.getContentDescription());
    assertTrue(ClipboardHistoryDialog.isLongClipboardRow(node, context));
    assertTrue(info.getActionList().stream().noneMatch(
        action -> action.getId() == R.id.clipboard_history_preview));
    assertFalse(row.performAccessibilityAction(R.id.clipboard_history_preview, null));
    parent.dismiss();
    FavoriteTexts.clear();
  }
}
