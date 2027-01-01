package com.google.android.accessibility.talkback.selector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.accessibility.AccessibilityNodeInfo;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.gesture.ReverseSwipeSettings;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class NavigationModeTest {
  private Context context;
  private SharedPreferences prefs;
  private String upDownKey;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
    upDownKey = context.getString(R.string.pref_shortcut_up_and_down_key);
  }

  @Test
  public void startsInModeOne() {
    assertFalse(NavigationMode.isModeTwo(context));
  }

  @Test
  public void enteringModeTwoReleasesUpDownAndRestoresModeOneGesture() {
    prefs.edit().putString(upDownKey, "mode-one-action").commit();
    NavigationMode.setMode(context, "2");
    assertTrue(NavigationMode.isModeTwo(context));
    assertEquals(
        context.getString(SelectorController.Setting.GRANULARITY_DEFAULT.prefValueResId),
        prefs.getString(context.getString(R.string.pref_current_selector_setting_key), null));
    assertEquals(context.getString(R.string.shortcut_value_unassigned),
        prefs.getString(upDownKey, null));

    prefs.edit().putString(upDownKey, "mode-two-action").commit();
    NavigationMode.setMode(context, "1");
    assertFalse(NavigationMode.isModeTwo(context));
    assertEquals("mode-one-action", prefs.getString(upDownKey, null));

    NavigationMode.setMode(context, "2");
    assertEquals("mode-two-action", prefs.getString(upDownKey, null));
  }

  @Test
  public void swipeDirectionsOnlyOverrideFourSingleSwipes() {
    assertEquals(NavigationMode.SwipeAction.SELECT_PREVIOUS,
        NavigationMode.swipeAction(AccessibilityService.GESTURE_SWIPE_UP));
    assertEquals(NavigationMode.SwipeAction.SELECT_NEXT,
        NavigationMode.swipeAction(AccessibilityService.GESTURE_SWIPE_DOWN));
    assertEquals(NavigationMode.SwipeAction.ADJUST_PREVIOUS,
        NavigationMode.swipeAction(AccessibilityService.GESTURE_SWIPE_LEFT));
    assertEquals(NavigationMode.SwipeAction.ADJUST_NEXT,
        NavigationMode.swipeAction(AccessibilityService.GESTURE_SWIPE_RIGHT));
    assertEquals(NavigationMode.SwipeAction.NONE,
        NavigationMode.swipeAction(AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN));
  }

  @Test
  public void reversedSwipeMappingSwapsSelectAndAdjustAxesInModeTwo() {
    assertEquals(
        NavigationMode.SwipeAction.SELECT_PREVIOUS,
        NavigationMode.swipeAction(
            ReverseSwipeSettings.mapTouchGesture(AccessibilityService.GESTURE_SWIPE_LEFT, true)));
    assertEquals(
        NavigationMode.SwipeAction.SELECT_NEXT,
        NavigationMode.swipeAction(
            ReverseSwipeSettings.mapTouchGesture(AccessibilityService.GESTURE_SWIPE_RIGHT, true)));
    assertEquals(
        NavigationMode.SwipeAction.ADJUST_PREVIOUS,
        NavigationMode.swipeAction(
            ReverseSwipeSettings.mapTouchGesture(AccessibilityService.GESTURE_SWIPE_UP, true)));
    assertEquals(
        NavigationMode.SwipeAction.ADJUST_NEXT,
        NavigationMode.swipeAction(
            ReverseSwipeSettings.mapTouchGesture(AccessibilityService.GESTURE_SWIPE_DOWN, true)));
  }

  @Test
  public void swipeUpFromAnyControlJumpsToActionsAndContinuesFromPreviousAnchor() {
    ModeTwoActionsNavigator navigator = new ModeTwoActionsNavigator();
    List<String> cycle = Arrays.asList("default", "characters", "words", "lines");
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setSource(new android.view.View(context), 1);

    ModeTwoActionsNavigator.StepResult firstUp =
        navigator.step(cycle, "words", "actions", "default", true, false, node);
    assertNotNull(firstUp);
    assertEquals("actions", firstUp.itemId);
    assertTrue(firstUp.jumpedToActions);

    ModeTwoActionsNavigator.StepResult secondUp =
        navigator.step(cycle, "actions", "actions", "default", true, false, node);
    assertNotNull(secondUp);
    assertEquals("characters", secondUp.itemId);
    assertFalse(secondUp.jumpedToActions);

    ModeTwoActionsNavigator.StepResult thirdUp =
        navigator.step(cycle, "characters", "actions", "default", true, false, node);
    assertNotNull(thirdUp);
    assertEquals("default", thirdUp.itemId);
    assertFalse(thirdUp.jumpedToActions);
  }

  @Test
  public void swipeDownFromActionsReturnsToOriginalControlAndRearmsJump() {
    ModeTwoActionsNavigator navigator = new ModeTwoActionsNavigator();
    List<String> cycle = Arrays.asList("default", "characters", "words", "lines");
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setSource(new android.view.View(context), 2);

    ModeTwoActionsNavigator.StepResult up =
        navigator.step(cycle, "words", "actions", "default", true, false, node);
    assertNotNull(up);
    assertEquals("actions", up.itemId);

    ModeTwoActionsNavigator.StepResult down =
        navigator.step(cycle, "actions", "actions", "default", true, true, node);
    assertNotNull(down);
    assertEquals("words", down.itemId);
    assertFalse(down.jumpedToActions);

    ModeTwoActionsNavigator.StepResult upAgain =
        navigator.step(cycle, "words", "actions", "default", true, false, node);
    assertNotNull(upAgain);
    assertEquals("actions", upAgain.itemId);
    assertTrue(upAgain.jumpedToActions);
  }

  @Test
  public void focusChangeRestoresPreviousControlAndRearmsActionsOnNewNode() {
    ModeTwoActionsNavigator navigator = new ModeTwoActionsNavigator();
    List<String> cycle = Arrays.asList("default", "words");
    AccessibilityNodeInfo firstNode = AccessibilityNodeInfo.obtain();
    firstNode.setSource(new android.view.View(context), 10);
    AccessibilityNodeInfo secondNode = AccessibilityNodeInfo.obtain();
    secondNode.setSource(new android.view.View(context), 20);

    navigator.step(cycle, "words", "actions", "default", true, false, firstNode);
    assertTrue(navigator.isSameFocusedNode(firstNode));
    assertNull(navigator.onFocusChanged(firstNode));

    assertEquals("words", navigator.onFocusChanged(secondNode));

    ModeTwoActionsNavigator.StepResult upOnSecond =
        navigator.step(cycle, "words", "actions", "default", true, false, secondNode);
    assertNotNull(upOnSecond);
    assertEquals("actions", upOnSecond.itemId);
    assertTrue(upOnSecond.jumpedToActions);
  }

  @Test
  public void singleDefaultCycleReturnsCleanlyFromActions() {
    ModeTwoActionsNavigator navigator = new ModeTwoActionsNavigator();
    List<String> cycle = Collections.singletonList("default");
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setSource(new android.view.View(context), 30);

    ModeTwoActionsNavigator.StepResult up =
        navigator.step(cycle, "default", "actions", "default", true, false, node);
    assertNotNull(up);
    assertEquals("actions", up.itemId);

    ModeTwoActionsNavigator.StepResult secondUp =
        navigator.step(cycle, "actions", "actions", "default", true, false, node);
    assertNotNull(secondUp);
    assertEquals("default", secondUp.itemId);
    assertFalse(secondUp.jumpedToActions);
  }
}
