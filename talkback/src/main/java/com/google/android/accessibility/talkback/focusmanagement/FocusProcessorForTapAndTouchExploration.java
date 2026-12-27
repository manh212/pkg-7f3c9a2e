/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.google.android.accessibility.talkback.focusmanagement;

import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_END;
import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START;
import static androidx.core.view.accessibility.AccessibilityWindowInfoCompat.TYPE_INPUT_METHOD;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.CONTINUED_GESTURE_TOUCH_START;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.LIFT;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.LONG_PRESS;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TAP;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TOUCH_ENTERED_UNFOCUSED_NODE;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TOUCH_FOCUSED_NODE;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TOUCH_NOTHING;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TOUCH_START;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.TOUCH_UNFOCUSED_NODE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.GESTURE_LIFT_TO_TYPE;
import static com.google.android.accessibility.talkback.compositor.Compositor.EVENT_INPUT_DESCRIBE_NODE;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.Performance.EVENT_TYPE_ACCESSIBILITY;
import static com.google.android.accessibility.utils.output.SpeechController.UTTERANCE_GROUP_KEYBOARD;

import android.content.Context;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.ViewConfiguration;
import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityWindowInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Interpretation;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction;
import com.google.android.accessibility.talkback.scripting.Scripts;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.WeakReferenceHandler;

/** Event interpreter to handle accessibility focus during touch interaction. */
public class FocusProcessorForTapAndTouchExploration {
  /** This specifies TalkBack supported type confirmation */
  public static final int DOUBLE_TAP = 0;
  public static final int LIFT_TO_TYPE = 1;
  // When set to this mode, all keys(including the function keys) from the input type window are
  // interpreted as text entry keys.
  public static final int FORCE_LIFT_TO_TYPE_ON_IME = 2;
  // Like FORCE_LIFT_TO_TYPE_ON_IME, but the key that sends or submits, such as Enter, Done, or
  // Send, still needs a double-tap.
  public static final int LIFT_TO_TYPE_EXCEPT_ACTION_KEY = 3;
  // Like FORCE_LIFT_TO_TYPE_ON_IME, but the keyboard window is also kept in a gesture-detection
  // passthrough region, so touches there are not held for gesture classification and the key is
  // typed as soon as the finger lifts.
  public static final int SINGLE_TAP_TO_TYPE = 5;
  public static final int DIRECT_SILENT_TYPING = 6;

  /**
   * Typing method options: can be DOUBLE_TAP, LIFT_TO_TYPE, FORCE_LIFT_TO_TYPE_ON_IME,
   * LIFT_TO_TYPE_EXCEPT_ACTION_KEY, or SINGLE_TAP_TO_TYPE.
   */
  @IntDef({
    DOUBLE_TAP,
    LIFT_TO_TYPE,
    FORCE_LIFT_TO_TYPE_ON_IME,
    LIFT_TO_TYPE_EXCEPT_ACTION_KEY,
    SINGLE_TAP_TO_TYPE,
    DIRECT_SILENT_TYPING
  })
  public @interface TypingMethod {}

  public static final String IME_ACTION_KEY_ID_SUFFIX = ":id/key_pos_ime_action";

  /** Returns whether {@code typingMethod} lifts to type every key in the keyboard. */
  public static boolean liftsToTypeAnyKey(@TypingMethod int typingMethod) {
    return typingMethod == FORCE_LIFT_TO_TYPE_ON_IME
        || typingMethod == LIFT_TO_TYPE_EXCEPT_ACTION_KEY
        || typingMethod == SINGLE_TAP_TO_TYPE;
  }

  /**
   * Returns whether lifting the finger on {@code key} in the keyboard types it with {@code
   * typingMethod}. The keyboard's action key needs a double-tap with {@link
   * #LIFT_TO_TYPE_EXCEPT_ACTION_KEY}. Returns false if there's no key, such as when the finger
   * lifts where nothing can take focus.
   */
  public static boolean liftsToType(
      @TypingMethod int typingMethod, @Nullable AccessibilityNodeInfoCompat key) {
    if (key == null) {
      return false;
    }
    if (typingMethod == LIFT_TO_TYPE_EXCEPT_ACTION_KEY) {
      String id = key.getViewIdResourceName();
      return id == null || !id.endsWith(IME_ACTION_KEY_ID_SUFFIX);
    }
    return typingMethod == FORCE_LIFT_TO_TYPE_ON_IME
        || typingMethod == SINGLE_TAP_TO_TYPE
        || (typingMethod == LIFT_TO_TYPE && Role.getRole(key) == Role.ROLE_TEXT_ENTRY_KEY);
  }

  /** The timeout after which an event is no longer considered a tap. */
  private static final long TAP_TIMEOUT_MS = ViewConfiguration.getJumpTapTimeout();

  private static final long SINGLE_TAP_EARLY_END_DELAY_MS = 100;
  private static final long DIRECT_KEYBOARD_TOUCH_DELIVERY_MS = 32;

  // It is copied from  Gboard's code.
  private static final long LIFT_TO_TYPE_LONG_PRESS_DELAY_MS = 3000;

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private Pipeline.InterpretationReceiver interpretationReceiver;
  private ActorState actorState;
  private long longPressDuration = LIFT_TO_TYPE_LONG_PRESS_DELAY_MS;
  private final PostDelayHandler postDelayHandler;

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Settings

  private boolean isSingleTapEnabled = false;

  /** Indicates the current input type. */
  @TypingMethod private int typingMethod = LIFT_TO_TYPE;

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Boolean values representing states in the state machine.

  /**
   * Whether the interaction might lead to refocus action.
   *
   * <p>It's initially set to {@code true}. It's set to {@code false} if:
   *
   * <ul>
   *   <li>{@link SpeechController} is speaking on {@link
   *       TouchExplorationAction#TOUCH_INTERACTION_START} action
   *   <li>When the first non-null focusable node is touched, the node is not accessibility focused.
   * </ul>
   */
  private boolean mayBeRefocusAction = true;

  /**
   * Whether the interaction might lead to single tap(click) action.
   *
   * <p>It's initially set to {@code true}. It's set to {@code false} if:
   *
   * <ul>
   *   <li>The first focusable node being touched is not already accessibilityy focused.
   *   <li>The user touches on more than on focusable node during the interaction.
   * </ul>
   */
  private boolean mayBeSingleTap = true;

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Important nodes during the touch interaction.

  // Whether the user hovers enter any node during touch exploration.
  private boolean hasHoveredEnterNode = false;

  // The last focusable node being touched.
  @Nullable private AccessibilityNodeInfoCompat lastFocusableNodeBeingTouched;

  /**
   * Whether the interaction might lead to a click action.
   *
   * <p>It's initially set to {@code true}. It's set to {@code false} if the last touched node
   * performs a long click action:
   */
  private boolean mayBeLiftToType = true;

  // When Split-tapping triggered, we record & skip the Lift-to-type decision, to avoid the double
  // input phenomenon, until the touch interaction end.
  private boolean isSplitTap = false;

  // Whether the current touch interaction was already ended early, from its hover exit, so the
  // framework's own touch interaction end, which arrives later, must not type the key again.
  private boolean touchEndConsumed = false;

  // A hover exit also occurs between keys, including a brief exit and return to the same
  // virtual key. Only an Android interaction end can commit a mode-5 keyboard target.
  private long directTouchStart = -1;
  private int directImeWindowId = -1;
  private boolean directKeyboardTarget;

  private long touchInteractionStartTime;
  private long lastDirectKeyboardTouchDown = -1;
  private @Nullable EventId pendingKeyboardSpeechInterrupt;
  private final Runnable interruptPendingKeyboardSpeech = this::finishPendingKeyboardSpeechInterrupt;
  private final Context context;
  private final TalkBackAnalytics analytics;
  private final boolean splitTapEverywhere;

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Contstructor methods

  public FocusProcessorForTapAndTouchExploration(Context context, TalkBackAnalytics analytics) {
    this.context = context;
    this.analytics = analytics;
    this.splitTapEverywhere =
        FeatureSupport.supportSplitTapEverywhere() && FeatureFlagReader.splitTapEverywhere(context);
    postDelayHandler = new PostDelayHandler(this, longPressDuration);
  }

  public boolean isEnableLiftToType() {
    return typingMethod != DOUBLE_TAP;
  }

  public void setInterpretationReceiver(Pipeline.InterpretationReceiver interpretationReceiver) {
    this.interpretationReceiver = interpretationReceiver;
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Setters and getters for Setting values.

  public void setSingleTapEnabled(boolean enabled) {
    isSingleTapEnabled = enabled;
  }

  public boolean getSingleTapEnabled() {
    return isSingleTapEnabled;
  }

  public boolean onTouchExplorationAction(
      TouchExplorationAction touchExplorationAction, EventId eventId) {

    return switch (touchExplorationAction.type) {
      case TouchExplorationAction.TOUCH_INTERACTION_START -> handleTouchInteractionStart(eventId);
      case TouchExplorationAction.HOVER_ENTER ->
          handleHoverEnterNode(touchExplorationAction.touchedFocusableNode, eventId);
      case TouchExplorationAction.HOVER_EXIT ->
          handleHoverExitNode(touchExplorationAction.touchedFocusableNode);
      case TouchExplorationAction.TOUCH_INTERACTION_END -> handleTouchInteractionEnd(eventId);
      default ->
          // Do nothing.
          false;
    };
  }

  public void onDirectKeyboardTouchDown() {
    lastDirectKeyboardTouchDown = SystemClock.uptimeMillis();
    cancelPendingKeyboardSpeechInterrupt();
  }

  /**
   * Handles the beginning of a new touch interaction event. It cancels the ongoing speech and reset
   * variables.
   *
   * @return {@code true} if successfully performs an accessibility action.
   */
  private boolean handleTouchInteractionStart(EventId eventId) {
    // Reset cached information at the beginning of a new touch interaction cycle.
    reset();
    cancelPendingKeyboardSpeechInterrupt();

    touchInteractionStartTime = SystemClock.uptimeMillis();
    if (typingMethod == SINGLE_TAP_TO_TYPE && eventId != null
        && eventId.getEventType() == EVENT_TYPE_ACCESSIBILITY
        && eventId.getEventSubtype() == TYPE_TOUCH_INTERACTION_START) {
      directTouchStart = eventId.getEventTimeMs();
    }

    interpretationReceiver.input(eventId, null, Interpretation.TouchInteraction.create(true));
    requestSpeechInterruptAtTouchStart(eventId, TOUCH_START);
    return false;
  }

  public void onContinuedGestureTouchDown(long eventTime) {
    cancelPendingKeyboardSpeechInterrupt();
    requestSpeechInterruptAtTouchStart(
        new EventId(eventTime, EVENT_TYPE_ACCESSIBILITY, TYPE_TOUCH_INTERACTION_START),
        CONTINUED_GESTURE_TOUCH_START);
  }

  private void requestSpeechInterruptAtTouchStart(
      EventId eventId, Interpretation.Touch.Action action) {
    if (actorState.getSpeechState().isSpeaking()) {
      // We refocus and re-announce a node if TalkBack is currently speaking.
      mayBeRefocusAction = true;
      if (typingMethod != SINGLE_TAP_TO_TYPE && eventId != null && isSpeakingKeyboard()) {
        if (eventId.getEventTimeMs() > lastDirectKeyboardTouchDown) {
          pendingKeyboardSpeechInterrupt = eventId;
          postDelayHandler.postDelayed(
              interruptPendingKeyboardSpeech, DIRECT_KEYBOARD_TOUCH_DELIVERY_MS);
        }
      } else {
        interruptSpeechAtTouchStart(eventId, action);
      }
    }
  }

  private boolean isSpeakingKeyboard() {
    return actorState.getSpeechState().isSpeakingInUtteranceGroup(UTTERANCE_GROUP_KEYBOARD);
  }

  private void cancelPendingKeyboardSpeechInterrupt() {
    if (pendingKeyboardSpeechInterrupt == null) {
      return;
    }
    postDelayHandler.removeCallbacks(interruptPendingKeyboardSpeech);
    pendingKeyboardSpeechInterrupt = null;
  }

  private void finishPendingKeyboardSpeechInterrupt() {
    EventId eventId = pendingKeyboardSpeechInterrupt;
    cancelPendingKeyboardSpeechInterrupt();
    if (eventId != null && isSpeakingKeyboard()) {
      interruptSpeechAtTouchStart(eventId, TOUCH_START);
    }
  }

  private void interruptSpeechAtTouchStart(EventId eventId, Interpretation.Touch.Action action) {
    interpretationReceiver.input(
        eventId, /* event= */ null, Interpretation.Touch.create(action));
  }

  /** Resets the cached information of the current touch interaction. */
  private void reset() {
    if (typingMethod == SINGLE_TAP_TO_TYPE) {
      postDelayHandler.cancelEarlyTouchEnd();
      postDelayHandler.cancelLongPress();
      postDelayHandler.cancelRefocusTimeout();
      directTouchStart = -1;
      directImeWindowId = -1;
      directKeyboardTarget = false;
    }
    lastFocusableNodeBeingTouched = null;

    hasHoveredEnterNode = false;
    touchEndConsumed = false;

    // Everything is possible at the beginning.
    mayBeRefocusAction = true;
    mayBeSingleTap = true;
    mayBeLiftToType = true;
    isSplitTap = false;
  }

  /**
   * Handles hover enter events.
   *
   * @return {@code true} if successfully performs an accessibility action.
   */

  @Nullable
  private static AccessibilityNodeInfoCompat findFocusedAncestorOrSelf(
      @Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat cursor = node;
    while (cursor != null) {
      if (cursor.isAccessibilityFocused()) {
        return cursor;
      }
      cursor = cursor.getParent();
    }
    return null;
  }

  @Nullable
  private AccessibilityNodeInfoCompat findFocusedDescendant(
      @Nullable AccessibilityNodeInfoCompat root) {
    if (root == null) {
      return null;
    }
    AccessibilityNodeInfoCompat candidate =
        matchFocusedDescendant(lastFocusableNodeBeingTouched, root);
    if (candidate != null) {
      return candidate;
    }
    if (actorState != null && actorState.getFocusHistory() != null) {
      com.google.android.accessibility.talkback.focusmanagement.record.FocusActionRecord record =
          actorState.getFocusHistory().getLastFocusActionRecord();
      if (record != null) {
        return matchFocusedDescendant(record.getFocusedNode(), root);
      }
    }
    return null;
  }

  @Nullable
  private static AccessibilityNodeInfoCompat matchFocusedDescendant(
      @Nullable AccessibilityNodeInfoCompat candidate,
      AccessibilityNodeInfoCompat root) {
    if (candidate == null
        || candidate.equals(root)
        || candidate.getWindowId() != root.getWindowId()) {
      return null;
    }
    boolean focused = candidate.isAccessibilityFocused();
    if (!focused) {
      focused = candidate.refresh() && candidate.isAccessibilityFocused();
    }
    if (focused && AccessibilityNodeInfoUtils.hasAncestor(candidate, root)) {
      return candidate;
    }
    return null;
  }

  /** An aborted gesture or removed IME must not click a stale key on a later end. */
  public void cancelDirectKeyboardTouch(long eventTime, int removedWindowId) {
    if (Looper.myLooper() != postDelayHandler.getLooper()) {
      postDelayHandler.post(() -> cancelDirectKeyboardTouch(eventTime, removedWindowId));
      return;
    }
    if (typingMethod != SINGLE_TAP_TO_TYPE || directTouchStart < 0
        || (eventTime > 0 && eventTime < directTouchStart)
        || (removedWindowId >= 0 && removedWindowId != directImeWindowId)) {
      return;
    }
    directTouchStart = -1;
    if (directKeyboardTarget) {
      reset();
      mayBeSingleTap = false;
      mayBeLiftToType = false;
    }
  }

  /** Called after resolving the actual key. Do not inherit a gesture across an IME restart. */
  private boolean acceptDirectTarget(@Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityWindowInfoCompat window = AccessibilityNodeInfoUtils.getWindow(node);
    boolean ime = AccessibilityWindowInfoUtils.isImeWindow(window);
    // A text key may temporarily have no window. Do not guess a release in that case either.
    // Embedded keypads in an application window keep their existing activation behavior.
    boolean unknownKey =
        window == null
            && node != null
            && (node.isTextEntryKey()
                || (directImeWindowId >= 0 && node.getWindowId() == directImeWindowId));
    if ((ime || unknownKey) && directTouchStart < 0) {
      return false;
    }
    if (ime) {
      if (directImeWindowId >= 0 && directImeWindowId != window.getId()) {
        cancelDirectKeyboardTouch(0, -1);
        return false;
      }
      directImeWindowId = window.getId();
    }
    directKeyboardTarget = ime || unknownKey;
    return true;
  }

  private boolean handleHoverEnterNode(
      @Nullable AccessibilityNodeInfoCompat touchedFocusableNode, EventId eventId) {
    if (isRepeatedHover(touchedFocusableNode)) {
      return true;
    }
    finishPendingKeyboardSpeechInterrupt();
    if (isSingleTapEnabled
        && touchedFocusableNode != null
        && !touchedFocusableNode.isAccessibilityFocused()) {
      AccessibilityNodeInfoCompat focusedMatch = findFocusedAncestorOrSelf(touchedFocusableNode);
      if (focusedMatch == null) {
        focusedMatch = findFocusedDescendant(touchedFocusableNode);
      }
      if (focusedMatch != null) {
        touchedFocusableNode = focusedMatch;
      }
    }
    if (hasHoveredEnterNode
        && isSingleTapEnabled
        && mayBeSingleTap
        && touchedFocusableNode != null
        && touchedFocusableNode.equals(lastFocusableNodeBeingTouched)) {
      return false;
    }
    postDelayHandler.cancelLongPress();
    postDelayHandler.cancelRefocusTimeout();
    postDelayHandler.cancelEarlyTouchEnd();
    if (typingMethod == SINGLE_TAP_TO_TYPE && !acceptDirectTarget(touchedFocusableNode)) {
      return false;
    }
    if (touchedFocusableNode != null && !touchedFocusableNode.isAccessibilityFocused()) {
      // TalkBack do not enter the focused view with Split-typing & Lift-to-type the same time. When
      // focused moved into a new node, by default, TalkBack assumes the lift-to-type until a
      // split-typing gesture detected.
      isSplitTap = false;
      interpretationReceiver.input(
          eventId, /* event= */ null, Interpretation.Touch.create(TOUCH_ENTERED_UNFOCUSED_NODE));
    }
    boolean result;
    if (!hasHoveredEnterNode) {
      hasHoveredEnterNode = true;
      // Handle the first node being touched.
      result = onHoverEnterFirstNode(touchedFocusableNode, eventId);
    } else {
      result = onHoverEnterGeneralNode(touchedFocusableNode, eventId);
    }

    // Reset it when last touched node is changed.
    mayBeLiftToType = true;
    lastFocusableNodeBeingTouched = touchedFocusableNode;

    int scriptLongPressMs = Scripts.longPressAfterMs(touchedFocusableNode);
    if (scriptLongPressMs > 0 && AccessibilityNodeInfoUtils.isLongClickable(touchedFocusableNode)) {
      postDelayHandler.longPressAfterTimeout(scriptLongPressMs);
    }
    return result;
  }

  private boolean isRepeatedHover(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null
        && hasHoveredEnterNode
        && !node.isAccessibilityFocused()
        && node.equals(lastFocusableNodeBeingTouched)
        && node.refresh()
        && node.isAccessibilityFocused();
  }

  /**
   * Handles the first node being touched during touch exploration.
   *
   * @return {@code true} if successfully performs an accessibility action.
   */
  private boolean onHoverEnterFirstNode(
      @Nullable AccessibilityNodeInfoCompat touchedFocusableNode, EventId eventId) {
    if (touchedFocusableNode == null || !touchedFocusableNode.isAccessibilityFocused()) {
      return onHoverEnterGeneralNode(touchedFocusableNode, eventId);
    }

    if (isEnableLiftToType() && supportsLiftToType(touchedFocusableNode)) {
      if (touchedFocusableNode.isAccessibilityFocused()) {
        mayBeRefocusAction = false;
        if (AccessibilityNodeInfoUtils.isLongClickable(touchedFocusableNode)) {
          postDelayHandler.longPressAfterTimeout();
        }

        interpretationReceiver.input(
            EVENT_ID_UNTRACKED,
            /* event= */ null,
            new Interpretation.CompositorID(EVENT_INPUT_DESCRIBE_NODE),
            touchedFocusableNode);

      } else {
        mayBeRefocusAction = true;
        if (AccessibilityNodeInfoUtils.isLongClickable(touchedFocusableNode)) {
          postDelayHandler.longPressAfterTimeout();
        }
      }
      return false;
    }

    if (isSingleTapEnabled) {
      // Post delay to refocus on it.
      // If user hovers enter another node before timeout, cancel refocus action.
      // If user lifts finger before timeout, cancel refocus action and click(single-tap) on the
      // node.
      postDelayHandler.refocusAfterTimeout();
    } else {
      return touchFocusedNode(touchedFocusableNode, eventId);
    }
    return false;
  }

  /**
   * @return {@code true} if the user's lift-to-activate setting says that lifting the finger on
   *     {@code node} should activate it.
   */
  private boolean shouldLiftToActivate(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    if (Scripts.liftsToActivate(node)) {
      return true;
    }
    LiftToActivateMode mode =
        LiftToActivateMode.fromPrefValue(
            SharedPreferencesUtils.getSharedPreferences(context)
                .getString(context.getString(R.string.pref_lift_to_activate_key), null));
    return LiftToActivate.shouldActivate(
        mode,
        mode == LiftToActivateMode.NAVIGATION_BAR
            && LiftToActivate.isNavigationBarButton(
                node.getPackageName(), node.getViewIdResourceName()));
  }

  /**
   * Returns {@code true} when the user enabled T9 double-tap confirmation, which requires double
   * tap on embedded numeric/dialer keypads ({@code ROLE_TEXT_ENTRY_KEY} outside IME windows)
   * regardless of the global typing mode.
   */
  private boolean isT9DoubleTapEnabled() {
    return SharedPreferencesUtils.getSharedPreferences(context)
        .getBoolean(
            context.getString(R.string.pref_vietnamese_keyboard_t9_double_tap_key), false);
  }

  /** Returns whether the preference requires double-tap input for an embedded numeric key. */
  private boolean requiresDoubleTapForEmbeddedKey(
      AccessibilityNodeInfoCompat accessibilityNodeInfoCompat) {
    if (!isT9DoubleTapEnabled()
        || Role.getRole(accessibilityNodeInfoCompat) != Role.ROLE_TEXT_ENTRY_KEY) {
      return false;
    }
    AccessibilityWindowInfoCompat window =
        AccessibilityNodeInfoUtils.getWindow(accessibilityNodeInfoCompat);
    return AccessibilityWindowInfoUtils.getType(window) != TYPE_INPUT_METHOD;
  }

  /** @return {@code true} if the role of node support lift-to-type functionality. */
  private boolean supportsLiftToType(AccessibilityNodeInfoCompat accessibilityNodeInfoCompat) {
    if (typingMethod == LIFT_TO_TYPE_EXCEPT_ACTION_KEY
        && !liftsToType(typingMethod, accessibilityNodeInfoCompat)) {
      return false;
    }
    AccessibilityWindowInfoCompat window =
        AccessibilityNodeInfoUtils.getWindow(accessibilityNodeInfoCompat);
    boolean isImeWindow =
        AccessibilityWindowInfoUtils.getType(window) == TYPE_INPUT_METHOD;
    if (Role.getRole(accessibilityNodeInfoCompat) == Role.ROLE_TEXT_ENTRY_KEY) {
      if (!isImeWindow && isT9DoubleTapEnabled()) {
        return false;
      }
      return true;
    } else if (!liftsToTypeAnyKey(typingMethod)) {
      return false;
    }

    return isImeWindow;
  }

  /** @return {@code true} if successfully performs an accessibility action. */
  private boolean onHoverEnterGeneralNode(
      AccessibilityNodeInfoCompat touchedFocusableNode, EventId eventId) {
    // We'll try to focus on some node, it must not be a single tap action, nor a refocus action.
    mayBeSingleTap = false;
    mayBeRefocusAction = false;
    if (touchedFocusableNode == null) {
      interpretationReceiver.input(
          eventId, /* event= */ null, Interpretation.Touch.create(TOUCH_NOTHING));
      return false;
    } else {
      return touchNewNode(touchedFocusableNode, eventId);
    }
  }

  /**
   * Preserve early activation for non-IME targets only. A finger sliding across a keyboard
   * can leave a key indefinitely without lifting.
   */
  private boolean handleHoverExitNode(@Nullable AccessibilityNodeInfoCompat touchedFocusableNode) {
    if (typingMethod == SINGLE_TAP_TO_TYPE
        && touchedFocusableNode != null
        && touchedFocusableNode.equals(lastFocusableNodeBeingTouched)) {
      if (directKeyboardTarget) {
        postDelayHandler.cancelLongPress();
      } else if (!requiresDoubleTapForEmbeddedKey(touchedFocusableNode)) {
        postDelayHandler.earlyTouchEndAfterTimeout(SINGLE_TAP_EARLY_END_DELAY_MS);
      }
    }
    return false;
  }

  /**
   * Handles the end of an ongoing touch interaction event. Tries to perform click action in
   * single-tap mode or lift-to-type mode.
   *
   * @return {@code true} if successfully performs an accessibility action.
   */
  private boolean handleTouchInteractionEnd(EventId eventId) {
    if (directKeyboardTarget
        && (eventId == null || eventId.getEventType() != EVENT_TYPE_ACCESSIBILITY
            || eventId.getEventSubtype() != TYPE_TOUCH_INTERACTION_END
            || eventId.getEventTimeMs() < directTouchStart)) {
      return false;
    }
    // Touch interaction end, clear all the post-delayed actions.
    // TODO: Shall we also cancel empty touch feedback?
    postDelayHandler.cancelRefocusTimeout();
    postDelayHandler.cancelLongPress();
    postDelayHandler.cancelEarlyTouchEnd();

    if (touchEndConsumed) {
      // The interaction already ended early, from its hover exit.
      touchEndConsumed = false;
      reset();
      return false;
    }

    if (directKeyboardTarget && directImeWindowId >= 0) {
      AccessibilityWindowInfoCompat window =
          AccessibilityNodeInfoUtils.getWindow(lastFocusableNodeBeingTouched);
      if (!AccessibilityWindowInfoUtils.isImeWindow(window) || window.getId() != directImeWindowId) {
        cancelDirectKeyboardTouch(0, -1);
      }
    }
    long currentTime = SystemClock.uptimeMillis();

    boolean result = false;
    if (mayBeLiftToType
        && !isSplitTap
        && ((isEnableLiftToType() && supportsLiftToType(lastFocusableNodeBeingTouched))
            || shouldLiftToActivate(lastFocusableNodeBeingTouched))) {
      // Perform click action for lift-to-type mode.
      analytics.onGesture(GESTURE_LIFT_TO_TYPE);
      result =
          interpretationReceiver.input(
              eventId,
              /* event= */ null,
              Interpretation.Touch.create(LIFT, lastFocusableNodeBeingTouched));
    } else if (isSingleTapEnabled
        && (typingMethod != SINGLE_TAP_TO_TYPE || lastFocusableNodeBeingTouched != null)
        && mayBeSingleTap
        && (currentTime - touchInteractionStartTime < Math.max(TAP_TIMEOUT_MS, 1000L))) {
      // Perform click for single-tap mode.
      result =
          interpretationReceiver.input(
              eventId,
              /* event= */ null,
              Interpretation.Touch.create(TAP, lastFocusableNodeBeingTouched));
    }
    // Perform Custom Action menu switching in reading control
    interpretationReceiver.input(eventId, null, Interpretation.TouchInteraction.create(false));

    reset();
    return result;
  }

  /**
   * If the focused node exists, then 1. When splitTapEverywhere is configured and either it set
   * text entry key or the window type is IME, perform click action. 2. Otherwise, perform click
   * action for all clickable nodes.
   *
   * @return {@code true} if successfully performs click action.
   */
  public boolean performSplitTap(EventId eventId) {
    if (lastFocusableNodeBeingTouched != null) {
      if (splitTapEverywhere
          || (Role.getRole(lastFocusableNodeBeingTouched) == Role.ROLE_TEXT_ENTRY_KEY
              || AccessibilityWindowInfoUtils.getType(
                      AccessibilityNodeInfoUtils.getWindow(lastFocusableNodeBeingTouched))
                  == TYPE_INPUT_METHOD)) {
        // Perform click action for lift-to-type mode.
        interpretationReceiver.input(
            eventId,
            /* event= */ null,
            Interpretation.Touch.create(LIFT, lastFocusableNodeBeingTouched));
        isSplitTap = true;
        return true;
      }
    }
    return false;
  }

  private boolean touchFocusedNode(AccessibilityNodeInfoCompat node, @Nullable EventId eventId) {
    return mayBeRefocusAction
        && (node != null)
        && interpretationReceiver.input(
            eventId, /* event= */ null, Interpretation.Touch.create(TOUCH_FOCUSED_NODE, node));
  }

  private boolean touchNewNode(AccessibilityNodeInfoCompat node, EventId eventId) {

    boolean result =
        interpretationReceiver.input(
            eventId, /* event= */ null, Interpretation.Touch.create(TOUCH_UNFOCUSED_NODE, node));

    if (result
        && isEnableLiftToType()
        && supportsLiftToType(node)
        && AccessibilityNodeInfoUtils.isLongClickable(node)) {
      postDelayHandler.longPressAfterTimeout();
    }
    return result;
  }

  /** Delays for detecting long-presses and unique touches */
  private static class PostDelayHandler
      extends WeakReferenceHandler<FocusProcessorForTapAndTouchExploration> {
    private static final int MSG_REFOCUS = 1;
    private static final int MSG_LONG_CLICK_LAST_NODE = 2;
    private static final int MSG_EARLY_TOUCH_END = 3;

    private long longPressDelayMs;

    private PostDelayHandler(
        FocusProcessorForTapAndTouchExploration parent, long longPressDelayMs) {
      super(parent);
      this.longPressDelayMs = longPressDelayMs;
    }

    @Override
    protected void handleMessage(Message msg, FocusProcessorForTapAndTouchExploration parent) {
      if (parent == null) {
        return;
      }
      switch (msg.what) {
        case MSG_REFOCUS ->
            parent.touchFocusedNode(parent.lastFocusableNodeBeingTouched, /* eventId= */ null);
        case MSG_LONG_CLICK_LAST_NODE -> {
          if (parent.supportsLiftToType(parent.lastFocusableNodeBeingTouched)
              || Scripts.longPressAfterMs(parent.lastFocusableNodeBeingTouched) > 0) {
            parent.interpretationReceiver.input(
                /* eventId= */ null,
                /* event= */ null,
                Interpretation.Touch.create(LONG_PRESS, parent.lastFocusableNodeBeingTouched));
            parent.mayBeLiftToType = false;
          }
        }
        case MSG_EARLY_TOUCH_END -> {
          // This compatibility shortcut must never release a keyboard target.
          if (parent.typingMethod != SINGLE_TAP_TO_TYPE || parent.directKeyboardTarget
              || parent.lastFocusableNodeBeingTouched == null) {
            return;
          }
          // A previously missing window may have become an IME while the timer was pending.
          if (!parent.acceptDirectTarget(parent.lastFocusableNodeBeingTouched)
              || parent.directKeyboardTarget) {
            return;
          }
          parent.handleTouchInteractionEnd(/* eventId= */ null);
          parent.touchEndConsumed = true;
        }
        default -> {}
      }
    }

    private void longPressAfterTimeout() {
      longPressAfterTimeout(longPressDelayMs);
    }

    private void longPressAfterTimeout(long delayMs) {
      removeMessages(MSG_LONG_CLICK_LAST_NODE);
      sendEmptyMessageDelayed(MSG_LONG_CLICK_LAST_NODE, delayMs);
    }

    private void cancelLongPress() {
      removeMessages(MSG_LONG_CLICK_LAST_NODE);
    }

    private void refocusAfterTimeout() {
      removeMessages(MSG_REFOCUS);

      final Message msg = obtainMessage(MSG_REFOCUS);
      sendMessageDelayed(msg, Math.max(TAP_TIMEOUT_MS, 1000L));
    }

    private void cancelRefocusTimeout() {
      removeMessages(MSG_REFOCUS);
    }

    private void earlyTouchEndAfterTimeout(long delayMs) {
      removeMessages(MSG_EARLY_TOUCH_END);
      sendEmptyMessageDelayed(MSG_EARLY_TOUCH_END, delayMs);
    }

    private void cancelEarlyTouchEnd() {
      removeMessages(MSG_EARLY_TOUCH_END);
    }
  }

  public void setTypingMethod(@TypingMethod int type) {
    if (typingMethod == SINGLE_TAP_TO_TYPE && type == typingMethod) {
      return;
    }
    if (typingMethod != type) {
      cancelPendingKeyboardSpeechInterrupt();
      lastDirectKeyboardTouchDown = -1;
    }
    if (!splitTapEverywhere || typingMethod != type) {
      reset();
      typingMethod = type;
    }
  }

  @TypingMethod
  public int getTypingMethod() {
    return typingMethod;
  }

  public void setTypingLongPressDurationMs(int duration) {
    longPressDuration = (long) duration;
    if (postDelayHandler != null) {
      postDelayHandler.longPressDelayMs = longPressDuration;
    }
  }
}
