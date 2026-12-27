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

  static void runOptionalStep(String step, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException | LinkageError error) {
      Log.e("MeridianStartup", "Failed startup step " + step + " (" + error.getClass().getName() + ")");
    }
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
      runOptionalStep("syncComponents", () -> KeyboardModule.syncComponents(this));
      runOptionalStep("syncService", () -> VnspeakIntegration.syncService(this));
      runOptionalStep("syncLauncher", () -> MeridianLauncherIntegration.syncLauncher(this));
      runOptionalStep("syncAssistant", () -> com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.syncAssistant(this));
      runOptionalStep("syncSms", () -> MeridianSmsIntegration.syncSms(this));
      runOptionalStep("syncNews", () -> com.google.android.accessibility.talkback.appstore.DocBaoShareActivity.syncComponent(this));
      runOptionalStep("syncMusic", () -> com.google.android.accessibility.talkback.appstore.MusicOpenActivity.syncComponent(this));
      runOptionalStep("syncRecorder", () -> RecorderIntegration.syncRecorder(this));
      runOptionalStep("syncPhone", () -> PhoneIntegration.syncPhone(this));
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
    runOptionalStep("registerDongLaoTts", () -> com.google.android.accessibility.talkback.aitts.DongLaoTtsBeta.register());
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
