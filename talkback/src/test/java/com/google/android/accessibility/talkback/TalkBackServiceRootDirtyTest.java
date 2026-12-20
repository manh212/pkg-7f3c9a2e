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

package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager;
import com.google.android.accessibility.talkback.pause.PauseController;
import com.google.android.accessibility.talkback.quicksettings.SystemPanelClicker;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * Events that {@link TalkBackService#onAccessibilityEvent} drops before they can reach the event
 * processor — while paused, and while the system's quick settings are being used — must still
 * dirty the cached root node when they report a window change, exactly as the processor would
 * have. The menu-automation drop branch marks the cache through the same call and is covered by
 * inspection: it needs a live automation session, which the service-level test cannot stage.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    instrumentedPackages = "com.google.android.accessibility.talkback.licensing",
    shadows = TalkBackServiceRootDirtyTest.RuntimeIntegrityShadow.class)
public class TalkBackServiceRootDirtyTest {

  @Implements(value = DeviceLicenseManager.class, isInAndroidSdk = false)
  public static class RuntimeIntegrityShadow {
    static boolean allowed;

    @Implementation
    protected static boolean verifyRuntimeIntegrity(Context context) {
      return allowed;
    }

    @Implementation
    protected static long runtimeGateToken(Context context, long nonce) {
      if (!allowed) return 0L;
      long z = nonce ^ 0x5A3C9E173E7B1D49L;
      z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
      z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
      return z ^ (z >>> 31);
    }
  }

  public static class NoWindowScanService extends TalkBackService {
    @Override
    public List<AccessibilityWindowInfo> getWindows() {
      throw new AssertionError("Window events must not synchronously scan window roots");
    }
  }

  private TalkBackService service;

  @Before
  public void setUp() {
    RuntimeIntegrityShadow.allowed = true;
    service = Robolectric.buildService(NoWindowScanService.class).create().get();
    setPaused(false);
    setSystemPanelWorking(false);
  }

  @After
  public void tearDown() {
    setPaused(false);
    setSystemPanelWorking(false);
  }

  @Test
  public void keyboardAdded_doesNotScanWindowsBeforeDispatch() {
    setSystemPanelWorking(true);
    AccessibilityEvent event =
        event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, "com.google.android.inputmethod.latin");
    ReflectionHelpers.callInstanceMethod(event, "setWindowChanges",
        ClassParameter.from(int.class, AccessibilityEvent.WINDOWS_CHANGE_ADDED
            | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED));

    service.onAccessibilityEvent(event);
  }

  @Test
  public void keyboardWindowStateChanged_doesNotScanWindowsBeforeDispatch() {
    setSystemPanelWorking(true);

    service.onAccessibilityEvent(
        event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.inputmethod.latin"));
  }

  @Test
  public void paused_windowStateChanged_dirtiesRootCache() {
    setPaused(true);
    service.setRootDirty(false);

    service.onAccessibilityEvent(
        event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.app"));

    assertTrue(isRootNodeDirty());
  }

  @Test
  public void paused_nonWindowEvent_doesNotDirtyRootCache() {
    setPaused(true);
    service.setRootDirty(false);

    service.onAccessibilityEvent(event(AccessibilityEvent.TYPE_VIEW_CLICKED, "com.example.app"));

    assertFalse(isRootNodeDirty());
  }

  @Test
  public void failedRuntimeIntegrity_windowStateChanged_doesNotDirtyRootCache() {
    RuntimeIntegrityShadow.allowed = false;
    setPaused(true);
    service.setRootDirty(false);

    service.onAccessibilityEvent(
        event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.app"));

    assertFalse(isRootNodeDirty());
  }

  @Test
  public void systemPanel_windowStateChanged_dirtiesRootCache() {
    setSystemPanelWorking(true);
    service.setRootDirty(false);

    service.onAccessibilityEvent(
        event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.systemui"));

    assertTrue(isRootNodeDirty());
  }

  @Test
  public void systemPanel_nonWindowEvent_doesNotDirtyRootCache() {
    setSystemPanelWorking(true);
    service.setRootDirty(false);

    service.onAccessibilityEvent(
        event(AccessibilityEvent.TYPE_VIEW_CLICKED, "com.android.systemui"));

    assertFalse(isRootNodeDirty());
  }

  private boolean isRootNodeDirty() {
    try {
      Field field = TalkBackService.class.getDeclaredField("isRootNodeDirty");
      field.setAccessible(true);
      return field.getBoolean(service);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  // Both flags are @Volatile companion/object properties, so their backing fields are static
  // fields of the outer class, not of the companion instance.
  private static void setPaused(boolean paused) {
    setStaticBoolean(PauseController.class, "pausedNow", paused);
  }

  private static void setSystemPanelWorking(boolean working) {
    setStaticBoolean(SystemPanelClicker.class, "working", working);
  }

  private static void setStaticBoolean(Class<?> clazz, String fieldName, boolean value) {
    try {
      Field field = clazz.getDeclaredField(fieldName);
      field.setAccessible(true);
      field.setBoolean(null, value);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static AccessibilityEvent event(int type, String packageName) {
    AccessibilityEvent event = AccessibilityEvent.obtain(type);
    event.setPackageName(packageName);
    return event;
  }
}
