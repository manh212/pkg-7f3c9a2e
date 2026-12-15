/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.google.android.accessibility.talkback.focusmanagement;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.Nullable;
import com.google.android.accessibility.utils.FeatureSupport;
import java.util.List;

/**
 * Keeps the keyboard window in a gesture-detection passthrough region while the {@link
 * FocusProcessorForTapAndTouchExploration#SINGLE_TAP_TO_TYPE} typing method is selected. Touches
 * starting in the keyboard then bypass gesture detection, while touch exploration still focuses
 * and speaks the key under the finger, and the key is clicked when the touch interaction ends.
 */
public class SingleTapTypingController {
  private final AccessibilityService service;
  private boolean enabled;
  private boolean paused;
  private boolean regionSet;
  private boolean explorationEnabled = true;
  private @Nullable Runnable keyboardWindowPresentCallback;

  public SingleTapTypingController(AccessibilityService service) {
    this.service = service;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
    if (enabled) {
      updateRegion();
    } else {
      clearRegion();
    }
  }

  /** Stops sending the region while the service is paused, and restores it on resume. */
  public void setPaused(boolean paused) {
    this.paused = paused;
    if (paused) {
      clearRegion();
    } else {
      updateRegion();
    }
  }

  public void setExplorationEnabled(boolean active) {
    if (explorationEnabled == active) {
      return;
    }
    explorationEnabled = active;
    if (active) {
      updateRegion();
    } else {
      clearRegion();
    }
  }

  /** Re-arms the keyboard passthrough region after the screen turns back on. */
  public void onScreenInteractive() {
    if (!enabled || paused || !explorationEnabled || !FeatureSupport.supportPassthrough()) {
      return;
    }
    regionSet = false;
    updateRegion();
  }

  public void shutdown() {
    enabled = false;
    keyboardWindowPresentCallback = null;
    clearRegion();
  }

  /**
   * Sets a one-shot callback run the next time the passthrough region is armed for the keyboard
   * window, for work that can only take effect once the keyboard exists.
   */
  public void setKeyboardWindowPresentCallback(@Nullable Runnable callback) {
    keyboardWindowPresentCallback = callback;
  }

  public void onAccessibilityEvent(AccessibilityEvent event) {
    if (!enabled || paused || !explorationEnabled || !FeatureSupport.supportPassthrough()) {
      return;
    }
    switch (event.getEventType()) {
      case AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
          updateRegion();
      case AccessibilityEvent.TYPE_VIEW_HOVER_ENTER -> {
        if (!regionSet) {
          AccessibilityNodeInfo source = event.getSource();
          AccessibilityWindowInfo window = source == null ? null : source.getWindow();
          if (window != null && window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            updateRegion();
          }
        }
      }
      default -> {}
    }
  }

  private void updateRegion() {
    if (!enabled || paused || !explorationEnabled || !FeatureSupport.supportPassthrough()) {
      return;
    }
    List<AccessibilityWindowInfo> windows = service.getWindows();
    if (windows != null) {
      for (AccessibilityWindowInfo window : windows) {
        if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
          continue;
        }
        Region keyboard = windowRegion(window);
        for (AccessibilityWindowInfo above : windows) {
          if (above.getLayer() > window.getLayer()) {
            keyboard.op(windowRegion(above), Region.Op.DIFFERENCE);
          }
        }
        if (!keyboard.isEmpty()) {
          setRegion(keyboard);
          return;
        }
      }
    }
    clearRegion();
  }

  private static Region windowRegion(AccessibilityWindowInfo window) {
    Region region = new Region();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      window.getRegionInScreen(region);
    }
    if (region.isEmpty()) {
      Rect bounds = new Rect();
      window.getBoundsInScreen(bounds);
      region.set(bounds);
    }
    return region;
  }

  private void setRegion(Region keyboard) {
    service.setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, keyboard);
    regionSet = true;
    Runnable callback = keyboardWindowPresentCallback;
    if (callback != null) {
      keyboardWindowPresentCallback = null;
      callback.run();
    }
  }

  private void clearRegion() {
    if (!regionSet || !FeatureSupport.supportPassthrough()) {
      return;
    }
    service.setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, new Region());
    regionSet = false;
  }
}
