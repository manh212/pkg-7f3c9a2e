package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Generic host bridge for all Meridian `.mpk` plugins. Provides stable access to Meridian speech,
 * earcons, vibration, system volume, global actions, screen reader actions & gestures (including
 * swipe up/down reading controls), voice command processing, notification reading & host settings,
 * audio routing, screen curtain, Editor documents, FileProvider sharing, runtime permission
 * helpers, built-in AI/vision modules (Guided Photo, OCR, Object Finder, LLM, Dictation), and
 * proxy component launching so future plugins do not need host-side modifications.
 */
@Keep
public final class PluginHostBridge {
  private PluginHostBridge() {}

  @androidx.annotation.Keep
  public static boolean playSound(String event) {
    return FeatureSoundBridge.play(event);
  }

  public static int hostApiVersion() {
    return PluginManager.HOST_API_VERSION;
  }

  // --- Speech, Earcons, Vibration & Volume ---

  public static void speak(@Nullable String text, boolean interrupt) {
    RecorderHostBridge.speak(text, interrupt);
  }

  public static void stopSpeech() {
    TalkBackService service = TalkBackService.getInstance();
    if (service != null) {
      service.interruptAllFeedback(/* stopTtsSpeechCompletely= */ true);
    }
  }

  public static boolean isSpeechActive() {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.isSpeechActive();
  }

  public static boolean playEarcon(int soundResId) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.playEarcon(soundResId);
  }

  public static boolean vibratePattern(int vibrationResId) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.vibratePattern(vibrationResId);
  }

  public static void vibrateOneShot(@NonNull Context context, long durationMs, int amplitude) {
    Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    if (vibrator == null || !vibrator.hasVibrator()) {
      return;
    }
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        int amp = Math.max(1, Math.min(255, amplitude));
        vibrator.vibrate(VibrationEffect.createOneShot(Math.max(1L, durationMs), amp));
      } else {
        vibrator.vibrate(Math.max(1L, durationMs));
      }
    } catch (Throwable ignored) {
    }
  }

  public static int getStreamVolume(@NonNull Context context, int streamType) {
    AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    return am != null ? am.getStreamVolume(streamType) : -1;
  }

  public static void setStreamVolume(
      @NonNull Context context, int streamType, int index, int flags) {
    AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    if (am != null) {
      try {
        am.setStreamVolume(streamType, index, flags);
      } catch (Throwable ignored) {
      }
    }
  }

  public static void adjustStreamVolume(
      @NonNull Context context, int streamType, int direction) {
    AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    if (am != null) {
      try {
        am.adjustStreamVolume(streamType, direction, 0);
      } catch (Throwable ignored) {
      }
    }
  }

  // --- Screen Reader Actions, Gestures (Swipe Up/Down), Voice & Global System Actions ---

  /**
   * Executes any Meridian screen reader shortcut action by key (e.g., "READ_FROM_TOP",
   * "READ_FROM_NEXT_ITEM", "NEXT", "PREVIOUS", "CLICK", "LONG_CLICK", "SCROLL_FORWARD",
   * "SCROLL_BACKWARD", "READ_NOTIFICATIONS", "SELECTED_NEXT_SETTING", "SELECTED_PREVIOUS_SETTING",
   * "INCREMENT_READING_CONTROL", "DECREMENT_READING_CONTROL", "OPEN_TALKBACK_MENU",
   * "TOGGLE_VOICE_COMMANDS", "TOGGLE_SCREEN_CURTAIN").
   */
  public static boolean performScreenReaderAction(@Nullable String actionKey) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.performScreenReaderAction(actionKey);
  }

  /**
   * Dispatches a screen reader gesture ID (e.g., AccessibilityService.GESTURE_SWIPE_UP,
   * GESTURE_SWIPE_DOWN, GESTURE_SWIPE_LEFT, GESTURE_SWIPE_RIGHT, etc.).
   */
  public static boolean performScreenReaderGesture(int gestureId) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.performScreenReaderGesture(gestureId);
  }

  /**
   * Executes an Android global system action (e.g., AccessibilityService.GLOBAL_ACTION_BACK,
   * GLOBAL_ACTION_HOME, GLOBAL_ACTION_RECENTS, GLOBAL_ACTION_NOTIFICATIONS,
   * GLOBAL_ACTION_QUICK_SETTINGS, GLOBAL_ACTION_TAKE_SCREENSHOT, GLOBAL_ACTION_LOCK_SCREEN).
   */
  public static boolean performSystemAction(int globalActionId) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.performGlobalAction(globalActionId);
  }

  /** Processes any Meridian or plugin voice command text programmatically. */
  public static boolean processVoiceCommand(@Nullable String spokenText) {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && service.processVoiceCommand(spokenText);
  }

  // --- Meridian Settings & Notification Reading Control ---

  public static boolean getSpeakNotificationsEnabled(@NonNull Context context) {
    return SharedPreferencesUtils.getBooleanPref(
        SharedPreferencesUtils.getSharedPreferences(context),
        context.getResources(),
        R.string.pref_speak_notifications_key,
        R.bool.pref_speak_notifications_default);
  }

  public static void setSpeakNotificationsEnabled(@NonNull Context context, boolean enabled) {
    SharedPreferencesUtils.putBooleanPref(
        SharedPreferencesUtils.getSharedPreferences(context),
        context.getResources(),
        R.string.pref_speak_notifications_key,
        enabled);
  }

  public static boolean getBooleanSetting(
      @NonNull Context context, @NonNull String prefKey, boolean defaultValue) {
    return SharedPreferencesUtils.getSharedPreferences(context).getBoolean(prefKey, defaultValue);
  }

  public static void setBooleanSetting(
      @NonNull Context context, @NonNull String prefKey, boolean value) {
    SharedPreferencesUtils.getSharedPreferences(context).edit().putBoolean(prefKey, value).apply();
  }

  @Nullable
  public static String getStringSetting(
      @NonNull Context context, @NonNull String prefKey, @Nullable String defaultValue) {
    return SharedPreferencesUtils.getSharedPreferences(context).getString(prefKey, defaultValue);
  }

  public static void setStringSetting(
      @NonNull Context context, @NonNull String prefKey, @Nullable String value) {
    SharedPreferencesUtils.getSharedPreferences(context).edit().putString(prefKey, value).apply();
  }

  public static int getIntSetting(
      @NonNull Context context, @NonNull String prefKey, int defaultValue) {
    return SharedPreferencesUtils.getSharedPreferences(context).getInt(prefKey, defaultValue);
  }

  public static void setIntSetting(
      @NonNull Context context, @NonNull String prefKey, int value) {
    SharedPreferencesUtils.getSharedPreferences(context).edit().putInt(prefKey, value).apply();
  }

  // --- Screen Curtain, Audio Output & Editor ---

  public static boolean isScreenCurtainOn() {
    return RecorderHostBridge.isScreenCurtainOn();
  }

  public static boolean setScreenCurtain(boolean enabled) {
    return RecorderHostBridge.setScreenCurtain(enabled);
  }

  @NonNull
  public static String cycleAudioOutput(@NonNull Context context) {
    return RecorderHostBridge.cycleAudioOutput(context);
  }

  public static boolean saveToEditorDocument(
      @NonNull Context context, @NonNull String title, @NonNull String body) {
    return RecorderHostBridge.saveToEditorDocument(context, title, body);
  }

  // --- Plugin Discovery & Cross-Plugin Commands ---

  @NonNull
  public static List<String> getInstalledPluginIds(@NonNull Context context) {
    return PluginManager.installedPluginIds(context);
  }

  @NonNull
  public static List<String> getAllPluginCommands(@NonNull Context context) {
    List<String> out = new ArrayList<>();
    for (String pluginId : PluginManager.installedPluginIds(context)) {
      PluginManager.Manifest manifest = PluginManager.readManifest(context, pluginId);
      if (manifest == null) continue;
      for (PluginManager.CommandSpec cmd : manifest.getCommands()) {
        out.add(pluginId + ":" + cmd.getId() + "|" + cmd.getTitle());
      }
    }
    return out;
  }

  public static boolean executePluginCommand(
      @NonNull Context context, @NonNull String pluginId, @NonNull String commandId) {
    return PluginManager.executePluginCommand(context, pluginId, commandId);
  }

  // --- Built-in Vision / AI / Recognition Features ---

  public static boolean isFeatureInstalled(@NonNull Context context, @NonNull String featureId) {
    return FeaturePlugins.INSTANCE.isInstalled(context, featureId);
  }

  @Nullable
  public static <T> T loadFeatureEngine(
      @NonNull Context context,
      @NonNull String featureId,
      @NonNull String className,
      @NonNull Class<T> contract) {
    return FeaturePlugins.INSTANCE.newEngine(
        context, featureId, className, contract, new Class<?>[0]);
  }

  /**
   * Launches Meridian's built-in live recognition / guided photo screen (e.g. "GUIDED_PHOTO",
   * "OCR", "OBJECT_FINDER", "CURRENCY", "COLOR", "LIGHT", "QR_BARCODE", "PEOPLE", "DOORS").
   */
  public static boolean launchLiveRecognition(
      @NonNull Context context, @Nullable String modeName) {
    Intent intent = new Intent(context, LiveRecognitionActivity.class);
    if (modeName != null && !modeName.isEmpty()) {
      intent.putExtra(LiveRecognitionActivity.EXTRA_MODE, modeName);
    }
    RecorderHostBridge.launchPluginActivity(context, intent);
    return true;
  }

  // --- FileProvider & Runtime Permission Helpers ---

  @Nullable
  public static Uri getUriForFile(@NonNull Context context, @NonNull File file) {
    try {
      return FileProvider.getUriForFile(
          context, context.getPackageName() + ".providers.FileProvider", file);
    } catch (Throwable ignored) {
      return null;
    }
  }

  public static boolean hasPermission(@NonNull Context context, @NonNull String permission) {
    return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
  }

  public static boolean hasAllFilesAccess() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      return Environment.isExternalStorageManager();
    }
    return true;
  }

  public static boolean requestAllFilesAccess(@NonNull Activity activity, int requestCode) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
      return false;
    }
    try {
      Intent intent =
          new Intent(
              Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
              Uri.parse("package:" + activity.getPackageName()));
      activity.startActivityForResult(intent, requestCode);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  public static boolean requestOverlayPermission(@NonNull Activity activity, int requestCode) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(activity)) {
      return false;
    }
    try {
      activity.startActivityForResult(
          new Intent(
              Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
              Uri.parse("package:" + activity.getPackageName())),
          requestCode);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  public static boolean requestWriteSettingsPermission(@NonNull Activity activity, int requestCode) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(activity)) {
      return false;
    }
    try {
      activity.startActivityForResult(
          new Intent(
              Settings.ACTION_MANAGE_WRITE_SETTINGS,
              Uri.parse("package:" + activity.getPackageName())),
          requestCode);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  // --- Generic Proxy Component Launchers ---

  public static boolean launchProxyActivity(
      @NonNull Context context,
      @NonNull String pluginId,
      @NonNull String targetClass,
      @Nullable Bundle extras,
      boolean translucent) {
    Intent intent =
        new Intent(
                context,
                translucent ? PluginProxyTranslucentActivity.class : PluginProxyActivity.class)
            .putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, pluginId)
            .putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, targetClass);
    if (extras != null) {
      intent.putExtras(extras);
    }
    RecorderHostBridge.launchPluginActivity(context, intent);
    return true;
  }

  public static boolean startProxyService(
      @NonNull Context context,
      @NonNull String pluginId,
      @NonNull String targetClass,
      @Nullable Bundle extras,
      boolean foreground) {
    try {
      Intent intent =
          new Intent(context, PluginProxyService.class)
              .putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, pluginId)
              .putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, targetClass);
      if (extras != null) {
        intent.putExtras(extras);
      }
      if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent);
      } else {
        context.startService(intent);
      }
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  // --- Accessibility Tree, Screen Interaction & Context ---

  @Nullable
  public static AccessibilityNodeInfo getRootInActiveWindow() {
    return AssistantPluginCapabilities.getRootInActiveWindow();
  }

  @NonNull
  public static List<AccessibilityWindowInfo> getAccessibilityWindows() {
    return AssistantPluginCapabilities.getAccessibilityWindows();
  }

  @Nullable
  public static String getActivePackageName() {
    return AssistantPluginCapabilities.getActivePackageName();
  }

  @NonNull
  public static String getFocusedNodeText() {
    return AssistantPluginCapabilities.getFocusedNodeText();
  }

  @NonNull
  public static String captureScreenText() {
    return AssistantPluginCapabilities.captureScreenText();
  }

  public static boolean clickNodeByLabel(@NonNull String label, boolean longClick) {
    return AssistantPluginCapabilities.clickNodeByLabel(label, longClick);
  }

  // --- Device Controls (QuickControls: Flashlight, Wi-Fi, Bluetooth, Brightness, etc.) ---

  @Nullable
  public static Boolean getDeviceSwitchState(
      @NonNull Context context, @NonNull String controlName) {
    return AssistantPluginCapabilities.getDeviceSwitchState(context, controlName);
  }

  @NonNull
  public static String setDeviceSwitch(
      @NonNull Context context, @NonNull String controlName, boolean on) {
    return AssistantPluginCapabilities.setDeviceSwitch(context, controlName, on);
  }

  public static int getDeviceSliderValue(
      @NonNull Context context, @NonNull String controlName) {
    return AssistantPluginCapabilities.getDeviceSliderValue(context, controlName);
  }

  @NonNull
  public static String setDeviceSliderValue(
      @NonNull Context context, @NonNull String controlName, int value) {
    return AssistantPluginCapabilities.setDeviceSliderValue(context, controlName, value);
  }

  public static boolean openDeviceControlSettings(
      @NonNull Context context, @NonNull String controlName) {
    return AssistantPluginCapabilities.openDeviceControlSettings(context, controlName);
  }

  // --- Multi-turn Voice Listening, AI & Offline Screen Engine ---

  public static boolean listenForSpeech(@NonNull Consumer<String> onResult) {
    return AssistantPluginCapabilities.listenForSpeech(onResult);
  }

  public static void cancelSpeechListening() {
    AssistantPluginCapabilities.cancelSpeechListening();
  }

  public static boolean runOfflineTask(@NonNull String goal) {
    return AssistantPluginCapabilities.runOfflineTask(goal);
  }

  public static boolean runAiTask(@NonNull String goal) {
    return AssistantPluginCapabilities.runAiTask(goal);
  }

  public static void askAiText(
      @NonNull Context context,
      @NonNull String prompt,
      @NonNull BiConsumer<String, String> onResult) {
    AssistantPluginCapabilities.askAiText(context, prompt, onResult);
  }

  // --- Clipboard, Apps, Contacts, Calls & Accessible Overlay Dialogs ---

  @NonNull
  public static String getClipboardText(@NonNull Context context) {
    return AssistantPluginCapabilities.getClipboardText(context);
  }

  public static boolean setClipboardText(@NonNull Context context, @NonNull String text) {
    return AssistantPluginCapabilities.setClipboardText(context, text);
  }

  @NonNull
  public static List<String> getInstalledApps(@NonNull Context context) {
    return AssistantPluginCapabilities.getInstalledApps(context);
  }

  public static boolean launchApp(@NonNull Context context, @NonNull String packageName) {
    return AssistantPluginCapabilities.launchApp(context, packageName);
  }

  @NonNull
  public static List<String> searchContacts(
      @NonNull Context context, @NonNull String query) {
    return AssistantPluginCapabilities.searchContacts(context, query);
  }

  public static boolean placeCall(@NonNull Context context, @NonNull String number) {
    return AssistantPluginCapabilities.placeCall(context, number);
  }

  public static void showOverlayChooser(
      @NonNull Context context,
      @NonNull String title,
      @NonNull List<String> items,
      @NonNull Consumer<Integer> onSelected) {
    AssistantPluginCapabilities.showOverlayChooser(context, title, items, onSelected);
  }
}
