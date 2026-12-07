package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RecorderConsentManifestTest {
  @Test fun consentParentCanKeepTheSystemDialogInItsTask() {
    val app = RuntimeEnvironment.getApplication()
    val info = app.packageManager.getActivityInfo(
      ComponentName(app, "vn.ghiam.cuocgoi.QuickRecordActivity"),
      PackageManager.MATCH_DISABLED_COMPONENTS,
    )
    assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
  }
}
