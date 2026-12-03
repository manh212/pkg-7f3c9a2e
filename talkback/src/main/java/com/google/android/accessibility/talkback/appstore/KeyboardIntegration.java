package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.menurules.NodeMenu;

public final class KeyboardIntegration {
  private KeyboardIntegration() {}

  public static void allowBrailleReopen(Context context, AccessibilityNodeInfoCompat node) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.BRAILLE.actions(context);
    if (actions != null) {
      actions.allowUserReopen(context, node);
    }
  }

  public static void onBrailleKeyboardPickerClick(Context context, AccessibilityEvent event) {
    KeyboardModule.Actions actions = KeyboardModule.BRAILLE.actions(context);
    if (actions != null) {
      actions.onKeyboardPickerClick(context, event);
    }
  }

  public static void showBrailleFromUserActivation(Context context) {
    if (!KeyboardModule.BRAILLE.isSelected(context)) {
      return;
    }
    KeyboardModule.Actions actions = KeyboardModule.BRAILLE.actions(context);
    if (actions != null) {
      actions.showFromUserActivation(context);
    }
  }

  public static String brailleDiagnosticStatus(Context context) {
    KeyboardModule.Actions actions = KeyboardModule.BRAILLE.actions(context);
    if (actions != null) {
      return actions.diagnosticStatus(context);
    }
    return "Keyboard module installed: " + KeyboardModule.BRAILLE.isInstalled(context) + "\n"
        + "Selected as Android keyboard: " + KeyboardModule.BRAILLE.isSelected(context) + "\n"
        + "Keyboard service running: false\n"
        + "Manually dismissed: unavailable\n"
        + "Keyboard view visible: false\n"
        + "Input connection available: false\n"
        + "Manual show pending: false\n"
        + "Last user show: module unavailable\n";
  }

  public static boolean cycleBrailleTable(Context context) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.BRAILLE.actions(context);
    return actions != null && actions.cycleBrailleTable(context);
  }

  public static boolean toggleBrailleEightDot(Context context) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.BRAILLE.actions(context);
    return actions != null && actions.toggleBrailleEightDot(context);
  }

  public static boolean toggleBrailleContractions(Context context) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.BRAILLE.actions(context);
    return actions != null && actions.toggleBrailleContractions(context);
  }

  public static boolean startBrailleOrderedCalibration(Context context) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.BRAILLE.actions(context);
    return actions != null && actions.startBrailleOrderedCalibration(context);
  }

  public static boolean takesVietnameseTwoFingerGestures() {
    TalkBackService service = TalkBackService.getInstance();
    KeyboardModule.Actions actions =
        service == null ? null : KeyboardModule.VIETNAMESE.actions(service);
    return actions != null && actions.takesTwoFingerGestures();
  }

  public static boolean handleVietnameseTwoFingerGesture(int gestureId) {
    TalkBackService service = TalkBackService.getInstance();
    KeyboardModule.Actions actions =
        service == null ? null : KeyboardModule.VIETNAMESE.actions(service);
    return actions != null && actions.handleTwoFingerGesture(gestureId);
  }

  public static boolean isSpellCheckEnabled(Context context) {
    KeyboardModule.Actions actions = KeyboardModule.VIETNAMESE.actions(context);
    return actions != null && actions.isSpellCheckEnabled(context);
  }

  public static boolean navigateToSpellingError(Context context, AccessibilityNodeInfoCompat node,
      Pipeline.FeedbackReturner pipeline, boolean next) {
    KeyboardModule.Actions actions = KeyboardModule.VIETNAMESE.actions(context);
    return actions != null && actions.navigateToSpellingError(context, node, pipeline, next);
  }

  public static boolean checkSpellingFullField(Context context, @Nullable AccessibilityNodeInfoCompat node,
      Pipeline.FeedbackReturner pipeline) {
    KeyboardModule.Actions actions = KeyboardModule.VIETNAMESE.actions(context);
    return actions != null && actions.checkSpellingFullField(context, node, pipeline);
  }

  @Nullable
  public static NodeMenu vietnameseTextActions(Context context, Pipeline.FeedbackReturner pipeline,
      ActorState actorState, AccessibilityFocusMonitor focusMonitor) {
    KeyboardModule.Actions actions = context == null ? null : KeyboardModule.VIETNAMESE.actions(context);
    return actions == null ? null : actions.createTextActions(pipeline, actorState, focusMonitor);
  }
}
