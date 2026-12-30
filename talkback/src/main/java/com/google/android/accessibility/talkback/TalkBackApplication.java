/*
 * Copyright (C) 2023 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.google.android.accessibility.talkback.appstore.KeyboardModule;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.PluginStateCleaner;
import com.google.android.accessibility.talkback.appstore.MeridianLauncherIntegration;
import com.google.android.accessibility.talkback.appstore.MeridianSmsIntegration;
import com.google.android.accessibility.talkback.appstore.PhoneIntegration;
import com.google.android.accessibility.talkback.appstore.RecorderIntegration;
import com.google.android.accessibility.talkback.aitts.AiTtsEngine;
import com.google.android.accessibility.talkback.appstore.VnspeakIntegration;
import com.google.android.accessibility.talkback.backup.SettingsBackup;
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager;
import com.google.android.accessibility.talkback.migration.SettingsImporter;
import com.google.android.accessibility.talkback.report.CrashLog;
import com.google.android.accessibility.talkback.report.DiagnosticCredentialPrefs;
import com.google.android.accessibility.talkback.training.PageConfigMapperImpl;
import com.google.android.accessibility.talkback.training.TalkBackDisabledWarmingDialogImpl;
import com.google.android.accessibility.talkback.training.TrainingConfigMapperImpl;
import com.google.android.accessibility.talkback.training.TrainingSectionLoggerImpl;
import com.google.android.accessibility.talkback.training.content.TutorialContentSupplierImpl;
import com.google.android.accessibility.talkback.trainingcommon.TrainingActivityInterfaceInjector;
import com.google.android.accessibility.talkback.trainingcommon.content.TutorialContentInterfaceInjector;
import com.google.android.accessibility.utils.FormFactorUtils;

/** A top level Application for TalkBack. */
public class TalkBackApplication extends Application {

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);
    PluginManager.init(this);
  }

  private static final ExecutorService STARTUP_SYNC_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "meridian-plugin-sync");
            t.setDaemon(true);
            return t;
          });

  static void runOptionalStep(String step, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException | LinkageError error) {
      Log.e("MeridianStartup", "Failed startup step " + step + " (" + error.getClass().getName() + ")");
    }
  }

  public static void runPluginSyncAsync(String step, Runnable action) {
    STARTUP_SYNC_EXECUTOR.execute(() -> runOptionalStep(step, action));
  }

  @Override
  public void onCreate() {
    super.onCreate();
    CrashLog.install(this);

    // Before anything loads the preferences, so settings from the old app ID are not overwritten.
    // Only Meridian's main process imports them, not the notification reply's.
    String process = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        ? Application.getProcessName() : null;
    if (MainProcessBootstrapProvider.isMainProcess(
        Build.VERSION.SDK_INT, getPackageName(), process, MainProcessBootstrapProvider.isInstalled())) {
      runOptionalStep("resumePendingHostUpdates", () -> com.google.android.accessibility.talkback.appstore.KeyboardStore.resumePendingHostUpdates(this));
      AccessibilityBindingDiagnostics.onApplicationCreate(this);
      runOptionalStep("registerLauncherBadges", () -> com.google.android.accessibility.talkback.appstore.LauncherBadgeReceiver.register(this));
      final android.content.Context appContext = getApplicationContext();
      runPluginSyncAsync(
          "applicationPluginSync",
          () -> {
            runOptionalStep("syncComponents", () -> KeyboardModule.syncComponents(appContext));
            runOptionalStep("syncService", () -> VnspeakIntegration.syncService(appContext));
            runOptionalStep("syncLauncher", () -> MeridianLauncherIntegration.syncLauncher(appContext));
            runOptionalStep(
                "syncAssistant",
                () ->
                    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
                        .syncAssistant(appContext));
            runOptionalStep("syncSms", () -> MeridianSmsIntegration.syncSms(appContext));
            runOptionalStep(
                "syncNews",
                () ->
                    com.google.android.accessibility.talkback.appstore.DocBaoShareActivity
                        .syncComponent(appContext));
            runOptionalStep(
                "syncMusic",
                () ->
                    com.google.android.accessibility.talkback.appstore.MusicOpenActivity
                        .syncComponent(appContext));
            runOptionalStep("syncRecorder", () -> RecorderIntegration.syncRecorder(appContext));
            runOptionalStep("syncPhone", () -> PhoneIntegration.syncPhone(appContext));
          });
      runOptionalStep("importSettings", () -> SettingsImporter.importIfNeeded(this));
      runOptionalStep("applyInitialDefaultsIfNeeded", () -> SettingsBackup.applyInitialDefaultsIfNeeded(this));
      runOptionalStep("pruneUninstalled", () -> PluginStateCleaner.pruneUninstalled(this));
      runOptionalStep("applyEventProcessingLevelResetIfNeeded", () -> SettingsBackup.applyEventProcessingLevelResetIfNeeded(this));
      runOptionalStep("applyUsageHintsResetIfNeeded", () -> SettingsBackup.applyUsageHintsResetIfNeeded(this));
      runOptionalStep("applySmallAudioBufferResetIfNeeded", () -> SettingsBackup.applySmallAudioBufferResetIfNeeded(this));
      runOptionalStep("prepareDirectBoot", () -> DeviceLicenseManager.prepareDirectBoot(this));
      runOptionalStep("prefsSelfHeal", () -> PrefsSelfHeal.healIfVersionChanged(this));
    }

    runOptionalStep("diagnosticCredentialPrefs", () -> DiagnosticCredentialPrefs.install(this));
    runOptionalStep("registerAiTts", () -> AiTtsEngine.register(this));
    runOptionalStep(
        "registerSpatialBridge",
        () ->
            com.aistudio.mediatool.core.spatial.MeridianSpatialBridge.register(
                com.google.android.accessibility.talkback.licensing.ServerAssetVault::openAsset,
                com.google.android.accessibility.talkback.licensing.ServerAssetVault::resolveAuthorizedBlob,
                io.meridian.licensing.VpsTlsPinning::socketFactory,
                io.meridian.licensing.VpsTlsPinning::trustManager));
    FormFactorUtils.initialize(this);
    PackageNameProvider.initialize(this);
    TrainingActivityInterfaceInjector.initialize(
        new TrainingConfigMapperImpl(),
        new PageConfigMapperImpl(),
        TrainingSectionLoggerImpl::new,
        TalkBackDisabledWarmingDialogImpl::new);
    TutorialContentInterfaceInjector.initialize(new TutorialContentSupplierImpl());
  }
}
