package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import java.lang.reflect.Proxy
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LauncherRuntimeCompatibilityTest {
  private lateinit var runtime: MeridianLauncherRuntime
  private var disconnects = 0

  @Before
  fun prepare() {
    runtime = Proxy.newProxyInstance(MeridianLauncherRuntime::class.java.classLoader,
      arrayOf(MeridianLauncherRuntime::class.java)) { _, method, _ ->
      when (method.name) {
        "isRecording" -> throw AbstractMethodError("Older launcher contract")
        "disconnect" -> { disconnects++; null }
        else -> null
      }
    } as MeridianLauncherRuntime
    ReflectionHelpers.setStaticField(LauncherRuntimeBridge::class.java, "runtime", runtime)
  }

  @After
  fun cleanup() {
    LauncherRuntimeBridge.stop()
  }

  @Test
  fun staleRecordingContractDoesNotEscapeToTheReader() {
    assertFalse(LauncherRuntimeBridge.isRecording())
  }

  @Test
  fun staleClickContractDoesNotEscapeToTheReader() {
    LauncherRuntimeBridge.onUserClick(AccessibilityNodeInfo.obtain())
  }

  @Test
  fun shutdownDetachesBeforeReadingTheStaleContract() {
    LauncherRuntimeBridge.stop()

    assertFalse(LauncherRuntimeBridge.isRecording())
    assertEquals(1, disconnects)
  }
}
