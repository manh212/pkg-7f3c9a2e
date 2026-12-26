package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.function.Consumer;

/**
 * Generic host Activity that runs any plugin screen implementing {@link PluginActivityDelegate}
 * (or {@link PluginAppHost}) without declaring per-plugin activities in AndroidManifest.xml.
 */
@Keep
public class PluginProxyActivity extends Activity {
  private static final String TAG = "PluginProxyActivity";
  public static final String EXTRA_PLUGIN_ID = "meridian.plugin.id";
  public static final String EXTRA_TARGET_CLASS = "meridian.plugin.target_class";

  @Nullable private PluginActivityDelegate delegate;
  @Nullable private PluginAppHost appHost;
  @Nullable private String activeId;
  @Nullable private String activeClass;
  @Nullable private Runnable releaseReaderWatch;
  @Nullable private Runnable unregisterBackCallback;
  private boolean hostStarted;
  private boolean hostResumed;
  private boolean hostDestroyed;
  private boolean delegateLoadingAsync;
  @Nullable private Intent pendingNewIntent;

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    Intent intent = getIntent();
    String pluginId = intent != null ? intent.getStringExtra(EXTRA_PLUGIN_ID) : null;
    String targetClass = intent != null ? intent.getStringExtra(EXTRA_TARGET_CLASS) : null;
    String owner = taskPluginId();
    if (owner == null && forwardTaskIntent(intent)) {
      finish();
      return;
    }
    if (owner != null && !PluginTaskRouter.owns(owner, intent)) {
      finish();
      return;
    }
    if (pluginId == null || pluginId.isEmpty() || targetClass == null || targetClass.isEmpty()) {
      finish();
      return;
    }
    if (!MeridianReaderGate.checkStart(this, pluginId)) {
      finish();
      return;
    }
    if (owner != null && getTitle() != null) {
      setTaskDescription(new ActivityManager.TaskDescription(getTitle().toString()));
    }
    activeId = pluginId;
    activeClass = targetClass;
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, pluginId);
    if (PluginManager.isLoaderCached(pluginId)) {
      attachDelegate(pluginId, targetClass, loadDelegateClass(pluginId, targetClass), savedInstanceState);
      return;
    }
    delegateLoadingAsync = true;
    Bundle savedCopy = savedInstanceState != null ? new Bundle(savedInstanceState) : null;
    loadDelegateClassAsync(
        pluginId,
        targetClass,
        loaded -> {
          delegateLoadingAsync = false;
          if (hostDestroyed || isFinishing() || isDestroyed()) {
            return;
          }
          if (!attachDelegate(pluginId, targetClass, loaded, savedCopy)) {
            return;
          }
          if (delegate != null && MeridianReaderGate.canResume(this, activeId)) {
            if (hostStarted) {
              delegate.onStart();
            }
            if (hostResumed) {
              delegate.onResume();
            }
            if (pendingNewIntent != null) {
              Intent queuedIntent = pendingNewIntent;
              pendingNewIntent = null;
              delegate.onNewIntent(queuedIntent);
            }
          }
        });
  }

  private boolean attachDelegate(
      String pluginId,
      String targetClass,
      @Nullable Class<?> loaded,
      @Nullable Bundle savedInstanceState) {
    if (loaded == null) {
      finish();
      return false;
    }
    try {
      Object instance = loaded.getDeclaredConstructor().newInstance();
      if (instance instanceof PluginActivityDelegate || instance instanceof PluginAppHost) {
        unregisterBackCallback = PluginActivityBack.register(this, this::handleBack);
      }
      if (instance instanceof PluginActivityDelegate) {
        delegate = (PluginActivityDelegate) instance;
        delegate.onCreate(this, savedInstanceState);
        return true;
      } else if (instance instanceof PluginAppHost) {
        appHost = (PluginAppHost) instance;
        setContentView(appHost.onCreateView(this, savedInstanceState));
        return true;
      } else {
        finish();
        return false;
      }
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to launch plugin UI %s/%s", pluginId, targetClass);
      finish();
      return false;
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    hostStarted = true;
    if (!MeridianReaderGate.canResume(this, activeId)) return;
    if (delegate != null) delegate.onStart();
  }

  @Override
  protected void onResume() {
    super.onResume();
    hostResumed = true;
    if (!MeridianReaderGate.canResume(this, activeId)) return;
    if (delegate != null) delegate.onResume();
  }

  @Override
  protected void onPause() {
    hostResumed = false;
    if (delegate != null) delegate.onPause();
    super.onPause();
  }

  @Override
  protected void onStop() {
    hostStarted = false;
    if (delegate != null) delegate.onStop();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    hostDestroyed = true;
    pendingNewIntent = null;
    if (unregisterBackCallback != null) {
      unregisterBackCallback.run();
      unregisterBackCallback = null;
    }
    if (releaseReaderWatch != null) releaseReaderWatch.run();
    if (delegate != null) delegate.onDestroy();
    super.onDestroy();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    if (intent == null) return;
    String owner = taskPluginId();
    if (owner == null && forwardTaskIntent(intent)) return;
    if (owner != null && (activeId == null || !activeId.equals(intent.getStringExtra(EXTRA_PLUGIN_ID))
        || activeClass == null || !activeClass.equals(intent.getStringExtra(EXTRA_TARGET_CLASS)))) return;
    if (!MeridianReaderGate.checkStart(this, activeId)) return;
    if (owner != null && PluginTaskRouter.isPlainReopen(intent)) return;
    setIntent(intent);
    if (delegate != null) {
      delegate.onNewIntent(intent);
    } else if (delegateLoadingAsync) {
      pendingNewIntent = intent;
    }
  }

  @Nullable
  String taskPluginId() {
    return null;
  }

  @Nullable
  Class<?> loadDelegateClass(String pluginId, String targetClass) {
    return PluginManager.loadClassOrNull(this, pluginId, targetClass);
  }

  void loadDelegateClassAsync(
      String pluginId, String targetClass, Consumer<Class<?>> onLoaded) {
    PluginManager.loadClassAsync(this, pluginId, targetClass, onLoaded);
  }

  private boolean forwardTaskIntent(@Nullable Intent intent) {
    Intent routed = PluginTaskRouter.routeProxy(this, intent);
    if (routed == null) return false;
    String pluginId = routed.getStringExtra(EXTRA_PLUGIN_ID);
    if (MeridianReaderGate.checkStart(this, pluginId)) startActivity(routed);
    return true;
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (!MeridianReaderGate.canStart(this, activeId)) return;
    if (delegate != null) delegate.onActivityResult(requestCode, resultCode, data);
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (!MeridianReaderGate.canStart(this, activeId)) return;
    if (delegate != null) {
      delegate.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    if (delegate != null) delegate.onSaveInstanceState(outState);
  }

  @Override
  public void onBackPressed() {
    handleBack();
  }

  @SuppressWarnings("deprecation")
  private void handleBack() {
    if (isFinishing() || isDestroyed()) return;
    dispatchPluginBack(delegate, appHost, super::onBackPressed);
  }

  static void dispatchPluginBack(
      @Nullable PluginActivityDelegate delegate,
      @Nullable PluginAppHost appHost,
      Runnable platformBack) {
    boolean handled =
        delegate != null
            ? delegate.onBackPressed()
            : appHost != null && appHost.onBackPressed();
    if (!handled) platformBack.run();
  }
}
