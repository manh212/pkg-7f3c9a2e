/*
 * Copyright (C) 2016 The Android Open Source Project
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

package com.google.android.accessibility.utils.input;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityEventCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityRecordCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.R;
import com.google.android.accessibility.utils.input.TextEventInterpreter.InterpretationConsumer;
import com.google.android.accessibility.utils.monitor.VoiceActionDelegate;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Determines whether events should be passed on to the compositor. Interprets text events into more
 * specific event types, and extracts data from events.
 */
public class TextEventFilter {

  private static final String TAG = "TextEventFilter";
  private static final String BRAILLE_KEYBOARD_PACKAGE_NAME = "abk.keyboard";

  ///////////////////////////////////////////////////////////////////////////////////
  // Constants

  /** Minimum delay between change and selection events. */
  private static final long TEXT_SELECTION_DELAY = 150;

  /** Minimum delay between change events without an intervening selection. */
  private static final long TEXT_CHANGED_DELAY = 150;

  /**
   * Minimum delay between selection and movement at granularity events that could reflect the same
   * cursor movement information.
   */
  private static final long CURSOR_MOVEMENT_EVENTS_DELAY = 150;

  /**
   * Keyboard echo preferences. These must be synchronized with @array/pref_keyboard_echo_values and
   *
   * @array/pref_keyboard_echo_entries in values/donottranslate.xml.
   */
  public static final int PREF_ECHO_NONE = 2;
  public static final int PREF_ECHO_SILENT_TYPING = 4;

  public static final int PREF_ECHO_CHARACTERS = 1;
  public static final int PREF_ECHO_WORDS = 3;
  public static final int PREF_ECHO_CHARACTERS_AND_WORDS = 0;

  /** The options of keyboard echo type. */
  @IntDef({
    PREF_ECHO_NONE,
    PREF_ECHO_CHARACTERS,
    PREF_ECHO_WORDS,
    PREF_ECHO_CHARACTERS_AND_WORDS,
    PREF_ECHO_SILENT_TYPING
  })
  @Retention(RetentionPolicy.SOURCE)
  public @interface KeyboardEchoType {}

  /** The ways of typing that each have their own keyboard echo. */
  public enum TypingInput {
    ON_SCREEN_KEYBOARD,
    PHYSICAL_KEYBOARD
  }

  private static final int PHYSICAL_KEY_TIMEOUT = 100;

  /**
   * Tells whether Meridian said the cursor move or traversal that a text selection or traversal
   * event reports before the app made it.
   */
  public interface SpokenMoveFilter {
    boolean isSpokenFirst(AccessibilityEvent event);
  }

  private @Nullable SpokenMoveFilter spokenMoveFilter;
  private final SpokenTyping brailleSpokenTyping = new SpokenTyping();
  private @Nullable String brailleSpokenPackage;

  public void recordSpokenBrailleCell(String packageName, String cell, long uptimeMs) {
    if (!packageName.equals(brailleSpokenPackage)) {
      brailleSpokenTyping.clear();
      brailleSpokenPackage = packageName;
    }
    brailleSpokenTyping.record(cell, uptimeMs);
  }

  public boolean consumeSpokenBrailleCell(AccessibilityEvent event, CharSequence added) {
    return brailleSpokenPackage != null
        && TextUtils.equals(brailleSpokenPackage, event.getPackageName())
        && getTypingInput(event.getEventTime()) != TypingInput.PHYSICAL_KEYBOARD
        && isBundledBrailleInputMethodSelected()
        && brailleSpokenTyping.consume(added, event.getEventTime());
  }

  ///////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private final Context context;
  private @Nullable VoiceActionDelegate voiceActionDelegate;
  private @Nullable VoiceDictationDelegate voiceDictationDelegate;
  private final EnumMap<TypingInput, Integer> keyboardEcho = new EnumMap<>(TypingInput.class);
  private final Map<String, Boolean> brailleKeyboardPackageCache = new HashMap<>();
  private @KeyboardEchoType int brailleKeyboardEcho = PREF_ECHO_CHARACTERS_AND_WORDS;

  private final TextEventHistory textEventHistory;
  private long lastKeyEventTime = -1;
  private boolean lastTextChangeEndedWord;

  @Nullable TextCursorTracker textCursorTracker;

  private final Collection<InterpretationConsumer> listeners = new ArrayList<>();

  // /////////////////////////////////////////////////////////////////////////////////
  // Construction

  public TextEventFilter(
      Context context,
      @Nullable TextCursorTracker textCursorTracker,
      TextEventHistory textEventHistory) {
    this.context = context;
    this.textCursorTracker = textCursorTracker;
    this.textEventHistory = textEventHistory;
  }

  ///////////////////////////////////////////////////////////////////////////////////
  // Methods

  public void setVoiceActionDelegate(@Nullable VoiceActionDelegate delegate) {
    voiceActionDelegate = delegate;
  }

  public void setVoiceDictationDelegate(@Nullable VoiceDictationDelegate delegate) {
    voiceDictationDelegate = delegate;
  }

  public void setKeyboardEcho(TypingInput input, @KeyboardEchoType int value) {
    keyboardEcho.put(input, value);
  }

  public void setBrailleKeyboardEcho(@KeyboardEchoType int value) {
    brailleKeyboardEcho = value;
  }

  public void setLastKeyEventTime(long time) {
    lastKeyEventTime = time;
  }

  public void addListener(InterpretationConsumer listener) {
    listeners.add(listener);
  }

  /**
   * Leaves out the speech of the cursor moves and traversals that {@code filter} says Meridian
   * already said. Listeners still get them, marked {@link
   * TextEventInterpreter.Interpretation#spokenFirst}.
   */
  public void setSpokenMoveFilter(@Nullable SpokenMoveFilter filter) {
    spokenMoveFilter = filter;
  }

  /** Whether voice recognition is active, during which cursor moves are not spoken. */
  public boolean isVoiceRecognitionActive() {
    return voiceActionDelegate != null && voiceActionDelegate.isVoiceRecognitionActive();
  }

  public void updateTextCursorTracker(AccessibilityEvent event, @Nullable EventId eventId) {
    // TODO: Has to move TextCursorTracker, together with TextEventInterpreter, to
    // pipeline. Also need to prepare a copy of TextEventInterpreter for switch-access.
    if (textCursorTracker != null) {
      // Prevent null check failure:
      // go/nullness-faq#i-checked-that-a-nullable-field-is-non-null-but-the-checker-is-still-complaining-that-it-could-be-null
      TextCursorTracker textCursorTrackerLocal = textCursorTracker;
      if ((textCursorTrackerLocal.getEventTypes() & event.getEventType()) != 0) {
        textCursorTrackerLocal.onAccessibilityEvent(event, eventId);
      }
    }
  }

  /** Filters out some text-events, and sends remaining text-event-interpretations to listeners. */
  @SuppressLint("SwitchIntDef") // Switch includes both text-event and accessibility-event types.
  public void filterAndSendInterpretation(
      AccessibilityEvent event,
      @Nullable EventId eventId,
      @Nullable TextEventInterpretation textEventInterpreted) {

    int eventType =
        (textEventInterpreted == null) ? event.getEventType() : textEventInterpreted.getEvent();
    // Asked of every such event, kept or dropped, so that the filter sees each move the app made.
    boolean spokenFirst =
        spokenMoveFilter != null
            && (event.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
                || event.getEventType()
                    == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY)
            && spokenMoveFilter.isSpokenFirst(event);

    switch (eventType) {
      case AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
        // For focus fallback events, drop events with a source node.
        {
          // Update cursor position when an empty edit text is focused. TalkBack will not receive
          // the initial {@link AccessibilityEvent#TYPE_VIEW_TEXT_SELECTION_CHANGED} event when an
          // empty edit text is focused, in which case we need to manually update the index.
          AccessibilityNodeInfoCompat source =
              AccessibilityNodeInfoUtils.toCompat(event.getSource());
          if (source != null) {
            if (AccessibilityNodeInfoUtils.isEmptyEditTextRegardlessOfHint(source)) {
              textEventHistory.setLastFromIndex(0);
              textEventHistory.setLastToIndex(0);
              textEventHistory.setLastNode(source.unwrap());
            }
          }
        }
        return;
        // Text input change
      }
      case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
          TextEventInterpretation.TEXT_CLEAR,
          TextEventInterpretation.TEXT_REMOVE,
          TextEventInterpretation.TEXT_ADD,
          TextEventInterpretation.TEXT_REPLACE,
          TextEventInterpretation.TEXT_PASSWORD_ADD,
          TextEventInterpretation.TEXT_PASSWORD_REMOVE,
          TextEventInterpretation.TEXT_PASSWORD_REPLACE -> {
        {
          boolean voiceRecognitionActive =
              voiceActionDelegate != null && voiceActionDelegate.isVoiceRecognitionActive();
          if (voiceDictationDelegate != null
              && textEventInterpreted != null
              && voiceRecognitionActive) {
            voiceDictationDelegate.onTextEventAndInterpretation(event, textEventInterpreted);
          }
          // A change that ends a word is kept even straight after another change, so that the
          // word is read when a keyboard corrects it and then adds the space. It is dropped when
          // the change before it ended a word too, as when an app sets the text again after it
          // changes, so that the word isn't read twice.
          boolean endsWord = endsWordToEcho(textEventInterpreted);
          boolean tooSoon = dropTextChangeEvent(event);
          if (tooSoon && (!endsWord || lastTextChangeEndedWord)) {
            return;
          }
          lastTextChangeEndedWord = endsWord;
          // Update text change history. A change kept although it came too soon is already
          // counted among the changes awaiting their selection events.
          if (!tooSoon) {
            // Compose text fields send the selection event before the text change event, and it
            // is already dropped.
            textEventHistory.setTextChangesAwaitingSelection(
                textEventHistory.takeSelectionBeforeTextChange(event, TEXT_SELECTION_DELAY)
                    ? 0
                    : 1);
          }
          textEventHistory.setLastTextChangeTime(event.getEventTime());
          textEventHistory.setLastTextChangePackageName(event.getPackageName());
          if (readKeyboardEcho(event) == PREF_ECHO_SILENT_TYPING
              || ImeEditFeedback.ownsDictationFeedback(event)
              || (getTypingInput(event.getEventTime()) != TypingInput.PHYSICAL_KEYBOARD
                  && ImeEditFeedback.ownsEditFeedback(event))) {
            return;
          }
          if (voiceRecognitionActive) {
            LogUtils.d(TAG, "Drop TYPE_VIEW_TEXT_CHANGED event: Voice recognition is active.");
            return;
          }
        }
        // Text input selection change
      }
      case AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
          AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY,
          TextEventInterpretation.SELECTION_FOCUS_EDIT_TEXT,
          TextEventInterpretation.SELECTION_MOVE_CURSOR_TO_BEGINNING,
          TextEventInterpretation.SELECTION_MOVE_CURSOR_TO_END,
          TextEventInterpretation.SELECTION_MOVE_CURSOR_NO_SELECTION,
          TextEventInterpretation.SELECTION_MOVE_CURSOR_WITH_SELECTION,
          TextEventInterpretation.SELECTION_MOVE_CURSOR_SELECTION_CLEARED,
          TextEventInterpretation.SELECTION_CUT,
          TextEventInterpretation.SELECTION_PASTE,
          TextEventInterpretation.SELECTION_TEXT_TRAVERSAL,
          TextEventInterpretation.SELECTION_SELECT_ALL,
          TextEventInterpretation.SELECTION_SELECT_ALL_WITH_KEYBOARD,
          TextEventInterpretation.SELECTION_RESET_SELECTION -> {
        {
          if (shouldSkipCursorMovementEvent(event) || shouldDropTextSelectionEvent(event)) {
            return;
          }
          // Update text selection history.
          if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            textEventHistory.setLastFromIndex(event.getFromIndex());
            textEventHistory.setLastToIndex(event.getToIndex());
          }
          if (ImeEditFeedback.ownsDictationFeedback(event)) {
            textEventHistory.setLastKeptTextSelection(null);
            return;
          }
          if (isVoiceRecognitionActive()) {
            textEventHistory.setLastKeptTextSelection(null);
            LogUtils.d(TAG, "Drop cursor event: Voice recognition is active.");
            return;
          }
        }
      }
      default -> {
        return;
        // Send only text-events to listeners / compositor.
      }
    }

    if (event.isPassword()
        && getTypingInput(event.getEventTime()) != TypingInput.PHYSICAL_KEYBOARD
        && isBundledBrailleInputMethodSelected()) {
      return;
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        || event.getEventType()
            == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) {
      textEventHistory.setLastKeptTextSelection(event);
    }

    if (spokenFirst) {
      LogUtils.d(TAG, "Text event already spoken: SandFly said the move before the app made it.");
    }
    TextEventInterpreter.Interpretation interpretation =
        new TextEventInterpreter.Interpretation(event, eventId, textEventInterpreted, spokenFirst);
    // Send interpretation to listeners.
    for (InterpretationConsumer listener : listeners) {
      listener.accept(interpretation);
    }
  }

  ////////////////////////////////////////////////////////////////////////////////////////////
  // Methods for filtering text input events

  private boolean dropTextChangeEvent(AccessibilityEvent event) {
    // Drop text change event if we're still waiting for a select event and
    // the change occurred too soon after the previous change.
    final long eventTime = event.getEventTime();
    if (textEventHistory.getTextChangesAwaitingSelection() > 0) {

      // If the state is still consistent, update the count and drop
      // the event, except when running on locales that don't support
      // text replacement due to character combination complexity.
      final boolean hasDelayElapsed =
          ((eventTime - textEventHistory.getLastTextChangeTime()) >= TEXT_CHANGED_DELAY);
      final boolean hasPackageChanged =
          !TextUtils.equals(
              event.getPackageName(), textEventHistory.getLastTextChangePackageName());
      boolean canReplace = context.getResources().getBoolean(R.bool.supports_text_replacement);
      if (!hasDelayElapsed && !hasPackageChanged && canReplace) {
        textEventHistory.incrementTextChangesAwaitingSelection(1);
        textEventHistory.setLastTextChangeTime(eventTime);
        return true;
      }

      // The state became inconsistent, so reset the counter.
      textEventHistory.setTextChangesAwaitingSelection(0);
    }

    return false;
  }

  private static boolean endsWordToEcho(@Nullable TextEventInterpretation interpretation) {
    return interpretation != null && !TextUtils.isEmpty(interpretation.getInitialWord());
  }

  @VisibleForTesting
  TypingInput getTypingInput(long textEventTime) {
    if (textEventTime - lastKeyEventTime < PHYSICAL_KEY_TIMEOUT) {
      return TypingInput.PHYSICAL_KEYBOARD;
    }
    return TypingInput.ON_SCREEN_KEYBOARD;
  }

  @KeyboardEchoType
  private int readKeyboardEcho(long textEventTime) {
    Integer echo = keyboardEcho.get(getTypingInput(textEventTime));
    return echo == null ? PREF_ECHO_CHARACTERS_AND_WORDS : echo;
  }

  @KeyboardEchoType
  private int readKeyboardEcho(AccessibilityEvent event) {
    if (getTypingInput(event.getEventTime()) != TypingInput.PHYSICAL_KEYBOARD
        && isBrailleKeyboardEvent(event)) {
      return brailleKeyboardEcho;
    }
    return readKeyboardEcho(event.getEventTime());
  }

  private boolean isBrailleKeyboardEvent(AccessibilityEvent event) {
    // A keyboard commits text into another application's EditText. Android sends the resulting
    // TYPE_VIEW_TEXT_CHANGED event from that host application, not from the keyboard package.
    // Check the selected input method first, so Braille echo works in messaging apps and browsers.
    if (isBrailleInputMethodSelected()) {
      return true;
    }
    CharSequence packageName = event.getPackageName();
    if (packageName == null) {
      return false;
    }
    String packageNameString = packageName.toString();
    Boolean cached = brailleKeyboardPackageCache.get(packageNameString);
    if (cached != null) {
      return cached;
    }
    boolean isBrailleKeyboard =
        BRAILLE_KEYBOARD_PACKAGE_NAME.equals(packageNameString)
            || packageNameString.toLowerCase(Locale.ROOT).contains("braille");
    if (!isBrailleKeyboard) {
      try {
        CharSequence label =
            context
                .getPackageManager()
                .getApplicationLabel(
                    context.getPackageManager().getApplicationInfo(packageNameString, 0));
        String normalizedLabel = label.toString().toLowerCase(Locale.ROOT);
        isBrailleKeyboard =
            normalizedLabel.contains("braille") || normalizedLabel.contains("chữ nổi");
      } catch (PackageManager.NameNotFoundException e) {
        isBrailleKeyboard = false;
      }
    }
    brailleKeyboardPackageCache.put(packageNameString, isBrailleKeyboard);
    return isBrailleKeyboard;
  }

  /**
   * Recognizes the selected Braille input method by its component name rather than the text
   * event's package, which usually belongs to the application receiving the text.
   */
  @VisibleForTesting
  static boolean isBrailleInputMethodId(@Nullable String inputMethodId) {
    if (TextUtils.isEmpty(inputMethodId)) {
      return false;
    }
    ComponentName component = ComponentName.unflattenFromString(inputMethodId);
    if (component == null) {
      return false;
    }
    // The Meridian Braille IME shares the screen reader's application package,
    // so identify it by the registered InputMethodService component.
    if ("com.Braille.BrailleKeyboardService".equals(component.getClassName())) {
      return true;
    }
    String packageName = component.getPackageName().toLowerCase(Locale.ROOT);
    return BRAILLE_KEYBOARD_PACKAGE_NAME.equals(packageName)
        || packageName.contains("braille");
  }

  boolean isBrailleInputMethodSelected() {
    if (context == null) {
      return false;
    }
    try {
      return isBrailleInputMethodId(
          Settings.Secure.getString(
              context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD));
    } catch (SecurityException exception) {
      // Some devices restrict access to the currently selected input method.
      return false;
    }
  }

  private boolean isBundledBrailleInputMethodSelected() {
    if (context == null) return false;
    try {
      String id = Settings.Secure.getString(
          context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
      ComponentName component = id == null ? null : ComponentName.unflattenFromString(id);
      return component != null && context.getPackageName().equals(component.getPackageName())
          && "com.Braille.BrailleKeyboardService".equals(component.getClassName());
    } catch (SecurityException exception) {
      return false;
    }
  }

  public boolean shouldEchoAddedText(long eventTime) {
    int echo = readKeyboardEcho(eventTime);
    return echo == PREF_ECHO_CHARACTERS || echo == PREF_ECHO_CHARACTERS_AND_WORDS;
  }

  public boolean shouldEchoAddedText(AccessibilityEvent event) {
    int echo = readKeyboardEcho(event);
    return echo == PREF_ECHO_CHARACTERS || echo == PREF_ECHO_CHARACTERS_AND_WORDS;
  }

  public boolean shouldEchoInitialWords(long eventTime) {
    int echo = readKeyboardEcho(eventTime);
    return echo == PREF_ECHO_WORDS || echo == PREF_ECHO_CHARACTERS_AND_WORDS;
  }

  public boolean shouldEchoInitialWords(AccessibilityEvent event) {
    int echo = readKeyboardEcho(event);
    return echo == PREF_ECHO_WORDS || echo == PREF_ECHO_CHARACTERS_AND_WORDS;
  }

  private boolean shouldSkipCursorMovementEvent(AccessibilityEvent event) {
    AccessibilityEvent lastKeptTextSelection = textEventHistory.getLastKeptTextSelection();
    if (lastKeptTextSelection == null) {
      return false;
    }

    // If event is at least X later than previous event, then keep it.
    long elapsed = event.getEventTime() - lastKeptTextSelection.getEventTime();
    if (elapsed < 0 || elapsed > CURSOR_MOVEMENT_EVENTS_DELAY) {
      textEventHistory.setLastKeptTextSelection(null);
      return false;
    }

    // If event has the same type as previous, it is from a different action, so keep it.
    if (event.getEventType() == lastKeptTextSelection.getEventType()) {
      return false;
    }

    // If text-selection-change is followed by text-move-with-granularity, skip movement.
    if (lastKeptTextSelection.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        && event.getEventType()
            == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) {
      int destination =
          event.getAction() == AccessibilityNodeInfoCompat.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
              ? Math.min(event.getFromIndex(), event.getToIndex())
              : Math.max(event.getFromIndex(), event.getToIndex());
      if (destination < 0
          || lastKeptTextSelection.getToIndex() != destination
          || event.getWindowId() != lastKeptTextSelection.getWindowId()
          || !TextUtils.equals(event.getPackageName(), lastKeptTextSelection.getPackageName())) {
        return false;
      }
      AccessibilityNodeInfo source = event.getSource();
      AccessibilityNodeInfo previousSource = lastKeptTextSelection.getSource();
      try {
        return source != null && source.equals(previousSource);
      } finally {
        if (source != null) source.recycle();
        if (previousSource != null) previousSource.recycle();
      }
    }

    return false;
  }

  private boolean shouldDropTextSelectionEvent(AccessibilityEvent event) {
    // Keep all events other than text-selection.
    final int eventType = event.getEventType();
    if (eventType != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
      return false;
    }

    // Drop selected events until we've matched the number of changed
    // events. This prevents TalkBack from speaking automatic cursor
    // movement events that result from typing.
    if (textEventHistory.getTextChangesAwaitingSelection() > 0) {
      final boolean hasDelayElapsed =
          ((event.getEventTime() - textEventHistory.getLastTextChangeTime())
              >= TEXT_SELECTION_DELAY);
      final boolean hasPackageChanged =
          !TextUtils.equals(
              event.getPackageName(), textEventHistory.getLastTextChangePackageName());

      // If the state is still consistent, update the count and drop the event.
      if (!hasDelayElapsed && !hasPackageChanged) {
        textEventHistory.incrementTextChangesAwaitingSelection(-1);
        textEventHistory.setLastFromIndex(event.getFromIndex());
        textEventHistory.setLastToIndex(event.getToIndex());
        textEventHistory.setLastNode(event.getSource());
        return true;
      }

      // The state became inconsistent, so reset the counter.
      textEventHistory.setTextChangesAwaitingSelection(0);
    }

    // Drop selection events from views that don't have input focus.
    final AccessibilityRecordCompat record = AccessibilityEventCompat.asRecord(event);
    final AccessibilityNodeInfoCompat source = record.getSource();
    boolean isFocused = source != null && source.isFocused();
    if (!isFocused) {
      LogUtils.d(TAG, "Dropped text-selection event from non-focused field");
      return true;
    }

    return false;
  }
}
