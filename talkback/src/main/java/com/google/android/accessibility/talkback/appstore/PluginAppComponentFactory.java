/*
 * Copyright 2026 Meridian contributors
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
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.app.Service;
import android.content.Context;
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
    String pluginId = PluginManager.pluginIdForClass(className);
    if (pluginId != null) {
      Context app = PluginManager.applicationContext();
      if (app != null && !MeridianReaderGate.canStart(app, pluginId)) {
        return new UnavailableInputMethodService();
      }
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
    String pluginId = PluginManager.pluginIdForClass(className);
    if (pluginId != null) {
      Context app = PluginManager.applicationContext();
      if (app != null && !MeridianReaderGate.checkStart(app, pluginId)) {
        return new UnavailablePluginActivity();
      }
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

  @NonNull
  @Override
  public BroadcastReceiver instantiateReceiver(
      @NonNull ClassLoader cl, @NonNull String className, @Nullable Intent intent)
      throws InstantiationException, IllegalAccessException, ClassNotFoundException {
    String pluginId = PluginManager.pluginIdForClass(className);
    if (pluginId != null) {
      Context app = PluginManager.applicationContext();
      if (app != null && !MeridianReaderGate.canStart(app, pluginId)) {
        return new BroadcastReceiver() {
          @Override
          public void onReceive(android.content.Context context, Intent i) {}
        };
      }
      Class<?> loaded = PluginManager.loadClassOrNull(className);
      if (loaded != null && BroadcastReceiver.class.isAssignableFrom(loaded)) {
        try {
          return (BroadcastReceiver) loaded.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
          LogUtils.e(TAG, t, "Failed to instantiate plugin receiver %s", className);
        }
      }
      LogUtils.w(TAG, "Plugin receiver %s unavailable; using no-op", className);
      return new BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent i) {}
      };
    }
    return super.instantiateReceiver(cl, className, intent);
  }

  @NonNull
  @Override
  public ContentProvider instantiateProvider(
      @NonNull ClassLoader cl, @NonNull String className)
      throws InstantiationException, IllegalAccessException, ClassNotFoundException {
    if (PluginManager.pluginIdForClass(className) != null) {
      Class<?> loaded = PluginManager.loadClassOrNull(className);
      if (loaded != null && ContentProvider.class.isAssignableFrom(loaded)) {
        try {
          return (ContentProvider) loaded.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
          LogUtils.e(TAG, t, "Failed to instantiate plugin provider %s", className);
        }
      }
      LogUtils.w(TAG, "Plugin provider %s unavailable; using no-op", className);
      return new UnavailablePluginProvider();
    }
    return super.instantiateProvider(cl, className);
  }

  public static final class UnavailablePluginProvider extends ContentProvider {
    @Override public boolean onCreate() { return false; }
    @Override public android.database.Cursor query(@NonNull android.net.Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(@NonNull android.net.Uri u) { return null; }
    @Override public android.net.Uri insert(@NonNull android.net.Uri u, android.content.ContentValues v) { return null; }
    @Override public int delete(@NonNull android.net.Uri u, String s, String[] a) { return 0; }
    @Override public int update(@NonNull android.net.Uri u, android.content.ContentValues v, String s, String[] a) { return 0; }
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
