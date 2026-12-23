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

package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
import android.Manifest
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.imagecaption.installOfflineOcrTestModels
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveRecognitionActivityTest {
  @org.junit.Before fun selectReader() {
    selectMeridianReader(true)
    LiveRecognitionActivity.licenseCheckOverride = { true }
  }

  @After fun tearDown() {
    LiveRecognitionActivity.licenseCheckOverride = null
    FeaturePlugins.clearTestOverrides()
  }

  @Test fun openingTheScreenDoesNotEnableAnyDetectorOrRequestPermission() {
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    assertTrue(RecognitionMode.entries.none { activity.isEnabled(it) })
    assertNull(shadowOf(activity).lastRequestedPermission)
    val checkboxes = descendants(activity.window.decorView).filterIsInstance<CheckBox>().toList()
    val buttons = descendants(activity.window.decorView).filterIsInstance<Button>().toList()
    val dialogModes = setOf(
      RecognitionMode.TEXT,
      RecognitionMode.POINT_AND_SPEAK,
      RecognitionMode.CURRENCY,
      RecognitionMode.LOTTERY_TICKET,
      RecognitionMode.FIND_OBJECT,
      RecognitionMode.LIGHT,
      RecognitionMode.GUIDED_PHOTO,
    )
    RecognitionMode.availableEntries(activity).forEach { mode ->
      if (mode == RecognitionMode.CAMERA_ASSISTANT) {
        assertFalse(buttons.any { it.text == activity.getString(mode.label) })
      } else if (mode in dialogModes) {
        assertTrue(buttons.any { it.text == activity.getString(mode.label) })
      } else {
        assertTrue(checkboxes.any { it.text == activity.getString(mode.label) && !it.isChecked })
      }
    }
    RecognitionMode.entries.filter { it.pluginId != null }.forEach { mode ->
      assertFalse(buttons.any { it.text == activity.getString(mode.label) })
      assertFalse(checkboxes.any { it.text == activity.getString(mode.label) })
    }
    assertTrue(checkboxes.any {
      it.text == activity.getString(R.string.live_recognition_flash) && !it.isChecked
    })
    assertFalse(activity.isFlashEnabled())
    controller.pause().stop().destroy()
  }

  @Test fun cameraCancelsPendingScreenShareAndClosingDoesNotRestartIt() {
    val activity = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val service = com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService
    service.markPendingStart()
    try {
      ScreenAssistant.startCamera(activity.get())
      assertFalse(service.hasPendingStart())
      val launch = requireNotNull(shadowOf(activity.get()).nextStartedActivity)
      assertEquals(RecognitionMode.CAMERA_ASSISTANT.name, launch.getStringExtra(LiveRecognitionActivity.EXTRA_MODE))
      assertFalse(launch.getBooleanExtra("assistant_mic", true))
      assertFalse(launch.getBooleanExtra("control", false))
      val camera = Robolectric.buildActivity(LiveRecognitionActivity::class.java)
      camera.get().intent.putExtra(LiveRecognitionActivity.EXTRA_CAMERA_ASSISTANT_ONLY, true)
      camera.setup()
      camera.get().stopAndFinish()
      assertTrue(camera.get().isFinishing)
      assertFalse(camera.get().isFlashEnabled())
      assertFalse(service.hasPendingStart())
      assertFalse(service.isRunning())
      assertNull(shadowOf(camera.get()).nextStartedActivity)
      camera.pause().stop().destroy()
    } finally {
      service.clearPendingStart()
      activity.pause().stop().destroy()
    }
  }

  @Test fun cameraAssistantScreenShowsOnlyItsOwnModeAndWaitsForActivation() {
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java)
    controller.get().intent.putExtra(LiveRecognitionActivity.EXTRA_CAMERA_ASSISTANT_ONLY, true)
    controller.setup()
    val activity = controller.get()
    val buttons = descendants(activity.window.decorView).filterIsInstance<Button>().toList()
    val camera = RecognitionMode.CAMERA_ASSISTANT
    assertEquals(
      listOf("Dừng trợ lý", "Micro", "Camera", "Đèn flash", "Chuyển sang camera trước", "Cài đặt trợ lý"),
      buttons.map { it.text.toString() },
    )
    val lens = buttons.single { it.text == "Chuyển sang camera trước" }
    assertEquals("Chuyển sang camera trước", lens.createAccessibilityNodeInfo().text.toString())
    lens.performClick()
    assertEquals("Chuyển sang camera sau", lens.createAccessibilityNodeInfo().text.toString())
    assertFalse(buttons.filterIsInstance<CheckBox>().single { it.text == "Micro" }.isChecked)
    assertFalse(buttons.filterIsInstance<CheckBox>().single { it.text == "Đèn flash" }.isChecked)
    assertTrue(buttons.any { it.text == "Cài đặt trợ lý" })
    assertEquals(activity.getString(R.string.assistant_online), activity.title.toString())
    val toggle = buttons.filterIsInstance<CheckBox>().single { it.text == activity.getString(camera.label) }
    assertFalse(toggle.isChecked)
    RecognitionMode.entries.filter { it != camera }.forEach { mode ->
      assertFalse(buttons.any { it.text == activity.getString(mode.label) })
    }
    assertTrue(RecognitionMode.entries.none { activity.isEnabled(it) })
    assertNull(shadowOf(activity).lastRequestedPermission)
    controller.pause().stop().destroy()
  }

  @Test fun lightRecognitionDoesNotRequestCameraPermission() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.LIGHT, true)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    val sensors = activity.getSystemService(SensorManager::class.java)!!
    shadowOf(sensors).addSensor(ShadowSensor.newInstance(Sensor.TYPE_LIGHT))
    activity.toggle(RecognitionMode.LIGHT)
    assertTrue(activity.isEnabled(RecognitionMode.LIGHT))
    assertNull(shadowOf(activity).lastRequestedPermission)
    controller.pause().stop().destroy()
  }

  @Test fun standaloneFlashRequestsCameraPermissionWithoutEnablingAnyMode() {
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    val flash = descendants(activity.window.decorView)
      .filterIsInstance<CheckBox>()
      .first { it.text == activity.getString(R.string.live_recognition_flash) }
    flash.performClick()
    assertArrayEquals(arrayOf(Manifest.permission.CAMERA),
      shadowOf(activity).lastRequestedPermission.requestedPermissions)
    assertFalse(activity.isFlashEnabled())
    assertTrue(RecognitionMode.entries.none { activity.isEnabled(it) })
    controller.pause().stop().destroy()
  }

  @Test fun currencyWithoutDownloadedModelRequestsCameraPermissionBeforeDownloading() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.CURRENCY, true)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    assertFalse(CurrencyRecognizer.isAvailable(activity))
    activity.toggle(RecognitionMode.CURRENCY)
    assertFalse(activity.isEnabled(RecognitionMode.CURRENCY))
    assertArrayEquals(arrayOf(Manifest.permission.CAMERA), shadowOf(activity).lastRequestedPermission.requestedPermissions)
    controller.pause().stop().destroy()
  }

  @Test fun permissionRequestDoesNotTurnTheModeOnPrematurely() {
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    installOfflineOcrTestModels(activity)
    activity.toggle(RecognitionMode.TEXT)
    assertArrayEquals(arrayOf(Manifest.permission.CAMERA), shadowOf(activity).lastRequestedPermission.requestedPermissions)
    assertFalse(activity.isEnabled(RecognitionMode.TEXT))
    controller.pause().stop().destroy()
  }

  @Test fun guidedPhotoRequestsCameraBeforeStartingDetection() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.GUIDED_PHOTO, true)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    activity.toggle(RecognitionMode.GUIDED_PHOTO)
    assertArrayEquals(arrayOf(Manifest.permission.CAMERA), shadowOf(activity).lastRequestedPermission.requestedPermissions)
    assertFalse(activity.isEnabled(RecognitionMode.GUIDED_PHOTO))
    assertFalse(activity.canUseRotor())
    controller.pause().stop().destroy()
  }

  @Test @Config(sdk = [28])
  fun guidedPhotoRequestsLegacyStorageOnlyAfterCameraIsGranted() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.GUIDED_PHOTO, true)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    shadowOf(activity.application).grantPermissions(Manifest.permission.CAMERA)
    activity.toggle(RecognitionMode.GUIDED_PHOTO)
    assertArrayEquals(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
      shadowOf(activity).lastRequestedPermission.requestedPermissions)
    assertFalse(activity.isEnabled(RecognitionMode.GUIDED_PHOTO))
    assertFalse(activity.canUseRotor())
    controller.pause().stop().destroy()
  }

  @Test fun recreationDoesNotReactivateTheModeFromTheOriginalRotorIntent() {
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java)
    controller.get().intent.putExtra(LiveRecognitionActivity.EXTRA_MODE, RecognitionMode.TEXT.name)
    controller.create(Bundle()).start().resume()
    assertNull(shadowOf(controller.get()).lastRequestedPermission)
    assertFalse(controller.get().isEnabled(RecognitionMode.TEXT))
    controller.pause().stop().destroy()
  }

  @Test fun otherReaderCannotStartDetectorsOrRequestCameraFromShortcut() {
    selectMeridianReader(false)
    RecognitionMode.entries.mapNotNull { it.pluginId }.forEach { FeaturePlugins.setInstalledForTest(it, true) }
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java)
    controller.get().intent.putExtra(LiveRecognitionActivity.EXTRA_MODE, RecognitionMode.CURRENCY.name)
    controller.setup()
    val activity = controller.get()
    RecognitionMode.entries.forEach { activity.toggle(it) }
    activity.toggleFlash()
    assertNull(shadowOf(activity).lastRequestedPermission)
    assertFalse(activity.isFlashEnabled())
    assertTrue(RecognitionMode.entries.none { activity.isEnabled(it) })
    controller.pause().stop().destroy()
  }

  @Test fun disablingReaderClosesActiveLightDialogAndDoesNotRestartIt() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.LIGHT, true)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    val sensors = activity.getSystemService(SensorManager::class.java)!!
    shadowOf(sensors).addSensor(ShadowSensor.newInstance(Sensor.TYPE_LIGHT))
    activity.toggle(RecognitionMode.LIGHT)
    assertTrue(activity.isEnabled(RecognitionMode.LIGHT))
    selectMeridianReader(false)
    shadowOf(android.os.Looper.getMainLooper()).idle()
    assertFalse(activity.isEnabled(RecognitionMode.LIGHT))
    selectMeridianReader(true)
    shadowOf(android.os.Looper.getMainLooper()).idle()
    assertFalse(activity.isEnabled(RecognitionMode.LIGHT))
    controller.pause().stop().destroy()
  }

  @Test fun savedTicketRemainsReadableAndDeletableWithoutCameraOrRecheck() {
    selectMeridianReader(false)
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    val ticket = ParsedLotteryTicket.Traditional(null, "Mẫu", "01/01/2026", "123456")
    val saved = LotteryTicketStore.saveNew(app, ticket)
    val controller = Robolectric.buildActivity(LiveRecognitionActivity::class.java).setup()
    val activity = controller.get()
    val label = activity.getString(R.string.live_recognition_lottery_saved_list, 1)
    descendants(activity.window.decorView).filterIsInstance<Button>().first { it.text == label }.performClick()
    val list = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().listView
    assertTrue(list.adapter.getItem(0).toString().contains("Mẫu"))
    list.performItemClick(list.adapter.getView(0, null, list), 0, 0L)
    shadowOf(android.os.Looper.getMainLooper()).idle()
    val actions = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
    assertFalse(actions.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.visibility == View.VISIBLE)
    actions.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
    shadowOf(android.os.Looper.getMainLooper()).idle()
    assertTrue(LotteryTicketStore.list(app).none { it.id == saved.id })
    assertNull(shadowOf(activity).lastRequestedPermission)
    controller.pause().stop().destroy()
  }

  private fun descendants(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
  }
}
