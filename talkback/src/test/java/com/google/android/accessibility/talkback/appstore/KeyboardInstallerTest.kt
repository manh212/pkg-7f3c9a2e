package com.google.android.accessibility.talkback.appstore

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPackageInstaller

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [KeyboardInstallerTest.RecordingSession::class])
class KeyboardInstallerTest {
  @get:Rule val files = TemporaryFolder()

  @Before
  fun resetSession() {
    RecordingSession.writes.clear()
  }

  @Test
  fun stagesTheInstalledBaseForConfirmationBeforeTheKeyboardSplit() {
    val base = files.newFile("installed.apk").apply { writeText("local base") }
    val keyboard = files.newFile("downloaded.apk").apply { writeText("optional keyboard") }
    val app = RuntimeEnvironment.getApplication()
    val context = object : ContextWrapper(app) {
      override fun getApplicationInfo(): ApplicationInfo =
        ApplicationInfo(app.applicationInfo).apply { sourceDir = base.absolutePath }
    }

    KeyboardInstaller.install(context, KeyboardModule.BRAILLE, keyboard)

    assertEquals(
      listOf("base.apk" to base.length(), "braille_keyboard.apk" to keyboard.length()),
      RecordingSession.writes,
    )
  }

  @Implements(PackageInstaller.Session::class)
  class RecordingSession : ShadowPackageInstaller.ShadowSession() {
    @Implementation
    override fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): OutputStream {
      writes.add(name to lengthBytes)
      return super.openWrite(name, offsetBytes, lengthBytes)
    }

    companion object {
      val writes = mutableListOf<Pair<String, Long>>()
    }
  }
}
