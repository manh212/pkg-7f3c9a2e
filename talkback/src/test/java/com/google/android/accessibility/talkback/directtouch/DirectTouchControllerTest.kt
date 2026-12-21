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

package com.google.android.accessibility.talkback.directtouch

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.SparseArray
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_ADDED
import android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_REMOVED
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.LIFT_TO_TYPE
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.SINGLE_TAP_TO_TYPE
import com.google.android.accessibility.talkback.focusmanagement.LiftToActivateMode
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.utils.input.WindowEventInterpreter
import com.google.android.accessibility.utils.monitor.DisplayMonitor
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.shadows.ShadowAccessibilityWindowInfo
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Feeds window changes through the window interpreter to direct touch, as the service does, and
 * records what direct touch says and which passthrough regions it sends. It also counts what each
 * look at the screen costs: fetching a window's root waits for the window's app, and reading an
 * app's manifest asks the package manager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
  sdk = [34],
  qualifiers = "w360dp-h780dp-xxhdpi",
  shadows =
    [
      DirectTouchControllerTest.WindowsShadow::class,
      DirectTouchControllerTest.RootsShadow::class,
      DirectTouchControllerTest.ManifestsShadow::class,
    ],
)
class DirectTouchControllerTest {

  class TestService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) {}

    override fun onInterrupt() {}
  }

  /** Lists the windows a test puts on screen, in a new list each time as Android does. */
  @Implements(AccessibilityService::class)
  class WindowsShadow : ShadowAccessibilityService() {
    var onScreen: List<AccessibilityWindowInfo> = emptyList()

    @Implementation
    override fun getWindows(): List<AccessibilityWindowInfo> = ArrayList(onScreen)

    @Implementation
    override fun getWindowsOnAllDisplays(): SparseArray<List<AccessibilityWindowInfo>> =
      SparseArray<List<AccessibilityWindowInfo>>().apply {
        put(Display.DEFAULT_DISPLAY, ArrayList(onScreen))
      }
  }

  /** Counts how often a window's root is fetched. */
  @Implements(AccessibilityWindowInfo::class)
  class RootsShadow : ShadowAccessibilityWindowInfo() {
    @Implementation
    override fun getRoot(): AccessibilityNodeInfo? {
      rootRequests++
      return super.getRoot()
    }

    companion object {
      var rootRequests = 0
    }
  }

  /** Counts how often the package manager is asked for an app's manifest, with its meta-data. */
  @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
  class ManifestsShadow : ShadowApplicationPackageManager() {
    @Implementation
    override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo {
      if (flags and PackageManager.GET_META_DATA != 0) {
        manifestRequests++
      }
      return super.getApplicationInfo(packageName, flags)
    }

    companion object {
      var manifestRequests = 0
    }
  }

  private lateinit var service: TestService
  private lateinit var serviceWindows: WindowsShadow
  private lateinit var interpreter: WindowEventInterpreter
  private lateinit var controller: DirectTouchController
  private lateinit var prefs: SharedPreferences
  private val transcript = mutableListOf<String>()

  @Before
  fun setUp() {
    service = Robolectric.setupService(TestService::class.java)
    serviceWindows = Shadow.extract(service)
    interpreter = WindowEventInterpreter(service, DisplayMonitor(service))
    prefs = service.getSharedPreferences("direct_touch_controller_test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    controller =
      DirectTouchController(
        service,
        prefs,
        Pipeline.FeedbackReturner { feedback ->
          transcript += describe(feedback)
          true
        },
        interpreter,
      )
    interpreter.addListener(controller)
    installApp(GAME_PACKAGE, asksForDirectTouch = false)
    installApp(GAME2_PACKAGE, asksForDirectTouch = true)
    RootsShadow.rootRequests = 0
    ManifestsShadow.manifestRequests = 0
  }

  @After
  fun tearDown() {
    controller.shutdown()
  }

  // Direct touch on with announcements, as these tests were written. Lift to type keeps the
  // debounced look the transcripts expect: silent typing looks at once, and the extra looks
  // would send the region again.
  private fun enableDirectTouch() {
    DirectTouchSettings.setMasterEnabled(prefs, true)
    prefs.edit()
      .putBoolean(DirectTouchSettings.PREF_SPEECH, true)
      .putString(
        service.getString(R.string.pref_typing_confirmation_key),
        LIFT_TO_TYPE.toString(),
      )
      .apply()
  }

  @Test
  fun gameNotTurnedOnStaysOff() {
    enableDirectTouch()

    windowsChange(GAME, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game())
    // A toast comes and goes over the game.
    windowsChange(TOAST, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game(), toast())
    windowsChange(TOAST, WINDOWS_CHANGE_REMOVED, statusBar(), navigationBar(), game())

    assertTranscript()
    // Direct touch looks at the screen several times for each window change. The game's root is
    // fetched once, and its manifest is read once, the first time the game is seen.
    assertEquals(1, RootsShadow.rootRequests)
    assertEquals(1, ManifestsShadow.manifestRequests)
  }

  @Test
  fun gameTurnedOnHandsTouchBackWhileTheShadeIsOpen() {
    enableDirectTouch()
    DirectTouchSettings.setAppEnabled(prefs, GAME_PACKAGE, true)

    windowsChange(GAME, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game())
    val underShade = game(inactive = true)
    windowsChange(SHADE, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), underShade, shade())
    windowsChange(SHADE, WINDOWS_CHANGE_REMOVED, statusBar(), navigationBar(), game())

    // The window wait settles at its second check now, before the controller's 150 ms look, so
    // that look alone turns direct touch on for the game; the shade changes keep their counts.
    assertTranscript(
      "region [0,80][1080,2220] complex=false",
      say(R.string.direct_touch_on),
      "region none",
      say(R.string.direct_touch_off),
      "region [0,80][1080,2220] complex=false",
      say(R.string.direct_touch_on),
      "region [0,80][1080,2220] complex=false",
      "region [0,80][1080,2220] complex=false",
    )
    // Only the game's root and the shade's are fetched, once each. The bars are too small to be the
    // shade, so they are never asked whether they belong to System UI.
    assertEquals(2, RootsShadow.rootRequests)
    assertEquals(1, ManifestsShadow.manifestRequests)
  }

  private fun openShadeWithDirectNavigationBar() {
    val liftKey = service.getString(R.string.pref_lift_to_activate_key)
    prefs.edit().putString(liftKey, LiftToActivateMode.NAVIGATION_BAR.prefValue).commit()
    val underShade = game(inactive = true)
    windowsChange(SHADE, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), underShade, shade())
  }

  @Test
  fun navBarDirectKeepsRegionWhileNotificationShadeIsOpen() {
    openShadeWithDirectNavigationBar()
    assertTranscript("region [0,2220][1080,2340] complex=false")
  }

  @Test
  fun navBarDirectReassertsRegionWithSilentDirectTypingWhileShadeIsOpen() {
    prefs.edit()
      .putString(service.getString(R.string.pref_typing_confirmation_key), DIRECT_SILENT_TYPING.toString())
      .commit()
    openShadeWithDirectNavigationBar()
    assertTranscript(
      "region [0,2220][1080,2340] complex=false",
      "region [0,2220][1080,2340] complex=false",
      "region [0,2220][1080,2340] complex=false",
    )
  }

  @Test
  fun gameThatAsksForDirectTouchGetsItTheFirstTimeItIsSeen() {
    enableDirectTouch()

    windowsChange(GAME2, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game2())
    windowsChange(TOAST, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game2(), toast())
    windowsChange(TOAST, WINDOWS_CHANGE_REMOVED, statusBar(), navigationBar(), game2())

    // The window wait settles at its second check now, before the controller's 150 ms look, so
    // that look alone turns direct touch on; the toast changes that follow keep their counts.
    assertTranscript(
      "region [0,80][1080,2220] complex=false",
      say(R.string.direct_touch_on),
      "region [0,80][1080,2220] complex=false",
      "region [0,80][1080,2220] complex=false",
      "region [0,80][1080,2220] complex=false",
      "region [0,80][1080,2220] complex=false",
    )
    assertEquals(1, RootsShadow.rootRequests)
    assertEquals(1, ManifestsShadow.manifestRequests)
  }

  @Test
  fun silentTypingOnlyPassesTheKeyboardAndRestoresNormalTyping() {
    val key = service.getString(R.string.pref_typing_confirmation_key)
    prefs.edit().putString(key, DIRECT_SILENT_TYPING.toString()).apply()
    val keyboard = window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
      Rect(0, 1400, 1080, 2220), "com.example.keyboard")
    windowsChange(GAME, WINDOWS_CHANGE_ADDED, statusBar(), navigationBar(), game(), keyboard)

    assertEquals("region [0,1400][1080,2220] complex=false", transcript.last())
    assertTrue(transcript.none { it.startsWith("say") })
    assertTrue(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(GAME)))

    prefs.edit().putString(key, LIFT_TO_TYPE.toString()).apply()

    assertEquals("region none", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
  }

  @Test
  fun silentTypingUpdatesFloatingKeyboardBoundsWithoutWaiting() {
    prefs.edit().putString(service.getString(R.string.pref_typing_confirmation_key),
      DIRECT_SILENT_TYPING.toString()).apply()
    val keyboard = window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
      Rect(200, 1000, 800, 1600), "com.example.keyboard")
    serviceWindows.onScreen = listOf(game(), keyboard)

    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))

    assertEquals("region [200,1000][800,1600] complex=false", transcript.last())
    serviceWindows.onScreen = listOf(game())
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertEquals("region none", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
  }

  @Test
  fun silentTypingStopsSilencingWhilePausedAndWhenTheScreenIsOff() {
    prefs.edit().putString(service.getString(R.string.pref_typing_confirmation_key),
      DIRECT_SILENT_TYPING.toString()).apply()
    val keyboard = window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
      Rect(0, 1400, 1080, 2220), "com.example.keyboard")
    serviceWindows.onScreen = listOf(game(), keyboard)
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertTrue(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))

    controller.setPaused(true)
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
    controller.setPaused(false)
    assertTrue(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
    controller.onDisplayStateChanged(false)
    assertEquals("region none", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
  }

  @Test
  fun vietnameseKeyboardGetsDirectTouchBeforeItsWindowIsListedAndReleasesItOnHide() {
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    val keyboardBounds = Rect(50, 1100, 1030, 2200)
    serviceWindows.onScreen = listOf(game())
    controller.setVietnameseKeyboardBounds(keyboardBounds)
    assertEquals("region [50,1100][1030,2200] complex=false", transcript.last())

    serviceWindows.onScreen = listOf(game(), window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", keyboardBounds, service.packageName, layer = 4))
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
    controller.setVietnameseKeyboardBounds(null)
    assertEquals("region none", transcript.last())
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertEquals("region none", transcript.last())
  }

  @Test
  fun vietnameseKeyboardIgnoresWindowsBelowItAndExcludesSystemWindowsAboveIt() {
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    val keyboardBounds = Rect(0, 1100, 1080, 2220)
    val keyboard = window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", keyboardBounds, service.packageName, layer = 4)
    val lowerOverlay = window(21, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
      "Overlay", SCREEN, service.packageName, layer = 3)
    val upperSystem = window(22, SYSTEM, "Picker", Rect(0, 1100, 1080, 1500), SYSTEM_UI, layer = 5)
    serviceWindows.onScreen = listOf(game(), keyboard, lowerOverlay, upperSystem)
    controller.setVietnameseKeyboardBounds(keyboardBounds)

    assertEquals("region [0,1500][1080,2220] complex=false", transcript.last())
  }

  @Test
  fun vietnameseKeyboardKeepsDirectTouchWhenItsOwnVoiceIsOff() {
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    val keyboardBounds = Rect(50, 1100, 1030, 2200)
    serviceWindows.onScreen = listOf(game(), window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", keyboardBounds, service.packageName, layer = 4))
    controller.setVietnameseKeyboardBounds(keyboardBounds)
    assertEquals("region [50,1100][1030,2200] complex=false", transcript.last())

    val voiceKey = service.getString(R.string.pref_vietnamese_keyboard_own_voice_key)
    prefs.edit().putBoolean(voiceKey, false).commit()
    val windowChange = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED)
    controller.onRawAccessibilityEvent(windowChange)
    assertEquals("region [50,1100][1030,2200] complex=false", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))

    prefs.edit().putBoolean(voiceKey, true).commit()
    assertEquals("region [50,1100][1030,2200] complex=false", transcript.last())
  }

  @Test
  fun vietnameseSilentTypingPassesOnlyTheKeysWhenItsOwnVoiceIsOff() {
    val typingKey = service.getString(R.string.pref_typing_confirmation_key)
    val voiceKey = service.getString(R.string.pref_vietnamese_keyboard_own_voice_key)
    prefs.edit()
      .putString(typingKey, LIFT_TO_TYPE.toString())
      .putBoolean(voiceKey, false)
      .commit()
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    val keys = Rect(0, 1400, 1080, 2188)
    val keyboardWindow = window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", Rect(0, 1400, 1080, 2220), service.packageName, layer = 4)
    serviceWindows.onScreen = listOf(game(), keyboardWindow, navigationBar())
    controller.setVietnameseKeyboardBounds(keys)
    assertEquals("region [0,1400][1080,2188] complex=false", transcript.last())

    prefs.edit().putString(typingKey, DIRECT_SILENT_TYPING.toString()).commit()
    assertEquals("region [0,1400][1080,2188] complex=false", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(GAME)))

    prefs.edit().putString(typingKey, LIFT_TO_TYPE.toString()).commit()
    assertEquals("region [0,1400][1080,2188] complex=false", transcript.last())
    prefs.edit().putString(typingKey, DIRECT_SILENT_TYPING.toString()).commit()
    controller.setVietnameseKeyboardBounds(null)
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertEquals("region none", transcript.last())
  }

  @Test
  fun vietnameseSingleTapToTypeLeavesTouchExplorationInCharge() {
    val typingKey = service.getString(R.string.pref_typing_confirmation_key)
    prefs.edit().putString(typingKey, LIFT_TO_TYPE.toString()).commit()
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    val keyboardBounds = Rect(50, 1100, 1030, 2200)
    serviceWindows.onScreen = listOf(game(), window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", keyboardBounds, service.packageName, layer = 4))
    controller.setVietnameseKeyboardBounds(keyboardBounds)
    assertEquals("region [50,1100][1030,2200] complex=false", transcript.last())

    prefs.edit().putString(typingKey, SINGLE_TAP_TO_TYPE.toString()).commit()
    assertEquals("region none", transcript.last())
    assertFalse(controller.shouldSilenceKeyboardEvent(keyboardEvent(20)))
  }

  @Test
  fun vietnameseSilentTypingUsesReportedKeysBeforeArmingTheRegion() {
    val typingKey = service.getString(R.string.pref_typing_confirmation_key)
    val component = KeyboardModule.VIETNAMESE.component(service)
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      component.flattenToString())
    shadowOf(Looper.getMainLooper()).idle()
    serviceWindows.onScreen = listOf(game(), window(20, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Keyboard", Rect(0, 1400, 1080, 2220), service.packageName, layer = 4))
    prefs.edit().putString(typingKey, DIRECT_SILENT_TYPING.toString()).commit()
    assertTranscript()

    controller.setVietnameseKeyboardBounds(Rect(0, 800, 1080, 1300))
    assertTranscript()
    controller.setVietnameseKeyboardBounds(Rect(0, 1400, 1080, 2188))
    assertEquals("region [0,1400][1080,2188] complex=false", transcript.last())
  }

  @Test
  fun foreignKeyboardOnLockScreenDoesNotGetVietnameseDirectTouch() {
    val typingKey = service.getString(R.string.pref_typing_confirmation_key)
    prefs.edit().putString(typingKey, LIFT_TO_TYPE.toString()).commit()
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      KeyboardModule.VIETNAMESE.component(service).flattenToString())
    shadowOf(Looper.getMainLooper()).idle()

    val lockScreen = window(6, AccessibilityWindowInfo.TYPE_APPLICATION,
      "Màn hình khóa", SCREEN, SYSTEM_UI, layer = 1)
    val samsungKeyboard = window(9, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Bàn phím Samsung", Rect(0, 1455, 1080, 2340), "com.samsung.android.honeyboard", layer = 4)
    serviceWindows.onScreen = listOf(lockScreen, samsungKeyboard)
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertTranscript()
  }

  @Test
  fun foreignKeyboardOnLockScreenDoesNotGetBrailleDirectTouch() {
    Settings.Secure.putString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
      ComponentName(service.packageName, "com.Braille.BrailleKeyboardService").flattenToString())
    shadowOf(Looper.getMainLooper()).idle()

    val lockScreen = window(6, AccessibilityWindowInfo.TYPE_APPLICATION,
      "Màn hình khóa", SCREEN, SYSTEM_UI, layer = 1)
    val samsungKeyboard = window(9, AccessibilityWindowInfo.TYPE_INPUT_METHOD,
      "Bàn phím Samsung", Rect(0, 1455, 1080, 2340), "com.samsung.android.honeyboard", layer = 4)
    serviceWindows.onScreen = listOf(lockScreen, samsungKeyboard)
    controller.onRawAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertTranscript()
  }

  private fun keyboardEvent(windowId: Int): AccessibilityEvent =
    AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED).also {
      ReflectionHelpers.callInstanceMethod<Any>(it, "setWindowId",
        ClassParameter.from(Int::class.javaPrimitiveType, windowId))
    }

  // Screens

  private fun statusBar() =
    window(STATUS_BAR, SYSTEM, "Status bar", Rect(0, 0, 1080, 80), SYSTEM_UI)

  private fun navigationBar() =
    window(NAVIGATION_BAR, SYSTEM, "Navigation bar", Rect(0, 2220, 1080, 2340), SYSTEM_UI)

  private fun game(inactive: Boolean = false) =
    window(GAME, APPLICATION, "Game", SCREEN, GAME_PACKAGE, active = !inactive)

  private fun game2() = window(GAME2, APPLICATION, "Game 2", SCREEN, GAME2_PACKAGE, active = true)

  private fun toast() = window(TOAST, SYSTEM, "Saved", Rect(200, 1900, 880, 2050), SYSTEM_UI)

  private fun shade() =
    window(SHADE, SYSTEM, "Notification shade", SCREEN, SYSTEM_UI, active = true, layer = 9)

  /** A window as Android lists it, with a title, so that the interpreter needn't name it. */
  private fun window(
    id: Int,
    type: Int,
    title: String,
    bounds: Rect,
    rootPackage: String,
    active: Boolean = false,
    layer: Int = if (type == SYSTEM) 5 else 1,
  ): AccessibilityWindowInfo {
    val window = AccessibilityWindowInfo()
    val shadow = shadowOf(window)
    shadow.setId(id)
    shadow.setType(type)
    shadow.setTitle(title)
    shadow.setBoundsInScreen(bounds)
    shadow.setLayer(layer)
    shadow.setActive(active)
    shadow.setFocused(active)
    shadow.setDisplayId(Display.DEFAULT_DISPLAY)
    shadow.setRoot(AccessibilityNodeInfo().apply { packageName = rootPackage })
    return window
  }

  private fun installApp(packageName: String, asksForDirectTouch: Boolean) {
    val info = PackageInfo()
    info.packageName = packageName
    info.applicationInfo =
      ApplicationInfo().apply {
        this.packageName = packageName
        if (asksForDirectTouch) {
          metaData = Bundle().apply { putBoolean(DirectTouchSettings.CAPABILITY_KEY, true) }
        }
      }
    shadowOf(service.packageManager).installPackage(info)
  }

  // Events

  /** The windows change to [windows], Android reports it, and things settle for a second. */
  private fun windowsChange(windowId: Int, changes: Int, vararg windows: AccessibilityWindowInfo) {
    serviceWindows.onScreen = windows.toList()
    val event = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED)
    ReflectionHelpers.callInstanceMethod<Any>(
      event,
      "setWindowId",
      ClassParameter.from(Int::class.javaPrimitiveType, windowId),
    )
    ReflectionHelpers.callInstanceMethod<Any>(
      event,
      "setWindowChanges",
      ClassParameter.from(Int::class.javaPrimitiveType, changes),
    )
    event.eventTime = SystemClock.uptimeMillis()
    interpreter.interpret(event, null)
    controller.onAccessibilityEvent(event)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
  }

  // Transcript

  private fun assertTranscript(vararg expected: String) {
    assertEquals(expected.joinToString("\n"), transcript.joinToString("\n"))
  }

  private fun say(stringRes: Int) = "say \"${service.getString(stringRes)}\""

  private fun describe(feedback: Feedback): String {
    val part = feedback.failovers().first()
    part.speech()?.let {
      return "say \"${it.text()}\""
    }
    part.passThroughMode()?.let {
      val region = it.region()
      return if (region.isEmpty) {
        "region none"
      } else {
        "region ${region.bounds.toShortString()} complex=${region.isComplex}"
      }
    }
    return part.toString()
  }

  private companion object {
    const val STATUS_BAR = 1
    const val NAVIGATION_BAR = 2
    const val SHADE = 3
    const val TOAST = 4
    const val GAME = 10
    const val GAME2 = 11
    const val GAME_PACKAGE = "com.example.game"
    const val GAME2_PACKAGE = "com.example.game2"
    const val SYSTEM_UI = "com.android.systemui"
    const val SYSTEM = AccessibilityWindowInfo.TYPE_SYSTEM
    const val APPLICATION = AccessibilityWindowInfo.TYPE_APPLICATION
    val SCREEN = Rect(0, 0, 1080, 2340)
  }
}
