package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Keep;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.actor.DimScreenActor;
import com.google.android.accessibility.talkback.pause.PauseController;
import com.google.android.accessibility.talkback.texteditor.EditorDocuments;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;

/**
 * Deep host ABI bridge between Meridian's screen reader and the {@code meridian_recorder}
 * {@code .mpk} plugin.
 */
@Keep
public final class RecorderHostBridge {
  private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

  private RecorderHostBridge() {}

  @Keep
  public interface CallMonitor {
    void onAccessibilityEvent(Context context, AccessibilityEvent event);

    default void start(Context context) {}
  }

  @Keep
  public interface RecorderController {
    boolean executeCommand(Context context, String commandId);

    String statusSummary(Context context);

    boolean isRecordingOrStarting();

    boolean isCameraInUse();

    void releaseCameraIfActive(Context context);

    void updateCallerHint(String packageName, String callerHint);

    String diagnosticLogs(Context context);
  }

  private static final ExecutorService MONITOR_LOADER =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "MeridianRecorderMonitorLoader");
            t.setDaemon(true);
            return t;
          });

  private static volatile CallMonitor callMonitor;
  private static volatile RecorderController controller;
  private static volatile boolean monitorLoadScheduled;
  private static volatile int audioRouteIndex;
  private static volatile boolean playbackActive;
  private static volatile boolean monitorSuspended;
  private static long monitorGeneration;

  public static boolean isScreenReaderActive() {
    return !monitorSuspended && TalkBackService.isServiceActive() && !PauseController.isPaused();
  }

  public static boolean isScreenReaderPaused() {
    return PauseController.isPaused();
  }

  public static boolean speak(String text, boolean interrupt) {
    if (text == null || text.isEmpty() || !isScreenReaderActive()) {
      return false;
    }
    TalkBackService service = TalkBackService.getInstance();
    if (service == null) {
      return false;
    }
    SpeechController.SpeakOptions options =
        SpeechController.SpeakOptions.create()
            .setFlags(
                FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
                    | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE)
            .setQueueMode(
                interrupt
                    ? SpeechController.QUEUE_MODE_INTERRUPT
                    : SpeechController.QUEUE_MODE_QUEUE);
    service.getSpeechController().speak(text, null, options);
    return true;
  }

  /** Launches an Activity safely on the main thread, preferring TalkBackService context. */
  public static void launchPluginActivity(Context fallbackContext, Intent intent) {
    if (intent == null) {
      return;
    }
    Context host = TalkBackService.getInstance();
    Context target = host != null ? host : fallbackContext;
    if (target == null) {
      return;
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    MAIN_HANDLER.post(
        () -> {
          try {
            target.startActivity(intent);
          } catch (RuntimeException error) {
            com.google.android.libraries.accessibility.utils.log.LogUtils.w(
                "RecorderHostBridge", "Recorder activity launch failed (%s)", error.getClass().getSimpleName());
          }
        });
  }

  public static void registerController(RecorderController recorderController) {
    controller = recorderController;
  }

  public static synchronized void invalidateMonitor() {
    monitorGeneration++;
    monitorLoadScheduled = false;
    callMonitor = null;
    controller = null;
  }

  static synchronized void setMonitorSuspended(boolean suspended) {
    monitorSuspended = suspended;
    if (suspended) monitorGeneration++;
  }

  static void startMonitorIfLoaded(Context context) {
    final CallMonitor ready = callMonitor;
    if (ready == null || context == null) return;
    final Context app = context.getApplicationContext();
    MAIN_HANDLER.post(
        () -> {
          if (callMonitor == ready && isScreenReaderActive()) {
            try {
              ready.start(app);
            } catch (RuntimeException | LinkageError error) {
              com.google.android.libraries.accessibility.utils.log.LogUtils.w(
                  "RecorderHostBridge", "Recorder monitor start failed (%s)", error.getClass().getSimpleName());
            }
          }
        });
  }

  /** Resolves {@code MeridianCallMonitor} off the main thread so AccessibilityService never stalls. */
  public static synchronized void preloadMonitorAsync(Context context) {
    if (context == null || monitorSuspended || callMonitor != null || monitorLoadScheduled) {
      return;
    }
    final Context appContext = context.getApplicationContext();
    monitorLoadScheduled = true;
    final long generation = monitorGeneration;
    MONITOR_LOADER.execute(
        () -> {
          CallMonitor loadedMonitor = null;
          try {
            if (PluginManager.isInstalled(appContext, RecorderIntegration.PLUGIN_ID)) {
              Class<?> loaded =
                  PluginManager.loadClassOrNull(
                      appContext,
                      RecorderIntegration.PLUGIN_ID,
                      "vn.ghiam.cuocgoi.MeridianCallMonitor");
              if (loaded != null) {
                loadedMonitor =
                    loaded.asSubclass(CallMonitor.class).getDeclaredConstructor().newInstance();
              }
            }
          } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            loadedMonitor = null;
          }
          synchronized (RecorderHostBridge.class) {
            if (generation == monitorGeneration && !monitorSuspended) {
              callMonitor = loadedMonitor;
              monitorLoadScheduled = false;
            }
          }
          startMonitorIfLoaded(appContext);
        });
  }

  public static void setPlaybackActive(boolean active) {
    playbackActive = active;
  }

  public static boolean isPlaybackActive() {
    return playbackActive;
  }

  public static boolean isRecordingOrStarting() {
    RecorderController c = controller;
    return c != null && c.isRecordingOrStarting();
  }

  public static String statusSummary(Context context) {
    RecorderController c = controller;
    return c == null ? "" : c.statusSummary(context);
  }

  public static boolean isRecorderCameraInUse() {
    RecorderController c = controller;
    return c != null && c.isCameraInUse();
  }

  public static void releaseRecorderCameraIfActive(Context context) {
    RecorderController c = controller;
    if (c != null) {
      c.releaseCameraIfActive(context);
    }
  }

  public static boolean dispatchCommand(Context context, String commandId) {
    if (context == null || commandId == null) {
      return false;
    }
    RecorderController c = controller;
    if (c != null) {
      return c.executeCommand(context, commandId);
    }
    if (!PluginManager.isInstalled(context, RecorderIntegration.PLUGIN_ID)) {
      return false;
    }
    try {
      Class<?> cls =
          PluginManager.loadClassOrNull(
              context, RecorderIntegration.PLUGIN_ID, "vn.ghiam.cuocgoi.RecorderCommands");
      if (cls == null) {
        return false;
      }
      Object res = cls.getMethod("dispatch", Context.class, String.class).invoke(null, context, commandId);
      return Boolean.TRUE.equals(res);
    } catch (ReflectiveOperationException | RuntimeException e) {
      return false;
    }
  }

  public static void notifyCallerHint(String packageName, String callerHint) {
    RecorderController c = controller;
    if (c != null && callerHint != null && !callerHint.isEmpty()) {
      c.updateCallerHint(packageName, callerHint);
    }
  }

  public static String diagnosticLogs(Context context) {
    RecorderController c = controller;
    return c == null ? "" : c.diagnosticLogs(context);
  }

  public static boolean saveToEditorDocument(Context context, String title, String content) {
    if (context == null || content == null) {
      return false;
    }
    try {
      EditorDocuments.INSTANCE.init(context.getFilesDir());
      String name =
          (title == null || title.trim().isEmpty())
              ? EditorDocuments.INSTANCE.defaultName(System.currentTimeMillis())
              : title.trim();
      return EditorDocuments.INSTANCE.create(name, content) != null;
    } catch (RuntimeException e) {
      return false;
    }
  }

  public static boolean isOfflineDictationAvailable(Context context) {
    return context != null && FeaturePlugins.isOfflineDictationInstalled(context);
  }

  public static boolean isLocalLlmAvailable(Context context) {
    return context != null && PluginManager.isInstalled(context, FeaturePlugins.LOCAL_LLM);
  }

  public static boolean isDimScreenEnabled(Context context) {
    if (context == null) {
      return false;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    return DimScreenActor.isDimScreenEnabled(context, prefs);
  }

  public static void setDimScreenEnabled(Context context, boolean dim) {
    if (context == null) {
      return;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs
        .edit()
        .putBoolean(context.getString(R.string.pref_dim_when_talkback_enabled_key), dim)
        .apply();
  }

  /** Screen curtain state, backed by Meridian's dim-screen setting. */
  public static boolean isScreenCurtainOn() {
    TalkBackService service = TalkBackService.getInstance();
    return service != null && isDimScreenEnabled(service);
  }

  public static boolean setScreenCurtain(boolean enabled) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null) {
      return false;
    }
    setDimScreenEnabled(service, enabled);
    return service.setScreenCurtain(enabled);
  }

  /** Cycles audio output routing synchronized with Meridian's AudioDeviceRouter. */
  public static String cycleAudioOutput(Context context) {
    if (context == null) {
      return "Mặc định";
    }
    audioRouteIndex = (audioRouteIndex + 1) % 3;
    String routerTarget =
        audioRouteIndex == 1 ? "earpiece" : (audioRouteIndex == 2 ? "bluetooth" : "speaker");
    TalkBackService service = TalkBackService.getInstance();
    if (service != null) {
      service.setRecorderAudioTarget(routerTarget);
    }
    AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    if (am != null) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (audioRouteIndex == 0) {
          am.clearCommunicationDevice();
        } else {
          int targetType =
              audioRouteIndex == 1
                  ? AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                  : AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
          for (AudioDeviceInfo dev : am.getAvailableCommunicationDevices()) {
            if (dev.getType() == targetType) {
              am.setCommunicationDevice(dev);
              break;
            }
          }
        }
      } else {
        am.setSpeakerphoneOn(audioRouteIndex == 0);
      }
    }
    return audioRouteIndex == 1
        ? "Loa thoại"
        : (audioRouteIndex == 2 ? "Tai nghe Bluetooth" : "Loa ngoài");
  }

  public static void onAccessibilityEvent(Context context, AccessibilityEvent event) {
    if (context == null || event == null) {
      return;
    }
    CallMonitor monitor = callMonitor;
    if (monitor != null) {
      monitor.onAccessibilityEvent(context, event);
    }
  }
}
