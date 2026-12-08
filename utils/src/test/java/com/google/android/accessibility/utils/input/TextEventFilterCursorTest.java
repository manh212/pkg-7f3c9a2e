package com.google.android.accessibility.utils.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import com.google.android.accessibility.utils.monitor.VoiceActionDelegate;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TextEventFilterCursorTest {
  private static final long START = 10_000;
  private final List<Integer> sent = new ArrayList<>();
  private TextEventFilter filter;
  private TextEventHistory history;
  private AccessibilityNodeInfo node;
  private boolean recognizing;

  @Before
  public void setUp() {
    history = new TextEventHistory();
    filter = new TextEventFilter(RuntimeEnvironment.getApplication(), null, history);
    filter.setVoiceActionDelegate(
        new VoiceActionDelegate() {
          @Override
          public boolean isVoiceRecognitionActive() {
            return recognizing;
          }
        });
    filter.addListener(result -> sent.add(result.event.getEventType()));
    node = field();
  }

  @Test
  public void suppressedSelectionTracksTheCursorWithoutClaimingSpeech() {
    send(selection(START, 3));
    sent.clear();
    recognizing = true;
    send(selection(START + 20, 7));

    assertEquals(List.of(), sent);
    assertEquals(7, history.getLastFromIndex());
    assertEquals(7, history.getLastToIndex());
    assertNull(history.getLastKeptTextSelection());
  }

  @Test
  public void traversalSpeaksWhenRecognitionEndsAfterTheSelection() {
    recognizing = true;
    send(selection(START, 3));
    recognizing = false;
    send(traversal(START + 30, 0, 3, true));

    assertEquals(
        List.of(AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY), sent);
  }

  @Test
  public void activeRecognitionSuppressesTheWholeCursorMove() {
    recognizing = true;
    send(selection(START, 3));
    send(traversal(START + 30, 0, 3, true));

    assertEquals(List.of(), sent);
    assertNull(history.getLastKeptTextSelection());
  }

  @Test
  public void matchingForwardSelectionAndTraversalSpeakOnce() {
    send(selection(START, 3));
    send(traversal(START + 30, 0, 3, true));

    assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED), sent);
  }

  @Test
  public void matchingBackwardSelectionAndTraversalSpeakOnce() {
    send(selection(START, 4));
    send(traversal(START + 30, 4, 7, false));

    assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED), sent);
  }

  @Test
  public void aRapidMoveToAnotherWordStillSpeaks() {
    send(selection(START, 3));
    send(traversal(START + 30, 4, 7, true));

    assertEquals(2, sent.size());
  }

  @Test
  public void anotherFieldDoesNotShareTheSelectionHistory() {
    send(selection(START, 3));
    AccessibilityEvent traversal = traversal(START + 30, 0, 3, true);
    shadowOf(traversal).setSourceNode(field());
    send(traversal);

    assertEquals(2, sent.size());
  }

  @Test
  public void aTraversalWithNoSourceKeepsItsFallbackSpeech() {
    send(selection(START, 3));
    AccessibilityEvent traversal = traversal(START + 30, 0, 3, true);
    shadowOf(traversal).setSourceNode(null);
    send(traversal);

    assertEquals(2, sent.size());
  }

  @Test
  public void anEarlierTraversalIsNotADuplicateOfALaterSelection() {
    send(selection(START, 3));
    send(traversal(START - 10, 0, 3, true));

    assertEquals(2, sent.size());
  }

  @Test
  public void aLaterMoveToTheSameWordStillSpeaks() {
    send(selection(START, 3));
    send(traversal(START + 200, 0, 3, true));

    assertEquals(2, sent.size());
  }

  @Test
  public void imeDictationOwnsBothEventsWithoutLeavingSilentHistory() {
    ImeEditFeedback.recordDictationEdit(node);
    long time = SystemClock.uptimeMillis() + 10;
    send(selection(time, 3));
    send(traversal(time + 20, 0, 3, true));

    assertEquals(List.of(), sent);
    assertNull(history.getLastKeptTextSelection());

    send(traversal(time + 1000, 4, 7, true));
    assertEquals(
        List.of(AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY), sent);
  }

  private AccessibilityNodeInfo field() {
    AccessibilityNodeInfo field =
        new EditText(RuntimeEnvironment.getApplication()).createAccessibilityNodeInfo();
    field.setFocused(true);
    field.setEditable(true);
    return field;
  }

  private AccessibilityEvent selection(long time, int cursor) {
    AccessibilityEvent event = event(AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED, time);
    event.setFromIndex(cursor);
    event.setToIndex(cursor);
    return event;
  }

  private AccessibilityEvent traversal(long time, int from, int to, boolean forward) {
    AccessibilityEvent event =
        event(AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY, time);
    event.setFromIndex(from);
    event.setToIndex(to);
    event.setMovementGranularity(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD);
    event.setAction(
        forward
            ? AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
            : AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY);
    return event;
  }

  private AccessibilityEvent event(int type, long time) {
    AccessibilityEvent event = AccessibilityEvent.obtain(type);
    event.setEventTime(time);
    event.setPackageName("com.example.editor");
    event.getText().add("one two three");
    event.setItemCount(13);
    shadowOf(event).setSourceNode(node);
    return event;
  }

  private void send(AccessibilityEvent event) {
    filter.filterAndSendInterpretation(event, null, null);
  }
}
