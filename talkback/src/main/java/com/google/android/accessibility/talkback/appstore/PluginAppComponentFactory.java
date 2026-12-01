/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.app.Service;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Bundle;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.CoreComponentFactory;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/**
 * Loads Android components (Services and Activities) declared in the host manifest whose
 * implementations live inside downloaded `.mpk` plugin packages.
 */
@Keep
@RequiresApi(Build.VERSION_CODES.P)
public class PluginAppComponentFactory extends CoreComponentFactory {
  private static final String TAG = "PluginComponentFactory";

  @NonNull
  @Override
  public Service instantiateService(
      @NonNull ClassLoader cl, @NonNull String className, @Nullable Intent intent)
      throws InstantiationException, IllegalAccessException, ClassNotFoundException {
    if (PluginManager.pluginIdForClass(className) != null) {
      Class<?> loaded = PluginManager.loadClassOrNull(className);
      if (loaded != null && Service.class.isAssignableFrom(loaded)) {
        try {
          return (Service) loaded.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
          LogUtils.e(TAG, t, "Failed to instantiate plugin service %s", className);
        }
      }
      LogUtils.w(TAG, "Plugin service %s unavailable; using fallback stub", className);
      return new UnavailableInputMethodService();
    }
    return super.instantiateService(cl, className, intent);
  }

  @NonNull
  @Override
  public Activity instantiateActivity(
      @NonNull ClassLoader cl, @NonNull String className, @Nullable Intent intent)
      throws InstantiationException, IllegalAccessException, ClassNotFoundException {
    if (PluginManager.pluginIdForClass(className) != null) {
      Class<?> loaded = PluginManager.loadClassOrNull(className);
      if (loaded != null && Activity.class.isAssignableFrom(loaded)) {
        try {
          return (Activity) loaded.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
          LogUtils.e(TAG, t, "Failed to instantiate plugin activity %s", className);
        }
      }
      LogUtils.w(TAG, "Plugin activity %s unavailable; finishing safely", className);
      return new UnavailablePluginActivity();
    }
    return super.instantiateActivity(cl, className, intent);
  }

  /** Safe no-op IME returned if Android binds a plugin keyboard after it was removed. */
  public static final class UnavailableInputMethodService extends InputMethodService {
    @Override
    public void onCreate() {
      super.onCreate();
      stopSelf();
    }
  }

  /** Safe no-op Activity returned if a plugin activity is launched while uninstalled. */
  public static final class UnavailablePluginActivity extends Activity {
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
      super.onCreate(savedInstanceState);
      finish();
    }
  }
}
