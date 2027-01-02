package com.google.android.accessibility.talkback.interpreters;

import static org.junit.Assert.assertEquals;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.ActorStateWritable;
import com.google.android.accessibility.talkback.actor.AutoScrollActor;
import com.google.android.accessibility.talkback.compositor.GlobalVariables;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForScreenStateChange;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class InputFocusInterpreterTest {

  public static class TestService extends AccessibilityService {
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
  }

  private InputFocusInterpreter interpreter;
  private List<AccessibilityNodeInfoCompat> targeted;
  private AccessibilityNodeInfoCompat currentAccessibilityFocus;

  @Before
  public void setUp() {
    TestService service = Robolectric.setupService(TestService.class);
    FormFactorUtils.initialize(service);
    FocusProcessorForScreenStateChange.setFocusNewWindows(true);
    InputFocusInterpreter.setLastKeyDownTime(0L);
    targeted = new ArrayList<>();
    AccessibilityFocusActionHistory history = new AccessibilityFocusActionHistory(service);
    GlobalVariables globalVariables = new GlobalVariables(service, null, null, null);
    currentAccessibilityFocus = null;
    FocusFinder focusFinder =
        new FocusFinder(service) {
          @Override
          public AccessibilityNodeInfoCompat findFocusCompat(int focusType) {
            if (focusType == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) {
              return currentAccessibilityFocus;
            }
            return super.findFocusCompat(focusType);
          }
        };
    interpreter =
        new InputFocusInterpreter(
            (eventId, event, node) -> targeted.add(node), focusFinder, globalVariables);
    interpreter.setActorState(
        new ActorState(
            new ActorStateWritable(
                null,
                null,
                null,
                new AutoScrollActor().stateReader,
                history.reader,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null)));
  }

  @After
  public void tearDown() {
    InputFocusInterpreter.setLastKeyDownTime(0L);
  }

  private static AccessibilityNodeInfoCompat makeNode(String className, boolean editable) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setPackageName("com.example.app");
    info.setClassName(className);
    info.setText("Label");
    info.setVisibleToUser(true);
    info.setEnabled(true);
    info.setFocusable(true);
    info.setClickable(true);
    info.setEditable(editable);
    info.setBoundsInScreen(new Rect(0, 0, 300, 100));
    AccessibilityWindowInfo window = new AccessibilityWindowInfo();
    shadowOf(window).setId(12);
    shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    shadowOf(info).setAccessibilityWindowInfo(window);
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  private static AccessibilityEvent viewFocusedEvent(
      AccessibilityNodeInfoCompat node, long eventTime) {
    AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED);
    event.setEventTime(eventTime);
    shadowOf(event).setSourceNode(node.unwrap());
    return event;
  }

  @Test
  public void phoneIgnoresUnpromptedButtonInputFocusButAllowsEditableAndHardwareKey() {
    long now = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat button = makeNode("android.widget.Button", false);
    AccessibilityNodeInfoCompat editText = makeNode("android.widget.EditText", true);

    interpreter.onAccessibilityEvent(viewFocusedEvent(button, now), null);
    assertEquals(0, targeted.size());

    interpreter.onAccessibilityEvent(viewFocusedEvent(editText, now), null);
    assertEquals(1, targeted.size());

    InputFocusInterpreter.setLastKeyDownTime(now + 100L);
    interpreter.onAccessibilityEvent(viewFocusedEvent(button, now + 200L), null);
    assertEquals(2, targeted.size());
  }

  @Test
  public void phoneIgnoresAppEditTextInputFocusWhileAccessibilityFocusIsInImeWindow() {
    long now = SystemClock.uptimeMillis();
    AccessibilityNodeInfo imeKeyInfo = AccessibilityNodeInfo.obtain();
    imeKeyInfo.setPackageName("com.google.android.inputmethod.latin");
    imeKeyInfo.setClassName("android.widget.Button");
    imeKeyInfo.setText("1");
    imeKeyInfo.setVisibleToUser(true);
    imeKeyInfo.setEnabled(true);
    imeKeyInfo.setFocusable(true);
    imeKeyInfo.setClickable(true);
    imeKeyInfo.setBoundsInScreen(new Rect(0, 1500, 300, 1700));
    AccessibilityWindowInfo imeWindow = new AccessibilityWindowInfo();
    shadowOf(imeWindow).setId(25);
    shadowOf(imeWindow).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD);
    shadowOf(imeKeyInfo).setAccessibilityWindowInfo(imeWindow);
    currentAccessibilityFocus = AccessibilityNodeInfoCompat.wrap(imeKeyInfo);

    AccessibilityNodeInfoCompat pinBox2 = makeNode("android.widget.EditText", true);
    interpreter.onAccessibilityEvent(viewFocusedEvent(pinBox2, now), null);
    assertEquals(0, targeted.size());

    InputFocusInterpreter.setLastKeyDownTime(now + 50L);
    interpreter.onAccessibilityEvent(viewFocusedEvent(pinBox2, now + 100L), null);
    assertEquals(1, targeted.size());

    InputFocusInterpreter.setLastKeyDownTime(0L);
    currentAccessibilityFocus = makeNode("android.widget.Button", false);
    interpreter.onAccessibilityEvent(viewFocusedEvent(pinBox2, now + 200L), null);
    assertEquals(2, targeted.size());
  }
}
