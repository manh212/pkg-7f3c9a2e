package com.google.android.accessibility.talkback.appstore;

import android.app.job.JobParameters;
import android.app.job.JobService;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/**
 * JobService delegate hosted inside {@link PluginProxyJobService} so plugins can schedule Android
 * JobScheduler jobs without declaring per-plugin job services in the host manifest.
 */
@Keep
public interface PluginJobHost {
  boolean onStartJob(@NonNull JobService host, @NonNull JobParameters params);

  boolean onStopJob(@NonNull JobService host, @NonNull JobParameters params);
}
