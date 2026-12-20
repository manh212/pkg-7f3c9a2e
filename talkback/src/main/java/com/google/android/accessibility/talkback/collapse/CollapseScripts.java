/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.collapse;

import android.text.TextUtils;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Active collapse scripts, keyed by package name. Only packages whose corresponding App Store
 * plugin is installed are active; dynamically loaded scripts from {@code a11y_*.mpk} override
 * built-in fallbacks so plugin updates take effect without updating the main app.
 */
public final class CollapseScripts {
  private static final Map<String, CollapseScript> BUILTIN_BY_PACKAGE = new HashMap<>();
  private static volatile Map<String, CollapseScript> activeByPackage = Collections.emptyMap();

  static {
    registerBuiltin(new YouTubeCollapseScript());
    registerBuiltin(new FacebookCollapseScript());
    registerBuiltin(new ZaloCollapseScript());
    registerBuiltin(new MessengerCollapseScript());
    registerBuiltin(new ChatGptCollapseScript());
    registerBuiltin(new BaoMoiCollapseScript());
    registerBuiltin(new PlayStoreCollapseScript());
  }

  private CollapseScripts() {}

  private static void registerBuiltin(CollapseScript script) {
    BUILTIN_BY_PACKAGE.put(script.packageName(), script);
  }

  /** Rebuilds the active script map strictly from installed App Store plugins. */
  public static void setDynamicScripts(Map<String, CollapseScript> dynamicScripts) {
    Map<String, CollapseScript> active = new HashMap<>();
    for (Map.Entry<String, CollapseScript> entry : BUILTIN_BY_PACKAGE.entrySet()) {
      if (AppEnhancementPlugins.isCollapseEnabledForPackage(entry.getKey())) {
        active.put(entry.getKey(), entry.getValue());
      }
    }
    if (dynamicScripts != null) {
      active.putAll(dynamicScripts);
    }
    activeByPackage = active.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(active);
  }

  public static @Nullable CollapseScript forPackage(@Nullable CharSequence packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return null;
    }
    return activeByPackage.get(packageName.toString());
  }

  static Map<String, CollapseScript> all() {
    return activeByPackage;
  }
}
