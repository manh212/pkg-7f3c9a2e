/*
 * Copyright (C) 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.clipboard;

import android.accessibilityservice.AccessibilityService;
import android.app.AlertDialog;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.appcompat.widget.AppCompatCheckedTextView;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputType;
import android.text.TextUtils;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.core.os.HandlerCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.appstore.PluginHostBridge;
import com.google.android.accessibility.talkback.appstore.DocBaoShareActivity;
import com.google.android.accessibility.talkback.utils.ClipboardUtils;
import com.google.android.accessibility.utils.PerformActionUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.output.SpeechControllerImpl;
import java.lang.ref.WeakReference;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import org.checkerframework.checker.nullness.qual.Nullable;

public class ClipboardHistoryDialog {

  @FunctionalInterface
  public interface PasteAction {
    boolean paste(EventId eventId, @Nullable AccessibilityNodeInfoCompat originalTarget);
  }

  private static final int TITLE_LENGTH = 500;
  private static final String CLIPBOARD_ROW_TOKEN =
      "com.google.android.accessibility.talkback.clipboard.ROW_TOKEN";
  private static final Map<String, WeakReference<RowEntry>> activeLongRows = new WeakHashMap<>();

  // The paste into an edit box, tried again while the edit box's app is busy.
  private static final long PASTE_RETRY_INTERVAL_MS = 200;
  private static final long PASTE_RETRY_DURATION_MS = 3000;
  private static final Handler pasteHandler = new Handler(Looper.getMainLooper());
  private static final Object pasteToken = new Object();

  /**
   * Pastes {@code text} into {@code target}, an edit box: puts it on the clipboard and at the top
   * of the history, then pastes, trying again while the edit box's app is busy. Plays the complete
   * sound when the paste failed. Returns false when {@code text} is empty.
   */
  public static boolean pasteEntry(
      AccessibilityService service, AccessibilityNodeInfo target, String text) {
    if (!ClipboardUtils.copyToClipboard(service, text)) {
      return false;
    }
    startPaste(service, target);
    return true;
  }

  public static String shortened(String text) {
    if (text.length() <= TITLE_LENGTH) return text;
    int end = TITLE_LENGTH;
    if (Character.isHighSurrogate(text.charAt(end - 1))
        && Character.isLowSurrogate(text.charAt(end))) {
      end--;
    }
    return text.substring(0, end) + "\u2026";
  }

  private static void startPaste(AccessibilityService service, AccessibilityNodeInfo target) {
    // The edit box's window kept input focus, so the paste normally works at once; it is tried
    // again while the edit box's app is busy.
    pasteHandler.removeCallbacksAndMessages(pasteToken);
    long deadline = SystemClock.uptimeMillis() + PASTE_RETRY_DURATION_MS;
    HandlerCompat.postDelayed(
        pasteHandler, () -> tryPaste(service, target, deadline), pasteToken, 0);
  }

  private static void tryPaste(
      AccessibilityService service, AccessibilityNodeInfo target, long deadline) {
    if (TalkBackService.getInstance() != service || pasteInto(target)) {
      return;
    }
    if (SystemClock.uptimeMillis() + PASTE_RETRY_INTERVAL_MS > deadline) {
      playPasteFailedSound();
    } else {
      HandlerCompat.postDelayed(
          pasteHandler,
          () -> tryPaste(service, target, deadline),
          pasteToken,
          PASTE_RETRY_INTERVAL_MS);
    }
  }

  /**
   * Pastes into {@code target}, giving it input focus first: an edit box pastes only with input
   * focus, and it may have had only accessibility focus.
   */
  private static boolean pasteInto(AccessibilityNodeInfo target) {
    if (target == null || !target.refresh()) {
      return false;
    }
    if (!target.isFocused()) {
      target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
    }
    return target.performAction(AccessibilityNodeInfo.ACTION_PASTE);
  }

  private static void playPasteFailedSound() {
    try {
      TalkBackService service = TalkBackService.getInstance();
      if (service != null) {
        service.getFeedbackController().playAuditory(R.raw.action_failed, null);
      }
    } catch (RuntimeException e) {
      // The service is gone; there is nothing to play the sound through.
    }
  }

  private final Context context;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final SpeechControllerImpl speaker;

  private AlertDialog dialog;
  private ArrayAdapter<String> adapter;
  private String query = "";
  private final boolean favorites;
  private Button clearAll;
  private TextView emptyText;
  private AlertDialog childDialog;
  private final Set<String> selectedEntries = new LinkedHashSet<>();
  private boolean multipleSelection;
  private boolean docBaoAvailable;
  private Button deleteSelected;
  private Button cancelSelection;
  private ListView listView;

  public ClipboardHistoryDialog(Context context, SpeechControllerImpl speaker) {
    this(context, speaker, false);
  }

  public ClipboardHistoryDialog(
      Context context, SpeechControllerImpl speaker, boolean favorites) {
    this.context = context;
    this.speaker = speaker;
    this.favorites = favorites;
  }

  public void show(EventId eventId, @Nullable AccessibilityNodeInfoCompat pasteTarget) {
    show(eventId, pasteTarget, null);
  }

  public void show(
      EventId eventId,
      @Nullable AccessibilityNodeInfoCompat pasteTarget,
      @Nullable PasteAction pasteAction) {
    if (dialog != null && dialog.isShowing()) {
      dialog.dismiss();
    }
    docBaoAvailable = DocBaoShareActivity.available(context);
    query = "";
    multipleSelection = false;
    selectedEntries.clear();
    if (!favorites) {
      ClipboardHistoryCapture.captureCurrent(context);
    }
    com.google.android.accessibility.talkback.backup.DataSyncManager.pollIncomingNow(
        context, true, this::refreshList);

    LinearLayout layout = new LinearLayout(context) {
      @Override
      protected void onMeasure(int widthSpec, int heightSpec) {
        int limit = (int) (getResources().getDisplayMetrics().heightPixels * 0.7f);
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
          limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
        }
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY));
      }
    };
    layout.setOrientation(LinearLayout.VERTICAL);
    int padding = (int) TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 16, context.getResources().getDisplayMetrics());
    layout.setPadding(padding, padding, padding, padding);

    if (favorites) {
      Button add = new Button(context);
      add.setText(R.string.favorites_add);
      add.setOnClickListener(view -> showAddDialog(eventId));
      layout.addView(add, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    EditText search = new EditText(context);
    search.setHint(favorites ? R.string.favorites_search : R.string.clipboard_history_search_hint);
    search.setSingleLine(true);
    layout.addView(search, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    ListView list = new ListView(context);
    listView = list;
    list.setItemsCanFocus(false);
    list.setSmoothScrollbarEnabled(true);
    layout.addView(list, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    emptyText = new TextView(context);
    emptyText.setPadding(padding, padding, padding, padding);
    layout.addView(emptyText);
    list.setEmptyView(emptyText);

    if (!favorites) {
      LinearLayout selectionButtons = new LinearLayout(context);
      selectionButtons.setOrientation(LinearLayout.HORIZONTAL);
      layout.addView(selectionButtons);
      deleteSelected = new Button(context);
      deleteSelected.setText(R.string.clipboard_history_delete_selected);
      deleteSelected.setVisibility(View.GONE);
      selectionButtons.addView(deleteSelected, new LinearLayout.LayoutParams(
          0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
      cancelSelection = new Button(context);
      cancelSelection.setText(R.string.clipboard_history_cancel_selection);
      cancelSelection.setVisibility(View.GONE);
      cancelSelection.setOnClickListener(v -> exitMultipleSelection());
      selectionButtons.addView(cancelSelection, new LinearLayout.LayoutParams(
          0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
      deleteSelected.setOnClickListener(v -> confirmDeleteSelected(eventId));
    }

    LinearLayout buttons = new LinearLayout(context);
    buttons.setOrientation(LinearLayout.HORIZONTAL);
    layout.addView(buttons);
    clearAll = new Button(context);
    clearAll.setText(R.string.clipboard_history_clear_all);
    buttons.addView(clearAll, new LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    Button cancel = new Button(context);
    cancel.setText(R.string.text_collection_cancel);
    cancel.setOnClickListener(view -> dialog.dismiss());
    buttons.addView(cancel, new LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    adapter = new ArrayAdapter<String>(context, 0, new ArrayList<>()) {
      @Override
      public View getView(int position, View convertView, ViewGroup parent) {
        if (multipleSelection && !favorites) {
          HistoryCheckedRow checkbox =
              convertView instanceof HistoryCheckedRow recycled ? recycled : new HistoryCheckedRow();
          String entry = getItem(position);
          configureRow(checkbox, checkbox.rowEntry, entry);
          checkbox.setChecked(selectedEntries.contains(entry));
          return checkbox;
        }
        HistoryRow row;
        if (convertView instanceof HistoryRow recycled) {
          row = recycled;
        } else {
          row = new HistoryRow();
          row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
          row.setPadding(padding, padding, padding, padding);
        }
        String entry = getItem(position);
        configureRow(row, row.rowEntry, entry);
        return row;
      }
    };
    list.setAdapter(adapter);
    refreshList();

    search.addTextChangedListener(new TextWatcher() {
      @Override
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

      @Override
      public void onTextChanged(CharSequence s, int start, int before, int count) {}

      @Override
      public void afterTextChanged(Editable s) {
        query = s.toString();
        refreshList();
      }
    });

    list.setOnItemClickListener((parent, view, position, id) -> {
      String entry = adapter.getItem(position);
      if (entry == null) {
        return;
      }
      if (multipleSelection && !favorites) {
        toggleSelected(entry);
        return;
      }
      if (favorites && pasteTarget == null && pasteAction == null) {
        if (ClipboardUtils.copyToClipboard(context, entry)) {
          speak(context.getString(R.string.favorites_copied), eventId);
          dialog.dismiss();
        }
        return;
      }
      if (pasteAction == null && pasteTarget == null) {
        speak(context.getString(R.string.clipboard_history_no_target), eventId);
        return;
      }
      boolean copied =
          favorites
              ? ClipboardUtils.copyToClipboardWithoutRecording(context, entry)
              : ClipboardUtils.copyToClipboard(context, entry);
      if (!copied) {
        speak(context.getString(R.string.clipboard_history_paste_failed), eventId);
        return;
      }
      if (dialog != null) {
        dialog.setOnDismissListener(
            dismissed -> {
              selectedEntries.clear();
              multipleSelection = false;
              if (childDialog != null) {
                childDialog.dismiss();
                childDialog = null;
              }
            });
      }
      dialog.dismiss();
      handler.postDelayed(
          () -> {
            boolean pasted;
            if (pasteAction != null) {
              pasted = pasteAction.paste(eventId, pasteTarget);
            } else if (pasteTarget != null) {
              pasteTarget.refresh();
              if (pasteTarget.isEditable()) {
                PerformActionUtils.performAction(
                    pasteTarget, AccessibilityNodeInfoCompat.ACTION_FOCUS, eventId);
                pasted =
                    PerformActionUtils.performAction(
                        pasteTarget, AccessibilityNodeInfoCompat.ACTION_PASTE, eventId);
              } else {
                pasted = false;
              }
            } else {
              pasted = false;
            }
            speak(
                context.getString(
                    pasted
                        ? R.string.clipboard_history_pasted
                        : R.string.clipboard_history_paste_failed),
                eventId);
          },
          100);
    });

    list.setOnItemLongClickListener((parent, view, position, id) -> {
      String entry = adapter.getItem(position);
      if (entry == null) {
        return true;
      }
      if (multipleSelection && !favorites) {
        toggleSelected(entry);
        return true;
      }
      boolean hasDocBao = DocBaoShareActivity.available(context);
      List<CharSequence> actionList = new ArrayList<>();
      actionList.add(context.getString(R.string.text_collection_delete));
      actionList.add(context.getString(R.string.text_collection_edit));
      actionList.add(context.getString(R.string.sync_send_text_to_device_action));
      if (com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.isControllingRemote()) {
        actionList.add(context.getString(R.string.remote_send_text_to_controlled_action));
      }
      if (!favorites) {
        actionList.add(context.getString(R.string.favorites_add_from_clipboard));
        actionList.add(context.getString(R.string.clipboard_history_select_multiple));
      }
      if (hasDocBao) {
        actionList.add("Chia sẻ sang Đọc Báo để đọc");
      }
      CharSequence[] actions = actionList.toArray(new CharSequence[0]);
      childDialog = new AlertDialog.Builder(context)
          .setItems(actions, (clicked, which) -> {
            CharSequence chosen = actions[which];
            if (chosen.equals(context.getString(R.string.text_collection_delete))) {
              boolean removed = favorites ? FavoriteTexts.remove(entry) : ClipboardHistory.removeAll(java.util.Collections.singleton(entry)) > 0;
              refreshList();
              speak(context.getString(removed
                  ? R.string.clipboard_history_deleted : R.string.favorites_save_failed), eventId);
            } else if (chosen.equals(context.getString(R.string.text_collection_edit))) {
              showEditDialog(entry, eventId);
            } else if (chosen.equals(context.getString(R.string.sync_send_text_to_device_action))) {
              sendEntryToOtherDevice(entry, eventId);
            } else if (chosen.equals(context.getString(R.string.remote_send_text_to_controlled_action))) {
              boolean sent = com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.sendTextToControlledDevice(entry);
              speak(context.getString(sent
                  ? R.string.remote_send_text_to_controlled_done
                  : R.string.remote_send_text_to_controlled_failed), eventId);
            } else if (!favorites && chosen.equals(context.getString(R.string.favorites_add_from_clipboard))) {
              boolean saved = FavoriteTexts.add(entry);
              speak(context.getString(saved
                  ? R.string.favorites_saved : R.string.favorites_save_failed), eventId);
            } else if (!favorites && chosen.equals(context.getString(R.string.clipboard_history_select_multiple))) {
              startMultipleSelection(entry);
            } else if (hasDocBao) {
              openInDocBao(entry);
            }
          })
          .setNegativeButton(R.string.text_collection_cancel, null)
          .create();
      showOverlay(childDialog);
      return true;
    });

    clearAll.setOnClickListener(v -> {
      AlertDialog confirm =
          new AlertDialog.Builder(context)
              .setMessage(favorites ? R.string.favorites_clear_confirm : R.string.clipboard_history_clear_confirm)
              .setPositiveButton(R.string.clipboard_history_clear, (clicked, which) -> {
                boolean cleared = true;
                if (favorites) {
                  cleared = FavoriteTexts.clear();
                } else {
                  ClipboardHistory.clear();
                }
                exitMultipleSelection();
                refreshList();
                speak(context.getString(cleared
                    ? R.string.clipboard_history_cleared : R.string.favorites_save_failed), eventId);
              })
              .setNegativeButton(android.R.string.cancel, null)
              .create();
      childDialog = confirm;
      showOverlay(confirm);
    });

    dialog =
        new AlertDialog.Builder(context)
            .setTitle(favorites ? R.string.title_favorites : R.string.title_clipboard_history)
            .setView(layout)
            .create();
    if (context instanceof TalkBackService tb) {
      tb.cacheFocusForDialog(pasteTarget);
    }
    dialog.setOnDismissListener(dismissed -> {
      selectedEntries.clear();
      multipleSelection = false;
      if (childDialog != null) {
        childDialog.dismiss();
        childDialog = null;
      }
      if (context instanceof TalkBackService tb) {
        tb.restoreFocusOnNextWindow();
      }
    });
    if (dialog.getWindow() != null) {
      dialog.getWindow().setSoftInputMode(
          WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
              | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    showOverlay(dialog);
  }

  private void configureRow(TextView row, RowEntry rowEntry, String entry) {
    int padding = (int) (context.getResources().getDisplayMetrics().density * 8);
    row.setPadding(padding * 2, padding, padding * 2, padding);
    row.setMaxLines(2);
    row.setEllipsize(TextUtils.TruncateAt.END);
    row.setMinHeight((int) (48 * context.getResources().getDisplayMetrics().density));
    rowEntry.bind(entry, true);
    row.setText(shortened(entry));
    row.setContentDescription(null);
  }

  public static boolean isLongClipboardRow(
      AccessibilityNodeInfoCompat node, Context context) {
    return TextUtils.equals(context.getPackageName(), node.getPackageName())
        && node.getExtras().containsKey(CLIPBOARD_ROW_TOKEN);
  }

  public static @Nullable String completeFocusedRowText(
      AccessibilityNodeInfoCompat node, Context context) {
    if (!isLongClipboardRow(node, context) || Looper.myLooper() != Looper.getMainLooper()) {
      return null;
    }
    String token = node.getExtras().getString(CLIPBOARD_ROW_TOKEN);
    if (token == null) return null;
    WeakReference<RowEntry> rowReference = activeLongRows.get(token);
    RowEntry row = rowReference == null ? null : rowReference.get();
    if (row == null
        || !token.equals(row.token)
        || !row.view.isAttachedToWindow()
        || !row.view.isShown()) {
      return null;
    }
    AccessibilityNodeInfo activeNode = row.view.createAccessibilityNodeInfo();
    return activeNode.equals(node.unwrap()) ? row.text : null;
  }

  private static final class RowEntry implements View.OnAttachStateChangeListener {
    private final View view;
    private String text = "";
    private boolean exposesFullTextOnFocus;
    private @Nullable String token;

    RowEntry(View view) {
      this.view = view;
      view.addOnAttachStateChangeListener(this);
    }

    void bind(String text, boolean clipboard) {
      clearToken();
      this.text = text;
      exposesFullTextOnFocus = clipboard && text.length() > TITLE_LENGTH;
    }

    void populateNode(AccessibilityNodeInfo info) {
      if (!exposesFullTextOnFocus || !view.isAttachedToWindow()) return;
      if (token == null) {
        token = UUID.randomUUID().toString();
        activeLongRows.put(token, new WeakReference<>(this));
      }
      info.getExtras().putString(CLIPBOARD_ROW_TOKEN, token);
    }

    private void clearToken() {
      if (token == null) return;
      activeLongRows.remove(token);
      token = null;
    }

    @Override
    public void onViewAttachedToWindow(View view) {}

    @Override
    public void onViewDetachedFromWindow(View view) {
      clearToken();
    }
  }

  private final class HistoryRow extends AppCompatTextView {
    private final RowEntry rowEntry = new RowEntry(this);

    HistoryRow() {
      super(context);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      rowEntry.populateNode(info);
      addRowActions(info);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
      if (performRowAction(rowEntry.text, action)) return true;
      return revealFocusedRow(this, action, super.performAccessibilityAction(action, args));
    }
  }

  private final class HistoryCheckedRow extends AppCompatCheckedTextView {
    private final RowEntry rowEntry = new RowEntry(this);

    HistoryCheckedRow() {
      super(context);
      android.content.res.TypedArray style = context.obtainStyledAttributes(
          new int[] {android.R.attr.listChoiceIndicatorMultiple});
      setCheckMarkDrawable(style.getDrawable(0));
      style.recycle();
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      rowEntry.populateNode(info);
      addRowActions(info);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
      if (performRowAction(rowEntry.text, action)) return true;
      return revealFocusedRow(this, action, super.performAccessibilityAction(action, args));
    }
  }

  private void addRowActions(AccessibilityNodeInfo info) {
    if (multipleSelection) return;
    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
        R.id.clipboard_history_copy, "Sao chép"));
    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
        R.id.clipboard_history_edit, context.getString(R.string.text_collection_edit)));
    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
        R.id.clipboard_history_send_to_device, context.getString(R.string.sync_send_text_to_device_action)));
    if (com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.isControllingRemote()) {
      info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
          R.id.clipboard_history_send_to_remote, context.getString(R.string.remote_send_text_to_controlled_action)));
    }
    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
        R.id.clipboard_history_delete, context.getString(R.string.text_collection_delete)));
    if (!favorites) {
      info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
          R.id.clipboard_history_favorite, context.getString(R.string.favorites_add_from_clipboard)));
      info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
          R.id.clipboard_history_multi_select, context.getString(R.string.clipboard_history_select_multiple)));
    }
    if (docBaoAvailable) {
      info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
          R.id.clipboard_history_read_docbao, "Chia sẻ sang Đọc Báo để đọc"));
    }
  }

  private boolean performRowAction(String entry, int action) {
    if (action != R.id.clipboard_history_copy && action != R.id.clipboard_history_edit
        && action != R.id.clipboard_history_send_to_device
        && action != R.id.clipboard_history_delete && action != R.id.clipboard_history_favorite
        && action != R.id.clipboard_history_multi_select && action != R.id.clipboard_history_read_docbao) {
      return false;
    }
    if (multipleSelection || adapter.getPosition(entry) < 0) return false;
    if (action == R.id.clipboard_history_copy) {
      boolean copied = favorites
          ? ClipboardUtils.copyToClipboardWithoutRecording(context, entry)
          : ClipboardUtils.copyToClipboard(context, entry);
      speak(context.getString(copied ? R.string.favorites_copied : R.string.clipboard_history_paste_failed), null);
      return true;
    }
    if (action == R.id.clipboard_history_edit) {
      showEditDialog(entry, null);
      return true;
    }
    if (action == R.id.clipboard_history_send_to_device) {
      sendEntryToOtherDevice(entry, null);
      return true;
    }
    if (action == R.id.clipboard_history_delete) {
      boolean removed = favorites ? FavoriteTexts.remove(entry) : ClipboardHistory.removeAll(java.util.Collections.singleton(entry)) > 0;
      refreshList();
      speak(context.getString(removed ? R.string.clipboard_history_deleted : R.string.favorites_save_failed), null);
      return true;
    }
    if (action == R.id.clipboard_history_favorite && !favorites) {
      boolean saved = FavoriteTexts.add(entry);
      speak(context.getString(saved ? R.string.favorites_saved : R.string.favorites_save_failed), null);
      return true;
    }
    if (action == R.id.clipboard_history_multi_select && !favorites) {
      startMultipleSelection(entry);
      return true;
    }
    if (action == R.id.clipboard_history_read_docbao) {
      openInDocBao(entry);
      return true;
    }
    return false;
  }

  private void sendEntryToOtherDevice(String entry, EventId eventId) {
    String target =
        favorites
            ? com.google.android.accessibility.talkback.backup.DataSyncManager.TARGET_FAVORITES
            : com.google.android.accessibility.talkback.backup.DataSyncManager.TARGET_CLIPBOARD;
    com.google.android.accessibility.talkback.backup.DataSyncManager.sendTextToOtherDevice(
        context,
        entry,
        target,
        msg -> {
          speak(msg, eventId);
          return kotlin.Unit.INSTANCE;
        },
        dlg -> {
          childDialog = dlg;
          showOverlay(childDialog);
          return kotlin.Unit.INSTANCE;
        });
  }

  private void openInDocBao(String entry) {
    if (entry == null || entry.trim().isEmpty()) return;
    if (!DocBaoShareActivity.available(context)) {
      speak("Hãy cài đặt hoặc cập nhật Đọc Báo.", null);
      return;
    }
    if (entry.length() > 24_000) {
      childDialog = new AlertDialog.Builder(context)
          .setMessage("Văn bản quá dài. Hãy chọn từng phần, tối đa 24.000 ký tự.")
          .setPositiveButton(android.R.string.ok, null)
          .create();
      showOverlay(childDialog);
      return;
    }
    shareConfirmedEntry(entry);
  }

  private void shareConfirmedEntry(String entry) {
    if (!DocBaoShareActivity.available(context)) {
      speak("Hãy cài đặt hoặc cập nhật Đọc Báo.", null);
      return;
    }
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    Bundle extras = new Bundle();
    extras.putString("docbao.screen", "com.audiobook.blind.DocBaoActivity");
    extras.putString("docbao.custom_title", favorites ? "Mục yêu thích" : "Bảng nhớ tạm");
    extras.putString("docbao.custom_text", entry);
    PluginHostBridge.launchProxyActivity(
        context, "meridian_docbao", "com.audiobook.blind.DocBaoRouterActivity", extras, false);
  }

  private static boolean revealFocusedRow(View row, int action, boolean handled) {
    if (action == AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS && handled) {
      row.requestRectangleOnScreen(new Rect(0, 0, row.getWidth(), row.getHeight()), true);
    }
    return handled;
  }

  private void startMultipleSelection(String firstEntry) {
    if (favorites) {
      return;
    }
    multipleSelection = true;
    selectedEntries.clear();
    selectedEntries.add(firstEntry);
    updateSelectionButtons();
    adapter.notifyDataSetChanged();
  }

  private void toggleSelected(String entry) {
    if (!selectedEntries.add(entry)) {
      selectedEntries.remove(entry);
    }
    updateSelectionButtons();
    adapter.notifyDataSetChanged();
  }

  private void updateSelectionButtons() {
    if (deleteSelected == null || cancelSelection == null) {
      return;
    }
    deleteSelected.setVisibility(multipleSelection ? View.VISIBLE : View.GONE);
    cancelSelection.setVisibility(multipleSelection ? View.VISIBLE : View.GONE);
    deleteSelected.setEnabled(!selectedEntries.isEmpty());
    deleteSelected.setText(context.getString(
        R.string.clipboard_history_delete_selected_count, selectedEntries.size()));
  }

  private void exitMultipleSelection() {
    multipleSelection = false;
    selectedEntries.clear();
    updateSelectionButtons();
    if (adapter != null) {
      adapter.notifyDataSetChanged();
    }
  }

  private void confirmDeleteSelected(EventId eventId) {
    if (selectedEntries.isEmpty()) {
      return;
    }
    int count = selectedEntries.size();
    AlertDialog confirmation =
        new AlertDialog.Builder(context)
            .setMessage(context.getString(R.string.clipboard_history_confirm_delete_selected, count))
            .setPositiveButton(R.string.clipboard_history_delete_selected, (clicked, which) -> {
              int removed = ClipboardHistory.removeAll(new ArrayList<>(selectedEntries));
              exitMultipleSelection();
              refreshList();
              speak(context.getString(R.string.clipboard_history_deleted_count, removed), eventId);
            })
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    childDialog = confirmation;
    showOverlay(confirmation);
  }

  private static void showOverlay(AlertDialog overlay) {
    if (overlay.getWindow() != null) {
      overlay.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
    }
    overlay.show();
  }

  private void showAddDialog(EventId eventId) {
    EditText input = new EditText(context);
    input.setHint(R.string.favorites_text);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    input.setMinLines(3);
    childDialog = new AlertDialog.Builder(context)
        .setTitle(R.string.favorites_add)
        .setView(input)
        .setPositiveButton(R.string.favorites_save, null)
        .setNegativeButton(R.string.text_collection_cancel, null)
        .create();
    AlertDialog editor = childDialog;
    input.requestFocus();
    editor.getWindow().setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    showOverlay(editor);
    editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
      if (input.getText().toString().trim().isEmpty()) {
        input.setError(context.getString(R.string.favorites_text_required));
        return;
      }
      if (FavoriteTexts.add(input.getText())) {
        refreshList();
        editor.dismiss();
        speak(context.getString(R.string.favorites_saved), eventId);
      } else {
        speak(context.getString(R.string.favorites_save_failed), eventId);
      }
    });
  }

  /** Edits a saved history or favorite entry without losing its position. */
  private void showEditDialog(String original, EventId eventId) {
    EditText input = new EditText(context);
    input.setHint(R.string.favorites_text);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    input.setMinLines(3);
    input.setText(original);
    input.setSelection(input.length());
    AlertDialog editor = new AlertDialog.Builder(context)
        .setTitle(R.string.text_collection_edit)
        .setView(input)
        .setPositiveButton(R.string.favorites_save, null)
        .setNegativeButton(R.string.text_collection_cancel, null)
        .create();
    childDialog = editor;
    editor.getWindow().setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    showOverlay(editor);
    editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
      String updated = input.getText().toString();
      if (updated.trim().isEmpty()) {
        input.setError(context.getString(R.string.favorites_text_required));
        return;
      }
      boolean saved = favorites
          ? FavoriteTexts.replace(original, updated)
          : ClipboardHistory.replace(original, updated);
      if (saved) {
        refreshList();
        editor.dismiss();
        speak(context.getString(R.string.text_collection_edited), eventId);
      } else {
        input.setError(context.getString(R.string.favorites_save_failed));
        speak(context.getString(R.string.favorites_save_failed), eventId);
      }
    });
  }

  private void refreshList() {
    if (adapter == null) {
      return;
    }
    adapter.clear();
    List<String> entries = favorites ? FavoriteTexts.getEntries() : ClipboardHistory.getEntries();
    adapter.addAll(filterEntries(entries, query));
    if (multipleSelection) {
      selectedEntries.retainAll(new HashSet<>(entries));
      updateSelectionButtons();
    }
    clearAll.setEnabled(!entries.isEmpty());
    emptyText.setText(!query.isEmpty() ? R.string.text_collection_no_results
        : favorites ? R.string.favorites_empty : R.string.clipboard_history_empty);
    adapter.notifyDataSetChanged();
  }

  private void speak(String text, EventId eventId) {
    if (speaker == null) {
      return;
    }
    speaker.speak(
        text,
        eventId,
        SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
            .setFlags(FeedbackItem.FLAG_NO_HISTORY | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL));
  }

  static List<String> filterEntries(List<String> entries, String query) {
    String normalizedQuery = normalizeForSearch(query);
    if (normalizedQuery.isEmpty()) {
      return new ArrayList<>(entries);
    }
    List<String> filtered = new ArrayList<>();
    for (String entry : entries) {
      if (normalizeForSearch(entry).contains(normalizedQuery)) {
        filtered.add(entry);
      }
    }
    return filtered;
  }

  static String normalizeForSearch(String text) {
    if (text == null) {
      return "";
    }
    return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
        .replaceAll("\\p{M}+", "")
        .replace('đ', 'd');
  }
}
