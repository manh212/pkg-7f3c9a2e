package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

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
  @Nullable private String activeId;
  @Nullable private Runnable releaseReaderWatch;

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    Intent intent = getIntent();
    String pluginId = intent != null ? intent.getStringExtra(EXTRA_PLUGIN_ID) : null;
    String targetClass = intent != null ? intent.getStringExtra(EXTRA_TARGET_CLASS) : null;
    if (pluginId == null || pluginId.isEmpty() || targetClass == null || targetClass.isEmpty()) {
      finish();
      return;
    }
    if (!MeridianReaderGate.checkStart(this, pluginId)) {
      finish();
      return;
    }
    activeId = pluginId;
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, pluginId);
    Class<?> loaded = PluginManager.loadClassOrNull(this, pluginId, targetClass);
    if (loaded == null) {
      finish();
      return;
    }
    try {
      Object instance = loaded.getDeclaredConstructor().newInstance();
      if (instance instanceof PluginActivityDelegate) {
        delegate = (PluginActivityDelegate) instance;
        delegate.onCreate(this, savedInstanceState);
      } else if (instance instanceof PluginAppHost) {
        setContentView(((PluginAppHost) instance).onCreateView(this, savedInstanceState));
      } else {
        finish();
      }
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to launch plugin UI %s/%s", pluginId, targetClass);
      finish();
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    if (!MeridianReaderGate.canResume(this, activeId)) return;
    if (delegate != null) delegate.onStart();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (!MeridianReaderGate.canResume(this, activeId)) return;
    if (delegate != null) delegate.onResume();
  }

  @Override
  protected void onPause() {
    if (delegate != null) delegate.onPause();
    super.onPause();
  }

  @Override
  protected void onStop() {
    if (delegate != null) delegate.onStop();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    if (releaseReaderWatch != null) releaseReaderWatch.run();
    if (delegate != null) delegate.onDestroy();
    super.onDestroy();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    if (!MeridianReaderGate.checkStart(this, activeId)) return;
    setIntent(intent);
    if (delegate != null && intent != null) delegate.onNewIntent(intent);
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
    if (delegate != null && delegate.onBackPressed()) {
      return;
    }
    super.onBackPressed();
  }
}
