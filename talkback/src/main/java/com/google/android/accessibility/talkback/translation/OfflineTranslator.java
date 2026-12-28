/*
 * Copyright (C) 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.translation;

import android.content.Context;
import java.util.function.Consumer;

/**
 * On-device translation facade backed by the optional {@code offline_translation} plugin.
 *
 * <p>When the plugin is not installed, model download and offline translation report unavailable
 * cleanly without requiring ML Kit Translate in the core APK.
 */
public class OfflineTranslator {

  public interface DownloadCallback {
    void onSuccess();

    void onFailure();
  }

  public interface TranslateCallback {
    void onSuccess(String translatedText);

    void onFailure();
  }

  private final Context context;
  private volatile boolean downloadInProgress;

  public OfflineTranslator(Context context) {
    this.context = context.getApplicationContext();
  }

  public String getSourceLanguage() {
    return TranslationPreferences.getSourceLanguage(context);
  }

  public String getTargetLanguage() {
    return TranslationPreferences.getTargetLanguage(context);
  }

  public boolean isDownloadInProgress() {
    return downloadInProgress;
  }

  public void downloadModelIfNeeded(DownloadCallback callback) {
    OnDeviceTranslation engine = OnDeviceTranslations.get();
    if (engine == null) {
      callback.onFailure();
      return;
    }
    downloadInProgress = true;
    String from = getSourceLanguage();
    String to = getTargetLanguage();
    try {
      engine.downloaded(
          languages -> {
            if (languages.contains(from)) {
              finishPairDownload(engine, to, languages.contains(to), callback);
            } else {
              engine.download(
                  from, false,
                  success -> {
                    if (success) {
                      finishPairDownload(engine, to, languages.contains(to), callback);
                    } else {
                      downloadInProgress = false;
                      callback.onFailure();
                    }
                    return kotlin.Unit.INSTANCE;
                  });
            }
            return kotlin.Unit.INSTANCE;
          });
    } catch (LinkageError e) {
      downloadInProgress = false;
      OnDeviceTranslations.refresh();
      callback.onFailure();
    }
  }

  private void finishPairDownload(
      OnDeviceTranslation engine, String to, boolean downloaded, DownloadCallback callback) {
    if (downloaded) {
      downloadInProgress = false;
      callback.onSuccess();
      return;
    }
    try {
      engine.download(
          to, false,
          success -> {
            downloadInProgress = false;
            if (success) {
              callback.onSuccess();
            } else {
              callback.onFailure();
            }
            return kotlin.Unit.INSTANCE;
          });
    } catch (LinkageError e) {
      downloadInProgress = false;
      OnDeviceTranslations.refresh();
      callback.onFailure();
    }
  }

  /** Reports whether the models for both languages of the current pair are on the device. */
  public void isModelDownloaded(Consumer<Boolean> callback) {
    OnDeviceTranslation engine = OnDeviceTranslations.get();
    if (engine == null) {
      callback.accept(false);
      return;
    }
    try {
      engine.downloaded(
          languages -> {
            boolean downloaded =
                languages.contains(getSourceLanguage()) && languages.contains(getTargetLanguage());
            callback.accept(downloaded);
            return kotlin.Unit.INSTANCE;
          });
    } catch (LinkageError e) {
      OnDeviceTranslations.refresh();
      callback.accept(false);
    }
  }

  public void translate(String text, TranslateCallback callback) {
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allows(
            context, "translation")
        || !com.google.android.accessibility.talkback.licensing.AccountSession.hasValidLicense(context)
        || (com.google.android.accessibility.luamemory.LuaMemory.INSTANCE.isAvailable()
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(0x2B95E4F7C108A63DL) != 0x31A737AB9140470EL)) {
      callback.onFailure();
      return;
    }
    OnDeviceTranslation engine = OnDeviceTranslations.get();
    if (engine == null) {
      callback.onFailure();
      return;
    }
    try {
      engine.translate(
          text,
          getSourceLanguage(),
          getTargetLanguage(),
          result -> {
            if (result != null) {
              callback.onSuccess(result);
            } else {
              callback.onFailure();
            }
            return kotlin.Unit.INSTANCE;
          });
    } catch (LinkageError e) {
      OnDeviceTranslations.refresh();
      callback.onFailure();
    }
  }
}
