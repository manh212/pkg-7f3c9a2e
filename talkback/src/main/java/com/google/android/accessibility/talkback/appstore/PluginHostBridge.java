package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.google.android.accessibility.talkback.imagecaption.TesseractOcr;
import com.google.android.accessibility.talkback.texteditor.TextFileOpenActivity;
import android.speech.RecognizerIntent;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory;
import com.google.android.accessibility.talkback.translation.OfflineTranslator;
import com.google.android.accessibility.talkback.translation.Translator;
import java.util.Collections;
import java.util.Locale;
import java.util.function.Consumer;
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
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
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

  private static final String LYRICS = "meridian_lyrics";
  @Nullable private static java.lang.ref.WeakReference<android.app.Dialog> lyricsPanel;

  private static boolean isLyricsClient(@NonNull Object client, @NonNull TalkBackService service) {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        || !RecorderHostBridge.isScreenReaderActive()) return false;
    ClassLoader loader = PluginManager.classLoaderFor(service, LYRICS);
    return loader != null && client.getClass().getClassLoader() == loader;
  }

  @Nullable
  public static Runnable bindLyricsSession(
      @NonNull Object owner, @NonNull BooleanSupplier volumeEnabled, @NonNull IntConsumer step,
      @NonNull Consumer<Intent> event, @NonNull Runnable stopped) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null || !isLyricsClient(owner, service)) return null;
    return LyricsSessionHost.bind(service, owner, volumeEnabled, step, event, stopped);
  }

  public static boolean canSpeakLyrics(@NonNull Object owner) {
    return LyricsSessionHost.canSpeak(owner);
  }

  @Nullable
  public static android.app.Dialog createLyricsPanel(@NonNull PluginCommandHost command) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null || !isLyricsClient(command, service)) return null;
    closeLyricsPanel();
    android.app.Dialog panel =
        new android.app.Dialog(service, android.R.style.Theme_DeviceDefault_NoActionBar) {
          private final androidx.lifecycle.LifecycleEventObserver observer =
              (owner, event) -> {
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP
                    || event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) dismiss();
              };

          @Override
          protected void onStart() {
            super.onStart();
            service.getLifecycle().addObserver(observer);
            service.registerDialog(this, true);
          }

          @Override
          protected void onStop() {
            service.getLifecycle().removeObserver(observer);
            service.unregisterDialog(this);
            super.onStop();
          }
        };
    android.view.Window window = panel.getWindow();
    if (window == null) return null;
    window.setType(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
    lyricsPanel = new java.lang.ref.WeakReference<>(panel);
    return panel;
  }

  static void closeLyricsPanel() {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
      new android.os.Handler(android.os.Looper.getMainLooper())
          .post(PluginHostBridge::closeLyricsPanel);
      return;
    }
    LyricsSessionHost.clear();
    android.app.Dialog panel = lyricsPanel == null ? null : lyricsPanel.get();
    lyricsPanel = null;
    if (panel != null && panel.isShowing()) {
      try {
        panel.dismiss();
      } catch (IllegalArgumentException detached) {
        return;
      }
    }
  }

  @Nullable
  public static Runnable listenForLyricsQuery(@NonNull Object client, @NonNull Consumer<String> result) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null || !isLyricsClient(client, service)
        || RecorderHostBridge.isRecordingOrStarting()) return null;
    return AssistantPluginCapabilities.listenIfReady(result);
  }

  @androidx.annotation.Keep
  public static boolean playSound(String event) {
    return FeatureSoundBridge.play(event);
  }

  /** Cross-process safe sound feedback obeying Meridian's sound theme and master switch. */
  public static boolean playSound(@NonNull Context context, @Nullable String event) {
    if (event == null || event.isEmpty()) return false;
    if (FeatureSoundBridge.play(event)) return true;
    try {
      Intent i = new Intent(context, PluginProxyReceiver.class);
      i.setAction(PluginProxyReceiver.ACTION_BRIDGE_SOUND);
      i.putExtra(PluginProxyReceiver.EXTRA_SOUND_KEY, event);
      context.sendBroadcast(i);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Cross-process safe Meridian screen reader speech. */
  public static boolean speak(@NonNull Context context, @Nullable String text, boolean interrupt) {
    if (text == null || text.isEmpty()) return false;
    if (RecorderHostBridge.speak(text, interrupt)) return true;
    try {
      Intent i = new Intent(context, PluginProxyReceiver.class);
      i.setAction(PluginProxyReceiver.ACTION_BRIDGE_SPEAK);
      i.putExtra(PluginProxyReceiver.EXTRA_TEXT, text);
      i.putExtra(PluginProxyReceiver.EXTRA_INTERRUPT, interrupt);
      context.sendBroadcast(i);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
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
    return service != null && MeridianReaderGate.isEnabled(service) && service.processVoiceCommand(spokenText);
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

  /** Opens a local text/code/DOCX file directly inside Meridian's built-in Text Editor. */
  public static boolean openFileInEditor(@NonNull Context context, @NonNull File file) {
    Uri uri = getUriForFile(context, file);
    if (uri == null) return false;
    try {
      Intent intent = new Intent(Intent.ACTION_VIEW, uri, context, TextFileOpenActivity.class);
      intent.putExtra(TextFileOpenActivity.EXTRA_SOURCE_PATH, file.getAbsolutePath());
      intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      if (!(context instanceof Activity)) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      }
      context.startActivity(intent);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Opens arbitrary text (e.g. OCR or translation output) directly in Meridian's Text Editor. */
  public static boolean openTextInEditor(
      @NonNull Context context, @Nullable String title, @NonNull String content) {
    try {
      Intent intent = new Intent(context, TextFileOpenActivity.class);
      intent.putExtra(TextFileOpenActivity.EXTRA_TITLE, title == null ? "" : title);
      if (content.length() > 200_000) {
        File temp = File.createTempFile("meridian_editor_", ".txt", context.getCacheDir());
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(temp)) {
          fos.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        intent.putExtra(TextFileOpenActivity.EXTRA_TEXT_FILE, temp.getAbsolutePath());
      } else {
        intent.putExtra(TextFileOpenActivity.EXTRA_TEXT, content);
      }
      if (!(context instanceof Activity)) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      }
      context.startActivity(intent);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Runs Meridian's offline OCR on a local image file (call from a background thread). */
  @Nullable
  public static String recognizeImageText(@NonNull Context context, @NonNull File imageFile) {
    if (!MeridianReaderGate.isEnabled(context)) return null;
    if (!imageFile.isFile()) return null;
    if (!FeaturePlugins.INSTANCE.isOfflineOcrInstalled(context)
        && !TesseractOcr.isDataDownloaded(context)) {
      return null;
    }
    Bitmap bitmap = null;
    try {
      int sample = 1;
      for (int attempt = 0; attempt < 5 && bitmap == null; attempt++) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try {
          bitmap = BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
          if (bitmap == null) break;
        } catch (OutOfMemoryError oom) {
          sample *= 2;
        }
      }
      if (bitmap == null) return null;
      return TesseractOcr.recognizeText(context, bitmap);
    } catch (Throwable ignored) {
      return null;
    } finally {
      if (bitmap != null) bitmap.recycle();
    }
  }

  /** Reads Meridian's ClipboardHistory entries (most recent first). */
  @NonNull
  public static List<String> getClipboardHistory(@NonNull Context context) {
    try {
      ClipboardHistory.init(context.getApplicationContext().getFilesDir());
      List<String> entries = ClipboardHistory.getEntries();
      return entries == null ? Collections.emptyList() : new ArrayList<>(entries);
    } catch (Throwable ignored) {
      return Collections.emptyList();
    }
  }

  /**
   * Cross-process safe trigger for Meridian screen reader's built-in voice dictation on the
   * currently focused EditText inside a plugin Activity.
   */
  public static boolean startDictation(@NonNull Context context) {
    if (!MeridianReaderGate.isEnabled(context)) return false;
    if (com.google.android.accessibility.talkback.dictation.SandflyDictation.startOnFocusedEditor()) {
      return true;
    }
    try {
      Intent i = new Intent(context, PluginProxyReceiver.class);
      i.setAction(PluginProxyReceiver.ACTION_BRIDGE_DICTATE);
      context.sendBroadcast(i);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Launches voice dictation / speech recognition for an input field inside a plugin Activity. */
  public static boolean startVoiceInput(
      @NonNull Activity activity, int requestCode, @Nullable String prompt) {
    if (!MeridianReaderGate.check(activity)) return false;
    try {
      Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
      intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
      intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
      intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
      if (prompt != null && !prompt.isEmpty()) {
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, prompt);
      }
      activity.startActivityForResult(intent, requestCode);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /**
   * Queries Meridian's on-device LLM (if installed) or returns empty string so the plugin
   * can fall back cleanly to local extractive summary/search.
   */
  public static void askLocalLlm(
      @NonNull Context context, @NonNull String prompt, @NonNull Consumer<String> callback) {
    if (!MeridianReaderGate.isEnabled(context) || !isFeatureInstalled(context, FeaturePlugins.LOCAL_LLM)) {
      callback.accept("");
      return;
    }
    new Thread(
            () -> {
              try {
                if (!MeridianReaderGate.isEnabled(context)) {
                  callback.accept("");
                  return;
                }
                Context appCtx = context.getApplicationContext();
                com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager mgr =
                    com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
                        .Companion.get(appCtx);
                com.google.android.accessibility.talkback.actor.gemini.local.LocalModel selected =
                    mgr.activeModel();
                if (selected == null) {
                  callback.accept("");
                  return;
                }
                File modelFile = mgr.getStore().file(selected);
                if (modelFile == null || !modelFile.isFile()) {
                  callback.accept("");
                  return;
                }
                com.google.android.accessibility.talkback.actor.gemini.local.RemoteLocalLlm llm =
                    new com.google.android.accessibility.talkback.actor.gemini.local.RemoteLocalLlm(
                        appCtx, selected, modelFile, false);
                String answer;
                try {
                  answer = llm.generate(prompt, null);
                } finally {
                  try {
                    llm.close();
                  } catch (Throwable ignored) {
                  }
                }
                callback.accept(answer == null || !MeridianReaderGate.isEnabled(context) ? "" : answer.trim());
              } catch (Throwable ignored) {
                callback.accept("");
              }
            },
            "PluginLocalLlm")
        .start();
  }

  /** Translates text using Meridian's configured translation service. */
  public static void translateText(
      @NonNull Context context, @NonNull String text, @NonNull Consumer<String> callback) {
    translateText(context, text, null, null, callback);
  }

  /**
   * Translates text between optional source/target language codes using Meridian's configured
   * translation service (Google Translate, On-Device, AI, Google Cloud, DeepL, Microsoft, LibreTranslate).
   */
  public static void translateText(
      @NonNull Context context,
      @NonNull String text,
      @Nullable String fromLang,
      @Nullable String toLang,
      @NonNull Consumer<String> callback) {
    if (!MeridianReaderGate.isEnabled(context)) {
      callback.accept("");
      return;
    }
    final Translator translator;
    try {
      translator = new Translator(context.getApplicationContext());
    } catch (RuntimeException unavailable) {
      callback.accept("");
      return;
    }
    java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
    Runnable release = MeridianReaderGate.watch(context, () -> {
      if (finished.compareAndSet(false, true)) {
        translator.shutdown();
        callback.accept("");
      }
    });
    try {
      translator.translateUnlimitedCancellable(
          text,
          fromLang,
          toLang,
          result -> {
            if (result instanceof Translator.Result.Downloading) {
              return kotlin.Unit.INSTANCE;
            }
            if (!finished.compareAndSet(false, true)) return kotlin.Unit.INSTANCE;
            release.run();
            String out = "";
            if (result instanceof Translator.Result.Done) {
              out = ((Translator.Result.Done) result).getTranslation().getText();
            }
            try {
              translator.shutdown();
            } catch (Throwable ignored) {
            }
            callback.accept(out == null || !MeridianReaderGate.isEnabled(context) ? "" : out);
            return kotlin.Unit.INSTANCE;
          });
    } catch (Throwable ignored) {
      release.run();
      if (finished.compareAndSet(false, true)) {
        translator.shutdown();
        callback.accept("");
      }
    }
  }

  // --- Plugin Discovery & Cross-Plugin Commands ---

  @Nullable
  public static File getPluginAssetFile(
      @NonNull Context context, @NonNull String pluginId, @NonNull String relativePath) {
    if (pluginId == null || pluginId.isEmpty() || relativePath == null || relativePath.isEmpty()) {
      return null;
    }
    try {
      return PluginManager.resolveAssetFile(context, pluginId, relativePath);
    } catch (Throwable ignored) {
      return null;
    }
  }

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
    if (!MeridianReaderGate.check(context)) return false;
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
    if (!MeridianReaderGate.checkStart(context, pluginId)) return false;
    Intent intent =
        new Intent(
                context,
                translucent ? PluginProxyTranslucentActivity.class : PluginProxyActivity.class)
            .putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, pluginId)
            .putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, targetClass);
    if (extras != null) {
      intent.putExtras(extras);
    }
    Intent routed = PluginTaskRouter.routeProxy(context, intent);
    RecorderHostBridge.launchPluginActivity(context, routed != null ? routed : intent);
    return true;
  }

  public static boolean startProxyService(
      @NonNull Context context,
      @NonNull String pluginId,
      @NonNull String targetClass,
      @Nullable Bundle extras,
      boolean foreground) {
    if (!MeridianReaderGate.canStart(context, pluginId)) return false;
    if (MusicServiceRoute.PLUGIN_ID.equals(pluginId) || MusicServiceRoute.TARGET_CLASS.equals(targetClass)) {
      if (!MusicServiceRoute.exact(pluginId, targetClass)) return false;
      try {
        MusicServiceRoute.start(context, MusicServiceRoute.serviceIntent(context, null), foreground);
        return true;
      } catch (RuntimeException denied) {
        return false;
      }
    }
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

  @androidx.annotation.Keep
  public static boolean registerBootReceiver(
      @NonNull Context context, @NonNull String pluginId, @NonNull String targetClass) {
    return PluginBootReceiver.register(context, pluginId, targetClass);
  }

  @androidx.annotation.Keep
  public static void unregisterBootReceiver(@NonNull Context context, @NonNull String pluginId) {
    PluginBootReceiver.unregister(context, pluginId);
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

  public static boolean isAssistantVoiceAvailable(@NonNull Context context) {
    try {
      if (!MeridianReaderGate.isEnabled(context)) return false;
      return com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker.get(context)
          .isModelInstalled();
    } catch (Throwable ignored) {
      return false;
    }
  }

  // --- Built-in AI Voice Ecosystem Bridge (for News Reader & all ecosystem plugins) ---

  @NonNull
  public static List<String> getInstalledTtsEngines(@NonNull Context context) {
    return com.google.android.accessibility.utils.output.FailoverTextToSpeech
        .getInstalledTtsEngines(context.getPackageManager());
  }

  @NonNull
  public static String getTtsEngineDisplayName(
      @NonNull Context context, @NonNull String engineId) {
    return com.google.android.accessibility.utils.output.FailoverTextToSpeech
        .getEngineDisplayName(context, engineId);
  }

  @NonNull
  public static String getAiVoiceEngineId() {
    return com.google.android.accessibility.utils.output.InternalAiTts.ENGINE_ID;
  }

  public static boolean isAiVoiceEngine(@Nullable String engineId) {
    return com.google.android.accessibility.utils.output.InternalAiTts.isAiEngine(engineId);
  }

  public static boolean isAiVoiceReady(@NonNull Context context) {
    return com.google.android.accessibility.utils.output.InternalAiTts.isTtsModelReady(context);
  }

  public static void ensureAiVoiceDownloading(@NonNull Context context) {
    com.google.android.accessibility.utils.output.InternalAiTts.ensureTtsModelDownloading(context);
  }

  @Nullable
  public static String getAiVoiceDownloadStatus(@NonNull Context context) {
    return com.google.android.accessibility.utils.output.InternalAiTts.getDownloadStatusText(context);
  }

  @NonNull
  public static List<String> getAiVoiceIds(@NonNull Context context) {
    List<android.speech.tts.Voice> voices =
        com.google.android.accessibility.utils.output.InternalAiTts.getVoices(context);
    List<String> ids = new java.util.ArrayList<>(voices.size());
    for (android.speech.tts.Voice v : voices) {
      ids.add(v.getName());
    }
    return ids;
  }

  @NonNull
  public static String getAiVoiceLabel(@NonNull Context context, @NonNull String voiceId) {
    return com.google.android.accessibility.utils.output.InternalAiTts
        .getVoiceDisplayLabel(context, voiceId);
  }

  public static int getAiVoiceQuality(@NonNull Context context) {
    return com.google.android.accessibility.utils.output.InternalAiTts.getGlobalQuality(context);
  }

  public static void setAiVoiceQuality(@NonNull Context context, int quality) {
    com.google.android.accessibility.utils.output.InternalAiTts.setGlobalQuality(context, quality);
  }

  public static void speakWithAiVoice(
      @NonNull Context context,
      @NonNull String text,
      @Nullable String voiceId,
      float rate,
      float pitch,
      float volume,
      int stream,
      boolean flush) {
    speakWithAiVoice(
        context,
        text,
        voiceId,
        rate,
        pitch,
        volume,
        stream,
        flush,
        com.google.android.accessibility.utils.output.InternalAiTts.QUALITY_DEFAULT);
  }

  public static void speakWithAiVoice(
      @NonNull Context context,
      @NonNull String text,
      @Nullable String voiceId,
      float rate,
      float pitch,
      float volume,
      int stream,
      boolean flush,
      int quality) {
    com.google.android.accessibility.utils.output.InternalAiTts.speak(
        context,
        text,
        voiceId,
        rate,
        pitch,
        volume,
        stream,
        flush,
        quality,
        null,
        new com.google.android.accessibility.utils.output.InternalAiTts.UtteranceCallback() {
          @Override
          public void onStart(@Nullable String utteranceId) {}

          @Override
          public void onDone(@Nullable String utteranceId, boolean success) {}
        });
  }

  public static void stopAiVoice() {
    com.google.android.accessibility.utils.output.InternalAiTts.stop();
  }

  public static boolean synthesizeAiVoiceToWav(
      @NonNull Context context,
      @NonNull String text,
      @Nullable String voiceId,
      @NonNull java.io.File outFile,
      float speed,
      float pitch) {
    return synthesizeAiVoiceToWav(
        context,
        text,
        voiceId,
        outFile,
        speed,
        pitch,
        com.google.android.accessibility.utils.output.InternalAiTts.QUALITY_DEFAULT);
  }

  public static boolean synthesizeAiVoiceToWav(
      @NonNull Context context,
      @NonNull String text,
      @Nullable String voiceId,
      @NonNull java.io.File outFile,
      float speed,
      float pitch,
      int quality) {
    try {
      return com.google.android.accessibility.talkback.aitts.AiTtsEngine.synthesizeToWavFile(
          context, text, voiceId, outFile, speed, pitch, quality);
    } catch (Throwable ignored) {
      return false;
    }
  }

  public static void openAiVoiceCloneManager(@NonNull Context context) {
    com.google.android.accessibility.utils.output.InternalAiTts.openCloneVoice(context);
  }

  public static boolean synthesizeAssistantVoiceToWav(
      @NonNull Context context,
      @NonNull String text,
      @NonNull java.io.File outFile,
      float speed) {
    try {
      if (!MeridianReaderGate.isEnabled(context)) return false;
      return com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker.get(context)
          .synthesizeToWavFile(text, outFile, speed);
    } catch (Throwable ignored) {
      return false;
    }
  }

  public static void showOverlayChooser(
      @NonNull Context context,
      @NonNull String title,
      @NonNull List<String> items,
      @NonNull Consumer<Integer> onSelected) {
    AssistantPluginCapabilities.showOverlayChooser(context, title, items, onSelected);
  }

  public static boolean isOfflineSodaAvailable(@NonNull Context context) {
    try {
      return MeridianReaderGate.isEnabled(context)
          && com.google.android.accessibility.talkback.dictation.SandflyDictation.isSodaAvailable(context);
    } catch (Throwable ignored) {
      return false;
    }
  }

  @Nullable
  public static String transcribePcmWithSoda(@NonNull Context context, @NonNull byte[] pcm16kMono) {
    try {
      if (!MeridianReaderGate.isEnabled(context)) return null;
      String text = com.google.android.accessibility.talkback.dictation.SandflyDictation.transcribePcmSoda(
          context, pcm16kMono);
      return MeridianReaderGate.isEnabled(context) ? text : null;
    } catch (Throwable ignored) {
      return null;
    }
  }

  public static boolean canUseFullScreenIntent(@NonNull Context context) {
    if (android.os.Build.VERSION.SDK_INT < 34) {
      return true;
    }
    try {
      android.app.NotificationManager nm =
          context.getSystemService(android.app.NotificationManager.class);
      return nm == null || nm.canUseFullScreenIntent();
    } catch (Throwable ignored) {
      return true;
    }
  }

  @NonNull
  public static String setMonitorMode(@NonNull Context context, @NonNull String modeName) {
    return AssistantPluginCapabilities.setMonitorMode(context, modeName);
  }

  @NonNull
  public static String setMonitorRegion(@NonNull Context context, @NonNull String regionName) {
    return AssistantPluginCapabilities.setMonitorRegion(context, regionName);
  }

  public static boolean setMonitorOption(
      @NonNull Context context, @NonNull String option, boolean enabled) {
    return AssistantPluginCapabilities.setMonitorOption(context, option, enabled);
  }

  public static boolean addMonitorVipKeyword(@NonNull Context context, @NonNull String keyword) {
    return AssistantPluginCapabilities.addMonitorVipKeyword(context, keyword);
  }

  public static boolean removeMonitorVipKeyword(@NonNull Context context, @NonNull String keyword) {
    return AssistantPluginCapabilities.removeMonitorVipKeyword(context, keyword);
  }

  @NonNull
  public static List<String> getMonitorHistory(int count) {
    return AssistantPluginCapabilities.getMonitorHistory(count);
  }

  public static boolean requestFullScreenIntentPermission(@NonNull Activity activity) {
    if (android.os.Build.VERSION.SDK_INT < 34) {
      return false;
    }
    try {
      Intent intent =
          new Intent(
              android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
              Uri.parse("package:" + activity.getPackageName()));
      activity.startActivity(intent);
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Cross-process safe check whether a Remote Control session is currently connected (including paused). */
  public static boolean isRemoteControlConnected(@NonNull Context context) {
    return com.google.android.accessibility.talkback.remotecontrol.RemoteControlIpcProvider
        .queryConnected(context);
  }

  /** Same-process or reflection-fallback check whether Remote Control is connected. */
  public static boolean isRemoteControlConnected() {
    if (com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.isConnected()) {
      return true;
    }
    try {
      Class<?> at = Class.forName("android.app.ActivityThread");
      Object app = at.getMethod("currentApplication").invoke(null);
      if (app instanceof Context) {
        return isRemoteControlConnected((Context) app);
      }
    } catch (Throwable ignored) {
    }
    return false;
  }

  /** Cross-process safe trigger to send a file or folder over the active Remote Control connection. */
  public static boolean sendFileToRemoteDevice(@NonNull Context context, @NonNull File file) {
    return com.google.android.accessibility.talkback.remotecontrol.RemoteControlIpcProvider
        .requestSendFile(context, file);
  }

  public static boolean sendPathToRemoteDevice(@NonNull Context context, @NonNull String path) {
    if (path == null || path.trim().isEmpty()) return false;
    return sendFileToRemoteDevice(context, new File(path));
  }
}
