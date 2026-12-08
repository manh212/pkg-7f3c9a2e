package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LauncherRuntimeCompatibilityTest {
  private lateinit var runtime: MeridianLauncherRuntime

  @Before
  fun prepare() {
    runtime = mock(MeridianLauncherRuntime::class.java)
    doThrow(AbstractMethodError("Older launcher contract")).`when`(runtime).isRecording()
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
    verify(runtime).disconnect()
  }
}
