package com.google.android.accessibility.talkback.appstore;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.PersistableBundle;
import androidx.annotation.Keep;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Generic host JobService that routes JobScheduler jobs to a plugin {@link PluginJobHost} without
 * declaring per-plugin job services in AndroidManifest.xml.
 */
@Keep
public final class PluginProxyJobService extends JobService {
  private static final String TAG = "PluginProxyJobService";
  public static final String EXTRA_PLUGIN_ID = PluginProxyActivity.EXTRA_PLUGIN_ID;
  public static final String EXTRA_TARGET_CLASS = PluginProxyActivity.EXTRA_TARGET_CLASS;

  private final ConcurrentHashMap<Integer, PluginJobHost> active = new ConcurrentHashMap<>();

  @Override
  public boolean onStartJob(JobParameters params) {
    if (params == null) return false;
    PersistableBundle extras = params.getExtras();
    if (extras == null) return false;
    String pluginId = extras.getString(EXTRA_PLUGIN_ID);
    String targetClass = extras.getString(EXTRA_TARGET_CLASS);
    if (pluginId == null || pluginId.isEmpty() || targetClass == null || targetClass.isEmpty()) {
      return false;
    }
    if (!MeridianReaderGate.canStart(this, pluginId)) return false;
    Class<?> loaded = PluginManager.loadClassOrNull(this, pluginId, targetClass);
    if (loaded == null) return false;
    try {
      Object instance = loaded.getDeclaredConstructor().newInstance();
      if (!(instance instanceof PluginJobHost)) return false;
      PluginJobHost delegate = (PluginJobHost) instance;
      active.put(params.getJobId(), delegate);
      boolean running = delegate.onStartJob(this, params);
      if (!running) {
        active.remove(params.getJobId(), delegate);
      }
      return running;
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to start plugin job %s/%s", pluginId, targetClass);
      active.remove(params.getJobId());
      return false;
    }
  }

  @Override
  public boolean onStopJob(JobParameters params) {
    if (params == null) return false;
    PluginJobHost delegate = active.remove(params.getJobId());
    if (delegate == null) return false;
    try {
      return delegate.onStopJob(this, params);
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to stop plugin job %d", params.getJobId());
      return false;
    }
  }
}
