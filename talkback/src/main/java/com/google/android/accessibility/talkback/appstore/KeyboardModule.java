package com.google.android.accessibility.talkback.appstore;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.InputMethodManager;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.menurules.NodeMenu;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public enum KeyboardModule {
  BRAILLE("braille_keyboard", "com.Braille.BrailleKeyboardService",
      "com.Braille.BrailleModuleActions", R.string.meridian_braille_keyboard_ime,
      "com.Braille.MainActivity"),
  VIETNAMESE("vietnamese_keyboard",
      "com.google.android.accessibility.talkback.vietnameseime.VietnameseKeyboardService",
      "com.google.android.accessibility.talkback.vietnameseime.VietnameseModuleActions",
      R.string.vietnamese_ime_name, null);
  public final String splitName;
  public final String serviceClass;
  public final int titleRes;
  private final String actionsClass;
  @Nullable private final String settingsClass;
  private volatile boolean actionsResolved;
  private Actions actions;

  KeyboardModule(String splitName, String serviceClass, String actionsClass, int titleRes,
      @Nullable String settingsClass) {
    this.splitName = splitName;
    this.serviceClass = serviceClass;
    this.actionsClass = actionsClass;
    this.titleRes = titleRes;
    this.settingsClass = settingsClass;
  }

  public boolean isSupported() {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
  }

  public boolean isInstalled(Context context) {
    try {
      PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      return info.splitNames != null && Arrays.asList(info.splitNames).contains(splitName);
    } catch (PackageManager.NameNotFoundException e) {
      return false;
    }
  }

  public ComponentName component(Context context) {
    return new ComponentName(context.getPackageName(), serviceClass);
  }

  public boolean isSelected(Context context) {
    String selected = Settings.Secure.getString(context.getContentResolver(),
        Settings.Secure.DEFAULT_INPUT_METHOD);
    return selected != null && component(context).equals(ComponentName.unflattenFromString(selected));
  }

  public boolean isEnabled(Context context) {
    InputMethodManager manager = context.getSystemService(InputMethodManager.class);
    return manager != null && manager.getEnabledInputMethodList().stream()
        .anyMatch(ime -> component(context).equals(ComponentName.unflattenFromString(ime.getId())));
  }

  public int revision(Context context) {
    String name = "meridian_keyboard_revision_" + splitName + ".txt";
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
        context.getAssets().open(name), StandardCharsets.UTF_8))) {
      return Integer.parseInt(reader.readLine());
    } catch (IOException | NumberFormatException e) {
      return 0;
    }
  }

  public static void syncComponents(Context context) {
    for (KeyboardModule module : values()) {
      module.setComponentsAvailable(context, module.isSupported() && module.isInstalled(context));
    }
  }

  public void setComponentsAvailable(Context context, boolean available) {
    PackageManager manager = context.getPackageManager();
    int state = available ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
    setComponentState(manager, component(context), state);
    if (settingsClass != null) {
      setComponentState(manager, new ComponentName(context.getPackageName(), settingsClass), state);
    }
  }

  private static void setComponentState(PackageManager manager, ComponentName component, int state) {
    try {
      if (manager.getComponentEnabledSetting(component) != state) {
        manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP);
      }
    } catch (IllegalArgumentException e) {
      return;
    }
  }

  @Nullable
  public Actions actions(Context context) {
    if (actionsResolved) {
      return actions;
    }
    synchronized (this) {
      if (!actionsResolved && isSupported() && isInstalled(context)) {
        try {
          actions = Class.forName(actionsClass, true, context.getClassLoader())
              .asSubclass(Actions.class).getConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError e) {
          actions = null;
        }
      }
      actionsResolved = true;
      return actions;
    }
  }

  public interface Actions {
    default void allowUserReopen(Context context, AccessibilityNodeInfoCompat node) {}
    default void onKeyboardPickerClick(Context context, AccessibilityEvent event) {}
    default void showFromUserActivation(Context context) {}
    default String diagnosticStatus(Context context) { return ""; }
    default boolean takesTwoFingerGestures() { return false; }
    default boolean handleTwoFingerGesture(int gestureId) { return false; }
    default boolean isSpellCheckEnabled(Context context) { return false; }
    default boolean navigateToSpellingError(Context context, AccessibilityNodeInfoCompat node,
        Pipeline.FeedbackReturner pipeline, boolean next) { return false; }
    default boolean checkSpellingFullField(Context context, @Nullable AccessibilityNodeInfoCompat node,
        Pipeline.FeedbackReturner pipeline) { return false; }
    @Nullable
    default NodeMenu createTextActions(Pipeline.FeedbackReturner pipeline, ActorState actorState,
        AccessibilityFocusMonitor focusMonitor) { return null; }
  }
}
