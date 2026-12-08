package com.google.android.accessibility.utils.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.monitor.InputModeTracker;
import com.google.android.accessibility.utils.output.ActorStateProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TextEventInterpreterChangeRangeTest {
  private TextEventInterpreter interpreter;

  @Before
  public void setUp() {
    TextEventHistory history = new TextEventHistory();
    interpreter =
        new TextEventInterpreter(
            RuntimeEnvironment.getApplication(),
            new TextCursorTracker(),
            new InputModeTracker(),
            history,
            new ActorStateProvider() {},
            null,
            null,
            new TextEventFilter(RuntimeEnvironment.getApplication(), null, history),
            false,
            false);
    ShadowLog.clear();
  }

  @Test
  public void deletingAtTheEndHasNoInvalidAddedRange() {
    TextEventInterpretation result = interpret("hello", "hell", 4, 0, 1);

    assertEquals(TextEventInterpretation.TEXT_REMOVE, result.getEvent());
    assertEquals("o", result.getRemovedText().toString());
    assertEquals("", result.getAddedText().toString());
    assertFalse(
        ShadowLog.getLogsForTag("TextEventInterpreter").stream()
            .anyMatch(log -> log.msg.contains("Invalid indices")));
  }

  @Test
  public void deletingFromTheMiddleKeepsTheRemovedText() {
    TextEventInterpretation result = interpret("one two", "one wo", 4, 0, 1);

    assertEquals(TextEventInterpretation.TEXT_REMOVE, result.getEvent());
    assertEquals("t", result.getRemovedText().toString());
    assertEquals("", result.getAddedText().toString());
  }

  @Test
  public void malformedReplacementIsNotSpoken() {
    TextEventInterpretation result = interpret("abc", "abcde", 3, 3, 1);

    assertEquals(TextEventInterpretation.CHANGE_INVALID, result.getEvent());
  }

  @Test
  public void malformedRangeDiagnosticsDoNotContainFieldText() {
    String sensitiveText = "private-value";
    TextEventInterpretation result =
        interpret("", sensitiveText, sensitiveText.length(), sensitiveText.length(), 0);

    assertEquals(TextEventInterpretation.CHANGE_INVALID, result.getEvent());
    assertFalse(
        ShadowLog.getLogsForTag("TextEventInterpreter").stream()
            .anyMatch(log -> log.msg.contains(sensitiveText)));
  }

  @Test
  public void clearingAFieldWithAHintStillAnnouncesClear() {
    TextEventInterpretation result = interpret("hello", "Name", 0, 0, 5);

    assertEquals(TextEventInterpretation.TEXT_CLEAR, result.getEvent());
  }

  private TextEventInterpretation interpret(
      String before, String after, int from, int added, int removed) {
    AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED);
    event.setEventTime(10_000);
    event.setPackageName("com.example.editor");
    event.setBeforeText(before);
    event.getText().add(after);
    event.setFromIndex(from);
    event.setAddedCount(added);
    event.setRemovedCount(removed);
    return interpreter.interpret(event, true, true);
  }
}
