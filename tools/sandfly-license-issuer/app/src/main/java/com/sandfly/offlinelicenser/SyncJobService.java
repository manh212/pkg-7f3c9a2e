package com.sandfly.offlinelicenser;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class SyncJobService extends JobService {
  @Override public boolean onStartJob(JobParameters params) { return false; }
  @Override public boolean onStopJob(JobParameters params) { return false; }
}
