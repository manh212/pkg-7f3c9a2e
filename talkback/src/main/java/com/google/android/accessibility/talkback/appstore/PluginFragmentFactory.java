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

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentFactory;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/**
 * Instantiates Fragments whose classes live inside downloaded `.mpk` plugin packages, falling back
 * to the host app's default {@link FragmentFactory}.
 */
@Keep
public final class PluginFragmentFactory extends FragmentFactory {
  private static final String TAG = "PluginFragmentFactory";
  private final FragmentFactory delegate;

  public PluginFragmentFactory(@NonNull FragmentFactory delegate) {
    this.delegate = delegate;
  }

  @NonNull
  @Override
  public Fragment instantiate(@NonNull ClassLoader classLoader, @NonNull String className) {
    if (PluginManager.pluginIdForClass(className) != null) {
      Class<?> loaded = PluginManager.loadClassOrNull(className);
      if (loaded != null && Fragment.class.isAssignableFrom(loaded)) {
        try {
          return (Fragment) loaded.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
          LogUtils.e(TAG, t, "Failed to instantiate plugin fragment %s", className);
        }
      }
      return new Fragment();
    }
    return delegate.instantiate(classLoader, className);
  }
}
